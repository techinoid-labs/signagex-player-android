package com.signagex.ai.data.pop

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Proof-of-play signing (docs/PLAYER_PROOF_OF_PLAY_V2.md §3).
 *
 * `signature = hex(HMAC_SHA256(key, ts + "." + player_code + "." + payload))`, where the key is
 * the 64-hex-char string from `POST /player/pop-key` **decoded to its 32 bytes** (the CMS does
 * `createHmac('sha256', Buffer.from(key, 'hex'))`), and payload is `contents_json` for plays or
 * `sha256_hex(image bytes)` for screenshots.
 */
object PopSigning {
    private val HEX_KEY = Regex("^[0-9a-fA-F]{64}$")

    fun isValidKey(key: String?): Boolean = key != null && HEX_KEY.matches(key)

    fun sign(keyHex: String, ts: Long, playerCode: String, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hexToBytes(keyHex), "HmacSHA256"))
        return toHex(mac.doFinal("$ts.$playerCode.$payload".toByteArray(Charsets.UTF_8)))
    }

    fun sha256Hex(bytes: ByteArray): String =
        toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return out.toString()
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd hex length" }
        return ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()
}

/**
 * Builds the REST body and the MQTT message for a batch. Signed (v2) when a key is known,
 * otherwise the unsigned v1 body the CMS still takes from keyless screens.
 */
object PopEnvelope {
    const val ACTION = "content_proof_of_play"
    const val SENDER = "android"

    /** No HTML escaping, so `contents_json` stays the plain bytes that were signed. */
    val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun contentsJson(entries: List<ContentPlayReport>): String = gson.toJson(entries)

    fun restBody(playerCode: String, entries: List<ContentPlayReport>, keyHex: String?, tsSec: Long): String {
        val body = JsonObject()
        body.addProperty("player_code", playerCode)
        if (keyHex != null) {
            signInto(body, playerCode, contentsJson(entries), keyHex, tsSec)
        } else {
            // v1 body. `sender` is accepted on REST since Reports phase 7 (contract v3 §2);
            // production has it, and this build already sends other v3 fields.
            body.addProperty("sender", SENDER)
            body.add("contents", gson.toJsonTree(entries))
        }
        return gson.toJson(body)
    }

    fun mqttMessage(playerCode: String, entries: List<ContentPlayReport>, keyHex: String?, tsSec: Long): String {
        val body = JsonObject()
        body.addProperty("action", ACTION)
        if (keyHex != null) {
            signInto(body, playerCode, contentsJson(entries), keyHex, tsSec)
        } else {
            body.addProperty("sender", SENDER)
            body.add("contents", gson.toJsonTree(entries))
        }
        return gson.toJson(body)
    }

    private fun signInto(body: JsonObject, playerCode: String, contentsJson: String, keyHex: String, tsSec: Long) {
        body.addProperty("sender", SENDER)
        body.addProperty("ts", tsSec)
        body.addProperty("contents_json", contentsJson)
        body.addProperty("signature", PopSigning.sign(keyHex, tsSec, playerCode, contentsJson))
    }
}
