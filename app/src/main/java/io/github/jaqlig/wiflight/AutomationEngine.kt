package io.github.jaqlig.wiflight

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Wi-Fi callback rule engine hosted by the foreground service. */
class AutomationEngine(
    private val store: FlightStateStore,
    private val controller: AirplaneModeController,
    private val wifi: WifiSource,
    private val observeAirplaneMode: (onChange: () -> Unit) -> AutoCloseable,
    private val onStatus: (String) -> Unit = {},
    private val onFinished: () -> Unit,
    private val onFailure: () -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val callSource: CallSource = NoCallSource,
    private val strings: EngineStrings = DefaultEngineStrings,
    private val wakeLock: TransitionWakeLock = NoWakeLock,
) {
    constructor(
        context: Context,
        onStatus: (String) -> Unit = {},
        onFinished: () -> Unit,
        onFailure: () -> Unit,
    ) : this(
        store = (context.applicationContext as FlightApplication).store,
        controller = (context.applicationContext as FlightApplication).controller,
        wifi = (context.applicationContext as FlightApplication).wifi,
        observeAirplaneMode = { onChange ->
            val resolver = context.applicationContext.contentResolver
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = onChange()
            }
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), false, observer,
            )
            AutoCloseable { resolver.unregisterContentObserver(observer) }
        },
        onStatus = onStatus,
        onFinished = onFinished,
        onFailure = onFailure,
        callSource = (context.applicationContext as FlightApplication).calls,
        strings = AndroidEngineStrings(context),
        wakeLock = PowerManagerWakeLock(context),
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var wifiLease: AutoCloseable? = null
    private var callLease: AutoCloseable? = null
    private var airplaneLease: AutoCloseable? = null
    private var activeWakeLock: AutoCloseable? = null
    private var timer: Job? = null
    private var transition: Job? = null
    private var switching = false
    private var previousAirplane = false
    private var lastConnection: Boolean? = null
    private var lastValidation: Boolean? = null
    private var lastInCall: Boolean? = null
    private var started = false
    private var restored = false
    private var failed = false

    private fun acquireWakeLock(timeoutMs: Long) {
        releaseWakeLock()
        activeWakeLock = runCatching { wakeLock.acquire(timeoutMs) }.getOrNull()
    }

    private fun releaseWakeLock() {
        activeWakeLock?.let { runCatching { it.close() } }
        activeWakeLock = null
    }

    private fun onAirplaneModeChanged() {
        val actual = controller.isEnabled()
        val changed = actual != previousAirplane
        previousAirplane = actual
        if (!actual) store.owned(false)
        if (changed && !switching && !controller.busy.value && store.state.value.enabled) {
            // Ownership is relinquished on explicit user intervention.
            store.owned(false)
            if (store.state.value.pauseOnManualChange) {
                store.enabled(false)
                store.log("Manual airplane-mode change detected; automation paused")
                store.status(strings.pausedAfterManualChange)
            } else {
                store.manualOverride(wifi.state.value.connected)
                store.log("Manual airplane-mode change respected; automation enabled, waiting for Wi-Fi change")
            }
            schedule()
        }
    }

    fun start() {
        check(!started) { "Automation engine already started" }
        started = true
        previousAirplane = controller.isEnabled()
        try {
            airplaneLease = observeAirplaneMode(::onAirplaneModeChanged)
            wifiLease = wifi.acquire()
            callLease = callSource.acquire()
        } catch (e: Exception) {
            stop()
            throw e
        }
        scope.launch {
            try {
                controller.recover()
                if (!controller.isEnabled()) store.owned(false)
                val actual = controller.isEnabled()
                previousAirplane = actual
                restored = true
                schedule()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                store.enabled(false)
                report(strings.recoveryFailed)
                store.log("Assistant recovery failed: ${e.message}")
                onFailure()
            }
        }
        scope.launch {
            wifi.state.collect { network ->
                val connected = network.connected
                val connectionChanged = lastConnection != connected
                val validationChanged = lastValidation != network.validated
                val state = store.state.value
                if (state.manualOverride && state.overrideWifiConnected != connected) {
                    store.clearManualOverride()
                    store.log("Wi-Fi changed; applying automation again")
                }
                if (connectionChanged) {
                    store.log(if (connected) "Wi-Fi connected" else "Wi-Fi disconnected")
                    lastConnection = connected
                }
                if (connected && validationChanged && lastValidation != null) {
                    store.log(if (network.validated) "Wi-Fi internet validated" else "Wi-Fi internet validation lost")
                }
                lastValidation = network.validated
                if (connectionChanged || (state.requireValidatedInternet && validationChanged)) schedule()
            }
        }
        scope.launch {
            callSource.inCall.collect { activeCall ->
                val changed = lastInCall != null && lastInCall != activeCall
                lastInCall = activeCall
                if (changed) {
                    store.log(if (activeCall) "Call started; deferring airplane mode" else "Call ended; resuming automation")
                    schedule()
                }
            }
        }
        scope.launch {
            store.state.distinctUntilChanged { previous, current -> previous.hasSameAutomationSettings(current) }
                .collect { schedule() }
        }
    }

    fun recheck() { schedule() }

    private fun schedule() {
        if (!started || !restored || failed || transition?.isActive == true) return
        timer?.cancel()
        timer = null
        releaseWakeLock()
        val state = store.state.value
        val decision = decide(policyInput(state))
        if (decision == Decision.NONE) {
            if (!state.enabled) {
                finishPaused()
            } else {
                val wifiState = wifi.state.value
                val usableWifi = wifiState.connected && (!state.requireValidatedInternet || wifiState.validated)
                report(if (state.manualOverride && state.overrideWifiConnected == wifiState.connected) {
                    strings.respectingManual
                } else if (wifiState.connected && state.requireValidatedInternet && !wifiState.validated) {
                    if (controller.isEnabled()) strings.wifiNoInternetKeepingManual
                    else strings.wifiNoInternetCellular
                } else if (usableWifi && !controller.isEnabled() && callSource.inCall.value) {
                    strings.callInProgress
                } else if (wifiState.connected) {
                    if (state.owned) strings.wifiAirplaneOn else strings.wifiKeepingAirplane
                } else if (controller.isEnabled()) strings.waitingWifiKeepingManual
                else strings.waitingWifiCellular)
            }
            return
        }
        val seconds = if (!state.enabled) 0 else if (decision == Decision.ENABLE) state.connectDelay else state.disconnectDelay
        // Keep the CPU awake across the countdown and radio switch so Doze/sleep does not stall cellular restore.
        acquireWakeLock(seconds * 1_000L + WAKE_LOCK_OVERHEAD_MS)
        report(if (decision == Decision.ENABLE) {
            if (state.requireValidatedInternet) strings.wifiValidatedSwitchingIn(seconds)
            else strings.wifiConnectedSwitchingIn(seconds)
        } else {
            strings.restoringCellularIn(seconds)
        })
        timer = scope.launch {
            delay(seconds * 1_000L)
            // Re-evaluate against current facts rather than running a stale timer's command.
            val current = store.state.value
            val now = decide(policyInput(current))
            if (now != decision) { schedule(); return@launch }
            transition = scope.launch {
                try {
                    val maxAttempts = if (now == Decision.DISABLE) DISABLE_MAX_ATTEMPTS else ENABLE_MAX_ATTEMPTS
                    var attempt = 0
                    while (true) {
                        attempt++
                        try {
                            report(strings.switchingAirplaneMode)
                            switching = true
                            try {
                                controller.setEnabled(now == Decision.ENABLE)
                            } finally {
                                previousAirplane = controller.isEnabled()
                                switching = false
                            }
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val canRetry = attempt < maxAttempts && controller.hasPermission()
                            if (!canRetry) throw e
                            store.log("Attempt $attempt failed (${e.message ?: e.javaClass.simpleName}); retrying in ${RETRY_DELAY_MS / 1_000}s")
                            delay(RETRY_DELAY_MS)
                            if (decide(policyInput(store.state.value)) != now) return@launch
                        }
                    }
                    // If the device dropped Wi-Fi on enable, stop rather than enter a radio-toggle loop.
                    if (now == Decision.ENABLE) {
                        delay(1_000)
                        if (!wifi.state.value.connected) {
                            store.enabled(false)
                            store.log("Wi-Fi dropped during enable; stopping automation and restoring cellular")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    store.enabled(false)
                    store.status(strings.pausedActionFailed)
                    store.log("Action failed: ${e.message ?: e.javaClass.simpleName}")
                    // Do not retry a failing privileged operation indefinitely.
                    onFailure()
                    return@launch
                } finally {
                    transition = null
                    releaseWakeLock()
                }
                schedule()
            }
        }
    }

    private fun policyInput(state: FlightState) = PolicyInput(
        state.enabled, wifi.state.value.connected, controller.isEnabled(), state.owned,
        manualOverrideWifi = if (state.manualOverride) state.overrideWifiConnected else null,
        requireValidatedInternet = state.requireValidatedInternet,
        wifiValidated = wifi.state.value.validated,
        inCall = callSource.inCall.value,
    )

    private fun finishPaused() {
        if (controller.needsRecovery()) {
            report(strings.pausedRecoverAssistant)
        } else if (store.state.value.status != strings.pausedAfterManualChange) {
            store.status(strings.paused)
        }
        onFinished()
    }

    private fun report(message: String) {
        store.status(message)
        onStatus(message)
    }

    fun stop() {
        airplaneLease?.close()
        airplaneLease = null
        scope.cancel()
        timer = null
        transition = null
        switching = false
        releaseWakeLock()
        callLease?.close()
        callLease = null
        wifiLease?.close()
        wifiLease = null
    }

    companion object {
        private const val WAKE_LOCK_OVERHEAD_MS = 60_000L
        private const val ENABLE_MAX_ATTEMPTS = 2
        private const val DISABLE_MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 2_000L
    }
}
