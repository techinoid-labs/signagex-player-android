package com.signagex.ai.data.mqtt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A screen waiting to be paired keeps announcing itself; a replayed delete is applied once. */
class PairingAnnounceTest {

    @Test
    fun `an unpaired screen being set up announces itself`() {
        assertTrue(PairingAnnounce.awaitingPairing(paired = false, action = "action_setup_player"))
        assertTrue(PairingAnnounce.awaitingPairing(paired = false, action = null))
    }

    @Test
    fun `a paired screen does not announce`() {
        assertFalse(PairingAnnounce.awaitingPairing(paired = true, action = "action_setup_player"))
    }

    @Test
    fun `a stopped screen does not announce`() {
        assertFalse(PairingAnnounce.awaitingPairing(paired = false, action = PairingAnnounce.STOP_ACTION))
    }

    @Test
    fun `the re-send falls inside the CMS's 15 second pairing wait`() {
        assertTrue(PairingAnnounce.INTERVAL_MS < 15_000L)
    }

    @Test
    fun `a live delete is always applied`() {
        assertTrue(PairingAnnounce.applyDelete(retained = false, deletedSincePaired = false))
        assertTrue(PairingAnnounce.applyDelete(retained = false, deletedSincePaired = true))
    }

    @Test
    fun `a retained delete is applied once, for a screen that was off when it was removed`() {
        assertTrue(PairingAnnounce.applyDelete(retained = true, deletedSincePaired = false))
    }

    @Test
    fun `a replayed delete before the next pairing is skipped`() {
        assertFalse(PairingAnnounce.applyDelete(retained = true, deletedSincePaired = true))
    }
}
