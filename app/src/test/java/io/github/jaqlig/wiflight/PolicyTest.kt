package io.github.jaqlig.wiflight

import org.junit.Assert.assertEquals
import org.junit.Test

class PolicyTest {
    @Test fun `stable wifi enables flight mode`() {
        assertEquals(Decision.ENABLE, decide(PolicyInput(true, true, false)))
    }
    @Test fun `wifi loss restores cellular regardless of who enabled airplane mode`() {
        assertEquals(Decision.DISABLE, decide(PolicyInput(true, false, true)))
    }
    @Test fun `pause leaves airplane mode as-is`() {
        assertEquals(Decision.NONE, decide(PolicyInput(false, true, true)))
        assertEquals(Decision.NONE, decide(PolicyInput(false, false, true)))
        assertEquals(Decision.NONE, decide(PolicyInput(false, true, false)))
    }
    @Test fun `repeated observations do not toggle`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, true)))
        assertEquals(Decision.NONE, decide(PolicyInput(true, false, false)))
    }
    @Test fun `manual airplane off stays off on the same wifi while automation remains enabled`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, false, manualOverrideWifi = true)))
    }
    @Test fun `manual airplane on stays on while disconnected from wifi`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, false, true, manualOverrideWifi = false)))
    }
    @Test fun `wifi connection change ends manual override`() {
        assertEquals(Decision.ENABLE, decide(PolicyInput(true, true, false, manualOverrideWifi = false)))
        assertEquals(Decision.DISABLE, decide(PolicyInput(true, false, true, manualOverrideWifi = true)))
    }
    @Test fun `internet requirement blocks offline wifi and captive portals`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, false,
            requireValidatedInternet = true, wifiValidated = false)))
    }
    @Test fun `validated wifi allows enabling airplane mode`() {
        assertEquals(Decision.ENABLE, decide(PolicyInput(true, true, false,
            requireValidatedInternet = true, wifiValidated = true)))
    }
    @Test fun `validation loss restores cellular even when wifi stays connected`() {
        assertEquals(Decision.DISABLE, decide(PolicyInput(true, true, true,
            requireValidatedInternet = true, wifiValidated = false)))
    }
    @Test fun `optional validation preserves connection only behavior`() {
        assertEquals(Decision.ENABLE, decide(PolicyInput(true, true, false,
            requireValidatedInternet = false, wifiValidated = false)))
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, true,
            requireValidatedInternet = false, wifiValidated = false)))
    }
    @Test fun `stale validation on a disconnected network cannot enable airplane mode`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, false, false,
            requireValidatedInternet = true, wifiValidated = true)))
    }
    @Test fun `manual choice remains respected during internet validation changes`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, false, manualOverrideWifi = true,
            requireValidatedInternet = true, wifiValidated = true)))
    }
    @Test fun `active call defers enabling airplane mode`() {
        assertEquals(Decision.NONE, decide(PolicyInput(true, true, false,
            requireValidatedInternet = true, wifiValidated = true, inCall = true)))
    }
    @Test fun `active call never blocks restoring cellular when wifi disconnects`() {
        assertEquals(Decision.DISABLE, decide(PolicyInput(true, false, true, inCall = true)))
    }
}
