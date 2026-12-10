package io.github.jaqlig.wiflight

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationEngineTest {
    private class FakeStore(initial: FlightState = FlightState()) : FlightStateStore {
        private val mutable = MutableStateFlow(initial)
        override val state: StateFlow<FlightState> = mutable.asStateFlow()
        val logs = mutableListOf<String>()

        override fun enabled(value: Boolean) {
            if (mutable.value.enabled == value) return
            mutable.value = mutable.value.copy(enabled = value, manualOverride = false)
        }

        override fun status(value: String) {
            mutable.value = mutable.value.copy(status = value)
        }

        override fun log(message: String) {
            logs.add(message)
        }

        override fun manualOverride(wifiConnected: Boolean) {
            mutable.value = mutable.value.copy(manualOverride = true, overrideWifiConnected = wifiConnected)
        }

        override fun clearManualOverride() {
            if (!mutable.value.manualOverride) return
            mutable.value = mutable.value.copy(manualOverride = false)
        }
    }

    private class FakeWifi(initial: WifiState = WifiState()) : WifiSource {
        val mutable = MutableStateFlow(initial)
        override val state: StateFlow<WifiState> = mutable.asStateFlow()
        var acquired = false
        override fun acquire(): AutoCloseable {
            acquired = true
            return AutoCloseable { acquired = false }
        }
    }

    private class FakeController(
        private val store: FakeStore,
        var airplane: Boolean = false,
    ) : AirplaneModeController {
        val mutableBusy = MutableStateFlow(false)
        override val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()
        var permission = true
        var recoveryError: Exception? = null
        var setError: Exception? = null
        var transientFailures = 0
        var recoveryNeeded = false
        val setCalls = mutableListOf<Boolean>()
        var setAttempts = 0
        var onAfterSetEnabled: ((Boolean) -> Unit)? = null

        override fun hasPermission() = permission
        override fun isEnabled() = airplane
        override fun needsRecovery() = recoveryNeeded

        override suspend fun recover() {
            recoveryError?.let { throw it }
            recoveryNeeded = false
        }

        override suspend fun setEnabled(enabled: Boolean) {
            mutableBusy.value = true
            try {
                setAttempts++
                if (transientFailures > 0) {
                    transientFailures--
                    throw IllegalStateException("Transient timeout")
                }
                setError?.let { throw it }
                setCalls.add(enabled)
                airplane = enabled
            } finally {
                mutableBusy.value = false
                onAfterSetEnabled?.invoke(enabled)
            }
        }
    }

    @Test fun `enables airplane mode after connect delay and restores cellular after disconnect delay`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 3, disconnectDelay = 2, requireValidatedInternet = true))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store)
        var triggerAirplaneChange: (() -> Unit)? = null
        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = {},
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        assertFalse(controller.isEnabled())

        advanceTimeBy(2_999)
        runCurrent()
        assertFalse(controller.isEnabled())

        advanceTimeBy(1)
        runCurrent()
        assertTrue(controller.isEnabled())

        // Complete the 1-second post-enable Wi-Fi stability check.
        advanceTimeBy(1_000)
        runCurrent()

        wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        advanceTimeBy(1_999)
        runCurrent()
        assertTrue(controller.isEnabled())

        advanceTimeBy(1)
        runCurrent()
        assertFalse(controller.isEnabled())
        assertEquals(listOf(true, false), controller.setCalls)

        engine.stop()
        assertFalse(wifi.acquired)
    }

    @Test fun `delayed airplane observer callback after busy clears is not treated as manual change`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(
            FlightState(
                enabled = true,
                connectDelay = 1,
                pauseOnManualChange = true,
                requireValidatedInternet = true,
            ),
        )
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store)
        var triggerAirplaneChange: (() -> Unit)? = null
        // Simulate ContentObserver.onChange firing right after controller.busy resets to false,
        // before setEnabled() returns to AutomationEngine.
        controller.onAfterSetEnabled = { triggerAirplaneChange?.invoke() }

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = {},
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(controller.isEnabled())
        assertTrue(store.state.value.enabled)
        assertFalse(store.state.value.manualOverride)

        // A second late observer callback after setEnabled() returns should also be ignored.
        triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(store.state.value.enabled)

        engine.stop()
    }

    @Test fun `manual airplane mode change is respected until wifi changes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 1, pauseOnManualChange = false))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store)
        var triggerAirplaneChange: (() -> Unit)? = null

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = {},
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(controller.isEnabled())

        // User manually disables airplane mode while still on Wi-Fi.
        controller.airplane = false
        triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(store.state.value.enabled)
        assertTrue(store.state.value.manualOverride)

        // Should stay off while Wi-Fi remains connected.
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(controller.isEnabled())

        // Disconnecting and reconnecting Wi-Fi clears the override and re-enables airplane mode.
        wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        assertFalse(store.state.value.manualOverride)

        wifi.mutable.value = WifiState(connected = true, validated = true)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(controller.isEnabled())

        engine.stop()
    }

    @Test fun `manual airplane mode change pauses automation when pauseOnManualChange is enabled`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 1, pauseOnManualChange = true))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store)
        var triggerAirplaneChange: (() -> Unit)? = null
        var finished = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = { finished = true },
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(controller.isEnabled())

        controller.airplane = false
        triggerAirplaneChange?.invoke()
        runCurrent()

        assertFalse(store.state.value.enabled)
        assertTrue(finished)

        engine.stop()
    }

    @Test fun `wifi drop during enable stops automation and restores cellular`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 1, disconnectDelay = 3))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store)
        controller.onAfterSetEnabled = { enabled ->
            if (enabled) wifi.mutable.value = WifiState(connected = false, validated = false)
        }
        var finished = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = { finished = true },
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        // Wait for the 1-second post-enable stability check.
        advanceTimeBy(1_000)
        runCurrent()

        assertFalse(store.state.value.enabled)
        assertFalse(controller.isEnabled())
        assertEquals(listOf(true, false), controller.setCalls)
        assertTrue(finished)

        engine.stop()
    }

    @Test fun `controller failure pauses automation and invokes onFailure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 1))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store).apply {
            setError = IllegalStateException("Simulated failure")
        }
        var failed = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = {},
            onFailure = { failed = true },
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertFalse(store.state.value.enabled)
        assertTrue(failed)
        assertEquals(2, controller.setAttempts)

        engine.stop()
    }

    @Test fun `recovery failure pauses automation and invokes onFailure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true))
        val wifi = FakeWifi(WifiState(connected = false, validated = false))
        val controller = FakeController(store).apply {
            recoveryError = IllegalStateException("Permission revoked")
        }
        var failed = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = {},
            onFailure = { failed = true },
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()

        assertFalse(store.state.value.enabled)
        assertTrue(failed)

        engine.stop()
    }

    private class FakeCallSource(initial: Boolean = false) : CallSource {
        val mutable = MutableStateFlow(initial)
        override val inCall: StateFlow<Boolean> = mutable.asStateFlow()
        var acquired = false
        override fun acquire(): AutoCloseable {
            acquired = true
            return AutoCloseable { acquired = false }
        }
    }

    @Test fun `active call defers enabling airplane mode until call ends`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 2, requireValidatedInternet = true))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val calls = FakeCallSource(initial = true)
        val controller = FakeController(store)

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = {},
            onFailure = {},
            dispatcher = dispatcher,
            callSource = calls,
        )

        engine.start()
        runCurrent()
        assertTrue(calls.acquired)
        assertEquals(DefaultEngineStrings.callInProgress, store.state.value.status)

        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(controller.isEnabled())
        assertTrue(controller.setCalls.isEmpty())

        // Call ends: automation should now schedule and enable airplane mode after connectDelay.
        calls.mutable.value = false
        runCurrent()
        advanceTimeBy(1_999)
        runCurrent()
        assertFalse(controller.isEnabled())

        advanceTimeBy(1)
        runCurrent()
        assertTrue(controller.isEnabled())
        assertEquals(listOf(true), controller.setCalls)

        engine.stop()
        assertFalse(calls.acquired)
    }

    private class FakeWakeLock : TransitionWakeLock {
        var held = false
        var acquireCount = 0
        override fun acquire(timeoutMs: Long): AutoCloseable {
            held = true
            acquireCount++
            return AutoCloseable { held = false }
        }
    }

    @Test fun `transient disable failures retry and restore cellular while holding wake lock`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, disconnectDelay = 2))
        val wifi = FakeWifi(WifiState(connected = false, validated = false))
        val controller = FakeController(store, airplane = true).apply {
            transientFailures = 2
        }
        val wakeLock = FakeWakeLock()
        var failed = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = {},
            onFailure = { failed = true },
            dispatcher = dispatcher,
            wakeLock = wakeLock,
        )

        engine.start()
        runCurrent()
        assertTrue(wakeLock.held)
        assertTrue(controller.isEnabled())

        // Disconnect delay elapses -> attempt 1 fails, schedules 2s retry.
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, controller.setAttempts)
        assertTrue(wakeLock.held)
        assertTrue(controller.isEnabled())

        // Retry 1 fails -> schedules 2s retry.
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, controller.setAttempts)
        assertTrue(wakeLock.held)

        // Retry 2 succeeds -> cellular restored, wake lock released, automation stays enabled.
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(3, controller.setAttempts)
        assertFalse(controller.isEnabled())
        assertTrue(store.state.value.enabled)
        assertFalse(failed)
        assertFalse(wakeLock.held)

        engine.stop()
    }

    @Test fun `missing permission fails immediately without retrying and releases wake lock`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, disconnectDelay = 1))
        val wifi = FakeWifi(WifiState(connected = false, validated = false))
        val controller = FakeController(store, airplane = true).apply {
            permission = false
            setError = IllegalStateException("No permission")
        }
        val wakeLock = FakeWakeLock()
        var failed = false

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { AutoCloseable {} },
            onFinished = {},
            onFailure = { failed = true },
            dispatcher = dispatcher,
            wakeLock = wakeLock,
        )

        engine.start()
        runCurrent()
        assertTrue(wakeLock.held)

        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, controller.setAttempts)
        assertFalse(store.state.value.enabled)
        assertTrue(failed)
        assertFalse(wakeLock.held)

        engine.stop()
    }

    @Test fun `manual toggle off then on while on wifi still restores cellular when leaving wifi`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore(FlightState(enabled = true, connectDelay = 1, disconnectDelay = 2))
        val wifi = FakeWifi(WifiState(connected = true, validated = true))
        val controller = FakeController(store, airplane = true)
        var triggerAirplaneChange: (() -> Unit)? = null

        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = {},
            onFailure = {},
            dispatcher = dispatcher,
        )

        engine.start()
        runCurrent()

        // User manually toggles airplane mode off, then back on while still on Wi-Fi.
        controller.airplane = false
        triggerAirplaneChange?.invoke()
        runCurrent()
        controller.airplane = true
        triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(store.state.value.manualOverride)

        // Leaving Wi-Fi clears the override and restores cellular after disconnectDelay.
        wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        assertFalse(store.state.value.manualOverride)

        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(controller.isEnabled())
        assertEquals(listOf(false), controller.setCalls)

        engine.stop()
    }
}
