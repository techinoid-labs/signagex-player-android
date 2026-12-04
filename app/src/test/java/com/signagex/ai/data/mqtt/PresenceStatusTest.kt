package com.signagex.ai.data.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** player_status carries the connection's session in the beat and the Last Will (backend 713acf20). */
class PresenceStatusTest {

    @Test
    fun `online and the Last Will name the same session`() {
        val session = PresenceStatus.newSession()
        val online = PresenceStatus.online(session, 1_000L)
        val will = PresenceStatus.offlineWill(session, 500L)
        assertEquals("online", online.getString("status"))
        assertEquals("offline", will.getString("status"))
        assertEquals(session, online.getString("session"))
        assertEquals(session, will.getString("session"))
        assertEquals(1_000L, online.getLong("ts"))
        assertEquals(500L, will.getLong("connected_at"))
    }

    @Test
    fun `each connection gets its own session`() {
        val a = PresenceStatus.newSession()
        val b = PresenceStatus.newSession()
        assertNotEquals(a, b)
        assertTrue(a.isNotBlank())
    }

    @Test
    fun `beat is fast enough for the backend's 30 s class`() {
        // The backend marks a screen a fast beater when two beats are closer than 90 s.
        assertTrue(PresenceStatus.BEAT_MS < 90_000L)
    }
}
