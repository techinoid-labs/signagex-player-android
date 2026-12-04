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

    private val complete = { true }
    private val incomplete = { false }

    private fun skip(resend: Boolean, retained: Boolean, same: Boolean, screenComplete: () -> Boolean = complete) =
        PlaylistReplay.skipUnchanged(resend = resend, retained = retained, samePlaylist = same, screenComplete = screenComplete)

    @Test
    fun `a retained replay of the playing playlist is skipped`() {
        assertTrue(skip(resend = false, retained = true, same = true))
    }

    @Test
    fun `a retained replay that differs is applied - the screen missed it while offline`() {
        assertFalse(skip(resend = false, retained = true, same = false))
    }

    @Test
    fun `resend behaviour is unchanged`() {
        assertTrue(skip(resend = true, retained = false, same = true))
        assertFalse(skip(resend = true, retained = false, same = false))
    }

    @Test
    fun `re-sends and replays skip even on an incomplete screen, as before`() {
        assertTrue(skip(resend = true, retained = false, same = true, screenComplete = incomplete))
        assertTrue(skip(resend = false, retained = true, same = true, screenComplete = incomplete))
    }

    @Test
    fun `an identical live republish is skipped - a live web page is not reloaded`() {
        assertTrue(skip(resend = false, retained = false, same = true))
    }

    @Test
    fun `an identical live republish still applies when the screen is incomplete - it is the retry`() {
        assertFalse(skip(resend = false, retained = false, same = true, screenComplete = incomplete))
    }

    @Test
    fun `a live publish that differs always applies`() {
        assertFalse(skip(resend = false, retained = false, same = false))
    }

    @Test
    fun `completeness is not checked when the playlist differs or for re-sends`() {
        var checked = false
        val probe = { checked = true; true }
        skip(resend = false, retained = false, same = false, screenComplete = probe)
        skip(resend = true, retained = false, same = true, screenComplete = probe)
        assertFalse(checked)
    }

    @Test
    fun `only a new publish drops held content`() {
        assertTrue(PlaylistReplay.dropsHeld(resend = false, retained = false, heldWaiting = true))
        assertFalse(PlaylistReplay.dropsHeld(resend = true, retained = false, heldWaiting = true))
        assertFalse(PlaylistReplay.dropsHeld(resend = false, retained = true, heldWaiting = true))
        assertFalse(PlaylistReplay.dropsHeld(resend = false, retained = false, heldWaiting = false))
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
