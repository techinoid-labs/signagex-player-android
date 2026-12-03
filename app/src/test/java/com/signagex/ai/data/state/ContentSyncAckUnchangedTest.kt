package com.signagex.ai.data.state

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A publish skipped as unchanged (re-send or retained replay) gets no playback pass. */
class ContentSyncAckUnchangedTest {

    private fun push(syncId: String) = JSONObject().put("action", "publish_campaign").put("sync_id", syncId)

    @After
    fun clear() {
        ContentSyncAck.releaseHeld()
        ContentSyncAck.drain(null)
    }

    @Test
    fun `an unchanged replay on an idle screen is acknowledged ok at once and leaves nothing waiting`() {
        ContentSyncAck.expect(push("r-1"))

        val ack = ContentSyncAck.unchanged()

        assertNotNull(ack)
        assertEquals("ok", ack!!.getString("status"))
        assertEquals("publish_campaign", ack.getString("received_action"))
        assertEquals("r-1", ack.getString("sync_id"))
        assertTrue("no dangling expect for a later pass", ContentSyncAck.drain(null).isEmpty())
    }

    @Test
    fun `while a pass is applying the same content, that pass acknowledges the replay`() {
        ContentSyncAck.expect(push("live-1"))   // applied, files still downloading
        ContentSyncAck.expect(push("replay-1")) // reconnect mid-download

        assertNull(ContentSyncAck.unchanged())
        val acks = ContentSyncAck.drain(null).map { it.getString("sync_id") }
        assertEquals(listOf("live-1", "replay-1"), acks)
    }

    @Test
    fun `while newer content is held, the replay is not reported ok`() {
        ContentSyncAck.expect(push("held-1"))
        ContentSyncAck.holdPending()
        ContentSyncAck.expect(push("replay-1"))

        assertNull(ContentSyncAck.unchanged())
        assertTrue("an unrelated pass acknowledges nothing", ContentSyncAck.drain(null).isEmpty())
        ContentSyncAck.releaseHeld()
        assertEquals(listOf("held-1"), ContentSyncAck.drain(null).map { it.getString("sync_id") })
    }

    @Test
    fun `after a failed pass the replay waits for the next good pass`() {
        ContentSyncAck.expect(push("p-1"))
        ContentSyncAck.drain("download failed")
        ContentSyncAck.expect(push("replay-1"))

        assertNull(ContentSyncAck.unchanged())
        val acks = ContentSyncAck.drain(null)
        assertEquals(listOf("p-1", "replay-1"), acks.map { it.getString("sync_id") })
        assertTrue(acks.all { it.getString("status") == "ok" })
    }

    @Test
    fun `nothing expected, nothing to acknowledge`() {
        assertNull(ContentSyncAck.unchanged())
    }
}
