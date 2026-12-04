package com.signagex.ai.data.state

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldPlaylistTest {

    private fun push(syncId: String) = JSONObject().put("action", "publish_campaign").put("sync_id", syncId)

    @After
    fun clear() {
        // ContentSyncAck is process-wide: leave nothing behind for other tests.
        ContentSyncAck.releaseHeld()
        ContentSyncAck.drain(null)
    }

    @Test
    fun `while a publish is held, player_details carries no content state`() {
        val state = JSONObject()
            .put("content_change_at", "2026-12-01T08:00:00.000Z")
            .put("content_synced_at", "2026-12-01T08:01:00.000Z")
            .put("content_sync_status", "complete")

        val held = HeldPlaylist.reportableContentState(state, held = true)
        assertEquals("the CMS keeps its own publish stamp", 0, held.length())

        val applied = HeldPlaylist.reportableContentState(state, held = false)
        assertEquals("reported as before once applied", state.toString(), applied.toString())
    }

    @Test
    fun `held only while downloads are not allowed and a file is missing`() {
        assertTrue(HeldPlaylist.shouldHold(downloadsAllowed = false, missingFiles = 3))
        assertFalse("every file on the screen: applies at once", HeldPlaylist.shouldHold(false, 0))
        assertFalse("downloads allowed", HeldPlaylist.shouldHold(true, 3))
    }

    @Test
    fun `a held publish is not acknowledged by an unrelated playback pass`() {
        ContentSyncAck.expect(push("held-1"))
        ContentSyncAck.holdPending()
        // e.g. the current playlist restarting after working hours open
        assertTrue(ContentSyncAck.drain(null).isEmpty())
    }

    @Test
    fun `released, the next pass acknowledges the held publish and those it superseded`() {
        ContentSyncAck.expect(push("older"))
        ContentSyncAck.holdPending()
        ContentSyncAck.expect(push("newer"))
        ContentSyncAck.holdPending()
        ContentSyncAck.releaseHeld()
        val acks = ContentSyncAck.drain(null)
        assertEquals(listOf("older", "newer"), acks.map { it.optString("sync_id") })
        assertTrue(acks.all { it.optString("status") == "ok" })
    }

    @Test
    fun `holding leaves other pending pushes alone`() {
        ContentSyncAck.expect(JSONObject().put("action", "remove_campaign").put("sync_id", "r1"))
        ContentSyncAck.expect(push("p1"))
        ContentSyncAck.holdPending()
        assertEquals(listOf("r1"), ContentSyncAck.drain(null).map { it.optString("sync_id") })
    }
}
