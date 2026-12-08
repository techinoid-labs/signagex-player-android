package com.signagex.ai.data.state

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C7: a publish held by the download rules is answered `held` at once, then `ok` once applied. */
class ContentSyncAckHeldTest {

    private fun push(syncId: String?) = JSONObject().put("action", "publish_campaign").apply {
        syncId?.let { put("sync_id", it) }
    }

    @After
    fun clear() {
        ContentSyncAck.releaseHeld()
        ContentSyncAck.drain(null)
    }

    @Test
    fun `a held publish is answered held at once with its sync id and sender`() {
        ContentSyncAck.expect(push("s-1"))

        val acks = ContentSyncAck.holdPending()

        assertEquals(1, acks.size)
        val ack = acks.single()
        assertEquals("content_synced", ack.getString("action"))
        assertEquals("held", ack.getString("status"))
        assertEquals("publish_campaign", ack.getString("received_action"))
        assertEquals("s-1", ack.getString("sync_id"))
        assertEquals("android", ack.getString("sender"))
        assertFalse(ack.has("error"))
        assertTrue("a pass of the old content must not acknowledge it", ContentSyncAck.drain(null).isEmpty())
    }

    @Test
    fun `a push without a sync id is still answered held, without one`() {
        ContentSyncAck.expect(push(null))

        val ack = ContentSyncAck.holdPending().single()

        assertEquals("held", ack.getString("status"))
        assertFalse(ack.has("sync_id"))
    }

    @Test
    fun `once the held publish is applied the pass answers ok`() {
        ContentSyncAck.expect(push("s-1"))
        ContentSyncAck.holdPending()

        ContentSyncAck.releaseHeld()
        val acks = ContentSyncAck.drain(null)

        assertEquals(listOf("ok"), acks.map { it.getString("status") })
        assertEquals("s-1", acks.single().getString("sync_id"))
    }

    @Test
    fun `a newer held publish is answered held once, the older one is not repeated`() {
        ContentSyncAck.expect(push("s-1"))
        assertEquals(listOf("s-1"), ContentSyncAck.holdPending().map { it.getString("sync_id") })

        ContentSyncAck.expect(push("s-2"))
        assertEquals(listOf("s-2"), ContentSyncAck.holdPending().map { it.getString("sync_id") })

        ContentSyncAck.releaseHeld()
        assertEquals(setOf("s-1", "s-2"), ContentSyncAck.drain(null).map { it.getString("sync_id") }.toSet())
    }

    @Test
    fun `a failed apply of the held publish answers error`() {
        ContentSyncAck.expect(push("s-1"))
        ContentSyncAck.holdPending()

        ContentSyncAck.releaseHeld()
        val ack = ContentSyncAck.drain("disk full").single()

        assertEquals("error", ack.getString("status"))
        assertEquals("disk full", ack.getString("error"))
    }
}
