package com.signagex.ai.data.state

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a republish of the current content supersedes held content - both acknowledged ok, nothing left`() {
        ContentSyncAck.expect(push("held-1"))
        ContentSyncAck.holdPending()
        ContentSyncAck.expect(push("back-1"))   // CMS put the screen back on what it shows

        val acks = ContentSyncAck.supersedeHeld()

        assertEquals(listOf("held-1", "back-1"), acks.map { it.getString("sync_id") })
        assertTrue(acks.all { it.getString("status") == "ok" })
        ContentSyncAck.releaseHeld()
        assertTrue("held pushes are gone, not re-acknowledged later", ContentSyncAck.drain(null).isEmpty())
    }

    @Test
    fun `superseding held content after a failed pass waits for the next good pass`() {
        ContentSyncAck.expect(push("p-1"))
        ContentSyncAck.drain("download failed")
        assertTrue(ContentSyncAck.lastPassFailed())
        ContentSyncAck.expect(push("held-1"))
        ContentSyncAck.holdPending()
        ContentSyncAck.expect(push("back-1"))

        assertTrue(ContentSyncAck.supersedeHeld().isEmpty())
        val acks = ContentSyncAck.drain(null)
        assertEquals(listOf("p-1", "held-1", "back-1"), acks.map { it.getString("sync_id") })
        assertTrue(acks.all { it.getString("status") == "ok" })
        assertFalse(ContentSyncAck.lastPassFailed())
    }

    @Test
    fun `superseding held content while a pass is under way leaves the acks to that pass`() {
        ContentSyncAck.expect(push("live-1"))
        ContentSyncAck.expect(push("held-1"))
        ContentSyncAck.holdPending()          // holds every waiting publish, as the real flow does
        ContentSyncAck.releaseHeld()          // ...live-1 back to pending to model a running pass
        ContentSyncAck.expect(push("held-2"))
        ContentSyncAck.holdPending()
        ContentSyncAck.expect(push("live-2"))
        ContentSyncAck.expect(push("back-1"))

        assertTrue(ContentSyncAck.supersedeHeld().isEmpty())
        val acks = ContentSyncAck.drain(null).map { it.getString("sync_id") }.toSet()
        assertEquals(setOf("live-1", "held-1", "held-2", "live-2", "back-1"), acks)
    }

    @Test
    fun `nothing expected, nothing to acknowledge`() {
        assertNull(ContentSyncAck.unchanged())
    }
}
