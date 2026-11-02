package com.signagex.ai.data.pop

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.signagex.ai.data.repository.Repository
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The screen's proof-of-play signing key (docs/PLAYER_PROOF_OF_PLAY_V2.md §3).
 *
 * Trust on first use: `POST /player/pop-key` hands the key out exactly once (201); afterwards it
 * answers 409 `key_exists` and the stored key is used. A 401 on a signed message asks for a
 * re-check, which picks up a key an admin reset in the CMS.
 *
 * Blocking network calls: call from a background thread only.
 */
@Singleton
class PopKeyStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    // TODO(security): move to EncryptedSharedPreferences once androidx.security:security-crypto
    //  is a dependency (1.1.0-alpha06+ for minSdk 21). Until then the key sits in app-private
    //  prefs, readable only by this app's uid (or root).
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var nextRequestAtMs = 0L
    private var recheckRequested = false

    /** The stored key for [playerCode], or null. Never touches the network. */
    @Synchronized
    fun storedKey(playerCode: String): String? {
        val key = prefs.getString(KEY_VALUE, null)
        val owner = prefs.getString(KEY_PLAYER_CODE, null)
        // A key belongs to one pairing; a re-paired screen (new code) must ask again.
        return key?.takeIf { owner == playerCode && PopSigning.isValidKey(it) }
    }

    /**
     * The key to sign with, asking the CMS for one when none is stored (rate limited). Null
     * means "send unsigned v1", which the CMS accepts from screens without a key.
     */
    @Synchronized
    fun ensureKey(playerCode: String): String? {
        val stored = storedKey(playerCode)
        if (stored != null && !recheckRequested) return stored
        val now = System.currentTimeMillis()
        if (now < nextRequestAtMs) return stored
        requestKey(playerCode, now)
        return storedKey(playerCode)
    }

    /** A signed message got 401: on the next [ensureKey], ask the CMS again. */
    @Synchronized
    fun onUnauthorized() {
        recheckRequested = true
    }

    private fun requestKey(playerCode: String, now: Long) {
        try {
            val payload = JsonObject().apply { addProperty("player_code", playerCode) }.toString()
            val response = Repository.apiService
                .requestPopKey(payload.toRequestBody(JSON))
                .execute()
            val code = response.code()
            when {
                code == 201 || code == 200 -> {
                    val body = response.body()?.string()
                    val key = try {
                        Gson().fromJson(body, JsonObject::class.java)?.get("key")?.asString
                    } catch (_: Exception) {
                        null
                    }
                    if (PopSigning.isValidKey(key)) {
                        prefs.edit()
                            .putString(KEY_VALUE, key!!.lowercase())
                            .putString(KEY_PLAYER_CODE, playerCode)
                            .apply()
                        recheckRequested = false
                        Log.i(TAG, "Proof-of-play signing key obtained")
                    } else {
                        Log.e(TAG, "pop-key answered $code without a valid key")
                        nextRequestAtMs = now + RETRY_FAILED_MS
                    }
                }

                code == 409 -> {
                    recheckRequested = false
                    if (storedKey(playerCode) == null) {
                        // The CMS has a key for this screen that we no longer hold (factory
                        // reset, cleared data). Signed or unsigned, the CMS will answer 401
                        // until an admin uses "Reset reporting key" in the CMS.
                        Log.e(TAG, "pop-key 409 key_exists but no key stored — needs a reset in the CMS")
                        nextRequestAtMs = now + RETRY_NO_KEY_MS
                    } else {
                        nextRequestAtMs = now + RETRY_FAILED_MS
                    }
                }

                else -> {
                    Log.w(TAG, "pop-key failed: HTTP $code")
                    nextRequestAtMs = now + RETRY_FAILED_MS
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pop-key request error: ${e.message}")
            nextRequestAtMs = now + RETRY_FAILED_MS
        }
    }

    companion object {
        private const val TAG = "ContentPoP"
        private const val PREFS_NAME = "signagex.pop.signing"
        private const val KEY_VALUE = "pop.key"
        private const val KEY_PLAYER_CODE = "pop.key.player_code"
        private const val RETRY_FAILED_MS = 15 * 60_000L
        private const val RETRY_NO_KEY_MS = 60 * 60_000L
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
