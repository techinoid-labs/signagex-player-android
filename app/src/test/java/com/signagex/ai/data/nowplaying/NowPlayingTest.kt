package com.signagex.ai.data.nowplaying

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingTest {

    @Test
    fun `builds the full now_playing message for a playlist item`() {
        val state = NowPlaying.State(
            key = "content_42", name = "Lobby", reason = "scheduled",
            childIndex = 2, childId = "m-3", childName = null,
            mediaUrl = "https://cdn/x.mp4", mediaType = "video",
            startedAt = 1_000L, durationS = 15, zoneCount = 1,
        )
        val json = NowPlaying.build(state, sentAt = 1_050L)
        assertEquals("now_playing", json.getString("action"))
        assertEquals("android", json.getString("sender"))
        val data = json.getJSONObject("data")
        assertEquals("content_42", data.getString("key"))
        assertEquals("Lobby", data.getString("name"))
        assertEquals("scheduled", data.getString("reason"))
        assertEquals(2, data.getInt("child_index"))
        assertEquals("m-3", data.getString("child_id"))
        assertTrue(data.isNull("child_name"))
        assertEquals("https://cdn/x.mp4", data.getString("media_url"))
        assertEquals("video", data.getString("media_type"))
        assertEquals(1_000L, data.getLong("started_at"))
        assertEquals(15, data.getInt("duration_s"))
        assertEquals(1_050L, data.getLong("sent_at"))
        assertEquals(1, data.getInt("zone_count"))
    }

    @Test
    fun `screen states carry explicit nulls, never missing keys`() {
        val json = NowPlaying.build(
            NowPlaying.State(key = "off_hours", name = null, reason = "off_hours", startedAt = 5L),
            sentAt = 6L,
        )
        val data = json.getJSONObject("data")
        for (k in listOf("name", "child_index", "child_id", "child_name", "media_url", "media_type", "duration_s", "zone_count")) {
            assertTrue("$k should be null", data.has(k) && data.isNull(k))
        }
        // Round-trips as JSON text.
        assertEquals("off_hours", JSONObject(json.toString()).getJSONObject("data").getString("key"))
    }

    @Test
    fun `interactivity content is keyed apart from loop items`() {
        assertEquals("interactivity_abc", NowPlaying.keyFor("abc", "create_interactivity"))
        assertEquals("interactivity_abc", NowPlaying.keyFor("interactivity_abc", "create_interactivity"))
        assertEquals("content_1", NowPlaying.keyFor("content_1", "playbackType"))
    }

    @Test
    fun `throttle drops the same key and child within 300ms only`() {
        val t = NowPlaying.Throttle(300)
        assertTrue(t.shouldSend("a", 0, 1_000))
        assertFalse(t.shouldSend("a", 0, 1_200))
        assertTrue(t.shouldSend("a", 1, 1_250)) // next child
        assertTrue(t.shouldSend("b", 1, 1_260)) // other layout
        assertTrue(t.shouldSend("b", 1, 1_600)) // window passed
        assertTrue(t.shouldSend("b", null, 1_610))
        assertFalse(t.shouldSend("b", null, 1_700))
    }
}
