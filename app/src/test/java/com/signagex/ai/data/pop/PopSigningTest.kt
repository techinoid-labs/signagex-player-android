package com.signagex.ai.data.pop

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Known vectors computed with Node's crypto, i.e. the CMS's own `signPop`
 * (`createHmac('sha256', Buffer.from(key, 'hex')).update(`${ts}.${code}.${payload}`)`):
 *
 * ```
 * key  = Buffer.from([0..31]).toString('hex')
 * hmac('1793577600.ABC123.[{"content_id":"c1","play_count":3}]')
 *      = 05b84333b72b65111ffd0007de3ba02439b8c576cc0afeac9af194c79f9ac59f
 * sha256(ff d8 ff e0 'proof') = 3e7c51ac87a4eaf6530850d24bc0db8f47a402681173a4fda07c1737c5a8bad6
 * hmac('1793577600.ABC123.' + that) = 07dfe5d3911711e30d6174106897a273fd92ad54cc7d0c1ed8d4c1adc037408b
 * ```
 */
class PopSigningTest {
    private val key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"

    @Test
    fun signsContentsJsonLikeTheCms() {
        assertEquals(
            "05b84333b72b65111ffd0007de3ba02439b8c576cc0afeac9af194c79f9ac59f",
            PopSigning.sign(key, 1793577600L, "ABC123", """[{"content_id":"c1","play_count":3}]"""),
        )
    }

    @Test
    fun signsScreenshotHashLikeTheCms() {
        val image = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()) +
            "proof".toByteArray()
        val sha = PopSigning.sha256Hex(image)
        assertEquals("3e7c51ac87a4eaf6530850d24bc0db8f47a402681173a4fda07c1737c5a8bad6", sha)
        assertEquals(
            "07dfe5d3911711e30d6174106897a273fd92ad54cc7d0c1ed8d4c1adc037408b",
            PopSigning.sign(key, 1793577600L, "ABC123", sha),
        )
    }

    @Test
    fun validatesKeys() {
        assertTrue(PopSigning.isValidKey(key))
        assertTrue(PopSigning.isValidKey(key.uppercase()))
        assertFalse(PopSigning.isValidKey(key.dropLast(1)))
        assertFalse(PopSigning.isValidKey("z" + key.drop(1)))
        assertFalse(PopSigning.isValidKey(null))
    }

    private val entries = listOf(
        ContentPlayReport(
            contentId = "c1", playCount = 3, playedAt = "2026-11-02T10:00:00.000Z",
            playbackTime = 30, status = "completed", playbackReason = "interactivity",
            clientEventId = "e1", userTouched = true, zoneId = 2,
        )
    )

    @Test
    fun signedRestBodyCarriesTheExactSignedString() {
        val body = Gson().fromJson(PopEnvelope.restBody("ABC123", entries, key, 1793577600L), JsonObject::class.java)
        val contentsJson = body["contents_json"].asString
        assertEquals("ABC123", body["player_code"].asString)
        assertEquals("android", body["sender"].asString)
        assertEquals(1793577600L, body["ts"].asLong)
        assertEquals(PopSigning.sign(key, 1793577600L, "ABC123", contentsJson), body["signature"].asString)
        assertFalse(body.has("contents"))
        assertTrue(contentsJson.contains("\"user_touched\":true"))
        assertFalse("null fields are left out", contentsJson.contains("campaign_id"))
    }

    @Test
    fun unsignedRestBodyIsPlainV1() {
        val body = Gson().fromJson(PopEnvelope.restBody("ABC123", entries, null, 1L), JsonObject::class.java)
        // Contract v3 §2: `sender` on every REST body, signed or not.
        assertEquals(setOf("player_code", "sender", "contents"), body.keySet())
        assertEquals("android", body["sender"].asString)
        assertEquals("c1", body.getAsJsonArray("contents")[0].asJsonObject["content_id"].asString)
    }

    @Test
    fun mqttMessagesCarryTheAction() {
        val signed = Gson().fromJson(PopEnvelope.mqttMessage("ABC123", entries, key, 5L), JsonObject::class.java)
        assertEquals("content_proof_of_play", signed["action"].asString)
        assertNull(signed["contents"])
        val unsigned = Gson().fromJson(PopEnvelope.mqttMessage("ABC123", entries, null, 5L), JsonObject::class.java)
        assertEquals("content_proof_of_play", unsigned["action"].asString)
        assertEquals(1, unsigned.getAsJsonArray("contents").size())
    }
}
