package io.github.jaqlig.wiflight

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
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

    private class FakeCallSource(initial: Boolean = false) : CallSource {
        val mutable = MutableStateFlow(initial)
        override val inCall: StateFlow<Boolean> = mutable.asStateFlow()
        var acquired = false
        override fun acquire(): AutoCloseable {
            acquired = true
            return AutoCloseable { acquired = false }
        }
    }

    private class FakeWakeLock : TransitionWakeLock {
        var held = false
        override fun acquire(timeoutMs: Long): AutoCloseable {
            held = true
            return AutoCloseable { held = false }
        }
    }

    private class FakeController(var airplane: Boolean = false) : AirplaneModeController {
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

    private class Harness(
        val store: FakeStore,
        val wifi: FakeWifi,
        val calls: FakeCallSource,
        val controller: FakeController,
        val wakeLock: FakeWakeLock,
        dispatcher: TestDispatcher,
    ) {
        var triggerAirplaneChange: (() -> Unit)? = null
        var finished = false
        var failed = false
        val engine = AutomationEngine(
            store = store,
            controller = controller,
            wifi = wifi,
            observeAirplaneMode = { onChange ->
                triggerAirplaneChange = onChange
                AutoCloseable { triggerAirplaneChange = null }
            },
            onFinished = { finished = true },
            onFailure = { failed = true },
            dispatcher = dispatcher,
            callSource = calls,
            wakeLock = wakeLock,
        )
    }

    private fun TestScope.harness(
        state: FlightState = FlightState(enabled = true),
        wifi: WifiState = WifiState(connected = true, validated = true),
        airplane: Boolean = false,
        inCall: Boolean = false,
    ) = Harness(
        store = FakeStore(state),
        wifi = FakeWifi(wifi),
        calls = FakeCallSource(inCall),
        controller = FakeController(airplane),
        wakeLock = FakeWakeLock(),
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    @Test fun `enables airplane mode after connect delay and restores cellular after disconnect delay`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 3, disconnectDelay = 2, requireValidatedInternet = true))
        h.engine.start()
        runCurrent()
        assertFalse(h.controller.isEnabled())

        advanceTimeBy(2_999); runCurrent()
        assertFalse(h.controller.isEnabled())

        advanceTimeBy(1); runCurrent()
        assertTrue(h.controller.isEnabled())

        // Complete the 1-second post-enable Wi-Fi stability check.
        advanceTimeBy(1_000); runCurrent()

        h.wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        advanceTimeBy(1_999); runCurrent()
        assertTrue(h.controller.isEnabled())

        advanceTimeBy(1); runCurrent()
        assertFalse(h.controller.isEnabled())
        assertEquals(listOf(true, false), h.controller.setCalls)

        h.engine.stop()
        assertFalse(h.wifi.acquired)
    }

    @Test fun `delayed airplane observer callback after busy clears is not treated as manual change`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1, pauseOnManualChange = true, requireValidatedInternet = true))
        // Simulate ContentObserver.onChange firing right after controller.busy resets to false,
        // before setEnabled() returns to AutomationEngine.
        h.controller.onAfterSetEnabled = { h.triggerAirplaneChange?.invoke() }

        h.engine.start()
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        advanceTimeBy(1_000); runCurrent()

        assertTrue(h.controller.isEnabled())
        assertTrue(h.store.state.value.enabled)
        assertFalse(h.store.state.value.manualOverride)

        // A second late observer callback after setEnabled() returns should also be ignored.
        h.triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(h.store.state.value.enabled)

        h.engine.stop()
    }

    @Test fun `manual airplane mode change is respected until wifi changes`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1, pauseOnManualChange = false))
        h.engine.start()
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertTrue(h.controller.isEnabled())

        // User manually disables airplane mode while still on Wi-Fi.
        h.controller.airplane = false
        h.triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(h.store.state.value.enabled)
        assertTrue(h.store.state.value.manualOverride)

        // Should stay off while Wi-Fi remains connected.
        advanceTimeBy(5_000); runCurrent()
        assertFalse(h.controller.isEnabled())

        // Disconnecting and reconnecting Wi-Fi clears the override and re-enables airplane mode.
        h.wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        assertFalse(h.store.state.value.manualOverride)

        h.wifi.mutable.value = WifiState(connected = true, validated = true)
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertTrue(h.controller.isEnabled())

        h.engine.stop()
    }

    @Test fun `manual airplane mode change pauses automation when pauseOnManualChange is enabled`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1, pauseOnManualChange = true))
        h.engine.start()
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertTrue(h.controller.isEnabled())

        h.controller.airplane = false
        h.triggerAirplaneChange?.invoke()
        runCurrent()

        assertFalse(h.store.state.value.enabled)
        assertTrue(h.finished)

        h.engine.stop()
    }

    @Test fun `wifi drop during enable stops automation and restores cellular`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1, disconnectDelay = 3))
        h.controller.onAfterSetEnabled = { enabled ->
            if (enabled) h.wifi.mutable.value = WifiState(connected = false, validated = false)
        }

        h.engine.start()
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        // Wait for the 1-second post-enable stability check.
        advanceTimeBy(1_000); runCurrent()

        assertFalse(h.store.state.value.enabled)
        assertFalse(h.controller.isEnabled())
        assertEquals(listOf(true, false), h.controller.setCalls)
        assertTrue(h.finished)

        h.engine.stop()
    }

    @Test fun `controller failure pauses automation and invokes onFailure`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1))
        h.controller.setError = IllegalStateException("Simulated failure")

        h.engine.start()
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        advanceTimeBy(2_000); runCurrent()

        assertFalse(h.store.state.value.enabled)
        assertTrue(h.failed)
        assertEquals(2, h.controller.setAttempts)

        h.engine.stop()
    }

    @Test fun `recovery failure pauses automation and invokes onFailure`() = runTest {
        val h = harness(FlightState(enabled = true), wifi = WifiState())
        h.controller.recoveryError = IllegalStateException("Permission revoked")

        h.engine.start()
        runCurrent()

        assertFalse(h.store.state.value.enabled)
        assertTrue(h.failed)

        h.engine.stop()
    }

    @Test fun `active call defers enabling airplane mode until call ends`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 2, requireValidatedInternet = true), inCall = true)
        h.engine.start()
        runCurrent()
        assertTrue(h.calls.acquired)
        assertEquals(EngineStrings.Default.callInProgress, h.store.state.value.status)

        advanceTimeBy(5_000); runCurrent()
        assertFalse(h.controller.isEnabled())
        assertTrue(h.controller.setCalls.isEmpty())

        // Call ends: automation should now schedule and enable airplane mode after connectDelay.
        h.calls.mutable.value = false
        runCurrent()
        advanceTimeBy(1_999); runCurrent()
        assertFalse(h.controller.isEnabled())

        advanceTimeBy(1); runCurrent()
        assertTrue(h.controller.isEnabled())
        assertEquals(listOf(true), h.controller.setCalls)

        h.engine.stop()
        assertFalse(h.calls.acquired)
    }

    @Test fun `transient disable failures retry and restore cellular while holding wake lock`() = runTest {
        val h = harness(FlightState(enabled = true, disconnectDelay = 2), wifi = WifiState(), airplane = true)
        h.controller.transientFailures = 2

        h.engine.start()
        runCurrent()
        assertTrue(h.wakeLock.held)
        assertTrue(h.controller.isEnabled())

        // Disconnect delay elapses -> attempt 1 fails, schedules 2s retry.
        advanceTimeBy(2_000); runCurrent()
        assertEquals(1, h.controller.setAttempts)
        assertTrue(h.wakeLock.held)
        assertTrue(h.controller.isEnabled())

        // Retry 1 fails -> schedules 2s retry.
        advanceTimeBy(2_000); runCurrent()
        assertEquals(2, h.controller.setAttempts)
        assertTrue(h.wakeLock.held)

        // Retry 2 succeeds -> cellular restored, wake lock released, automation stays enabled.
        advanceTimeBy(2_000); runCurrent()
        assertEquals(3, h.controller.setAttempts)
        assertFalse(h.controller.isEnabled())
        assertTrue(h.store.state.value.enabled)
        assertFalse(h.failed)
        assertFalse(h.wakeLock.held)

        h.engine.stop()
    }

    @Test fun `missing permission fails immediately without retrying and releases wake lock`() = runTest {
        val h = harness(FlightState(enabled = true, disconnectDelay = 1), wifi = WifiState(), airplane = true)
        h.controller.permission = false
        h.controller.setError = IllegalStateException("No permission")

        h.engine.start()
        runCurrent()
        assertTrue(h.wakeLock.held)

        advanceTimeBy(1_000); runCurrent()

        assertEquals(1, h.controller.setAttempts)
        assertFalse(h.store.state.value.enabled)
        assertTrue(h.failed)
        assertFalse(h.wakeLock.held)

        h.engine.stop()
    }

    @Test fun `manual toggle off then on while on wifi still restores cellular when leaving wifi`() = runTest {
        val h = harness(FlightState(enabled = true, connectDelay = 1, disconnectDelay = 2), airplane = true)
        h.engine.start()
        runCurrent()

        // User manually toggles airplane mode off, then back on while still on Wi-Fi.
        h.controller.airplane = false
        h.triggerAirplaneChange?.invoke()
        runCurrent()
        h.controller.airplane = true
        h.triggerAirplaneChange?.invoke()
        runCurrent()
        assertTrue(h.store.state.value.manualOverride)

        // Leaving Wi-Fi clears the override and restores cellular after disconnectDelay.
        h.wifi.mutable.value = WifiState(connected = false, validated = false)
        runCurrent()
        assertFalse(h.store.state.value.manualOverride)

        advanceTimeBy(2_000); runCurrent()
        assertFalse(h.controller.isEnabled())
        assertEquals(listOf(false), h.controller.setCalls)

        h.engine.stop()
    }
}
