package com.signagex.ai.data.mqtt

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistReplayTest {

    private fun campaigns(vararg ids: String) =
        JSONArray().apply { ids.forEach { put(JSONObject().put("id", it).put("name", "c-$it")) } }

    private fun publish(vararg ids: String, extra: JSONObject.() -> Unit = {}) =
        JSONObject().put("action", "publish_campaign")
            .put("data", JSONObject().put("playerCampaigns", campaigns(*ids)))
            .apply(extra)

    @Test
    fun `a retained replay of the playing playlist is skipped`() {
        assertTrue(PlaylistReplay.skipUnchanged(resend = false, retained = true, samePlaylist = true))
    }

    @Test
    fun `a retained replay that differs is applied - the screen missed it while offline`() {
        assertFalse(PlaylistReplay.skipUnchanged(resend = false, retained = true, samePlaylist = false))
    }

    @Test
    fun `resend behaviour is unchanged`() {
        assertTrue(PlaylistReplay.skipUnchanged(resend = true, retained = false, samePlaylist = true))
        assertFalse(PlaylistReplay.skipUnchanged(resend = true, retained = false, samePlaylist = false))
    }

    @Test
    fun `a live publish always applies, even when identical`() {
        assertFalse(PlaylistReplay.skipUnchanged(resend = false, retained = false, samePlaylist = true))
        assertFalse(PlaylistReplay.skipUnchanged(resend = false, retained = false, samePlaylist = false))
    }

    @Test
    fun `same campaigns match whatever the envelope says`() {
        val cached = publish("a", "b") { put("sync_id", "s-1") }.toString()
        val replay = publish("a", "b") { put("sync_id", "s-2"); put("_retained", true) }
        assertTrue(PlaylistReplay.samePlaylist(cached, replay.getJSONObject("data")))
    }

    @Test
    fun `different or missing cached campaigns never match`() {
        val cached = publish("a", "b").toString()
        assertFalse(PlaylistReplay.samePlaylist(cached, publish("a").getJSONObject("data")))
        assertFalse(PlaylistReplay.samePlaylist(cached, publish("b", "a").getJSONObject("data")))
        assertFalse(PlaylistReplay.samePlaylist(null, publish("a").getJSONObject("data")))
        assertFalse(PlaylistReplay.samePlaylist("", publish("a").getJSONObject("data")))
        assertFalse(PlaylistReplay.samePlaylist("not json", publish("a").getJSONObject("data")))
    }

    @Test
    fun `only player_status presence is retained by default`() {
        assertTrue(MqttRetainPolicy.retain("abc123/player_status", null))
        for (topic in listOf("abc123", "abc123/remote/v2/events", "abc123/kiosk")) {
            assertFalse(topic, MqttRetainPolicy.retain(topic, null))
        }
    }

    @Test
    fun `an explicit choice wins`() {
        assertTrue("remote v2 hello", MqttRetainPolicy.retain("abc123/remote/v2/hello", true))
        assertFalse(MqttRetainPolicy.retain("abc123/player_status", false))
        assertEquals(false, MqttRetainPolicy.retain("abc123", false))
    }
}
