package com.signagex.ai.data.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** C2: the playback line the backend reads (PLAYBACK_LOG = /^(Playing campaign: |Current Campaign$)/). */
class PlaybackLineTest {

    @Test
    fun `the line names the campaign and its id, or just the name without an id`() {
        assertEquals("Playing campaign: Lobby (c-1)", PlaybackLine.format(" Lobby ", "c-1"))
        assertEquals("Playing campaign: Menu", PlaybackLine.format("Menu", null))
        assertEquals("Playing campaign: Menu", PlaybackLine.format("Menu", "  "))
    }

    @Test
    fun `sent only when what is playing changes`() {
        val line = PlaybackLine()
        assertEquals("Playing campaign: A (1)", line.announce("A", "1"))
        assertNull("one campaign looping is one line", line.announce("A", "1"))
        assertEquals("Playing campaign: B (2)", line.announce("B", "2"))
        assertEquals("Playing campaign: A (1)", line.announce("A", "1"))
    }

    @Test
    fun `sent once more after a reconnect, and forgotten when nothing plays`() {
        val line = PlaybackLine()
        assertNull("nothing announced yet", line.reannounce())
        line.announce("A", "1")
        assertEquals("Playing campaign: A (1)", line.reannounce())
        assertEquals("Playing campaign: A (1)", line.reannounce())

        line.forget()
        assertNull(line.reannounce())
        assertEquals("the same campaign is news again", "Playing campaign: A (1)", line.announce("A", "1"))
    }

    @Test
    fun `the message is a player_logs line`() {
        val json = PlaybackLine.message("Playing campaign: A (1)", "2026-12-08 10:00:00")
        assertEquals("player_logs", json.getString("action"))
        assertEquals("Playing campaign: A (1)", json.getString("log"))
        assertEquals("", json.getString("name"))
        assertEquals("2026-12-08 10:00:00", json.getString("date_time"))
        assertEquals("android", json.getString("sender"))
    }
}
