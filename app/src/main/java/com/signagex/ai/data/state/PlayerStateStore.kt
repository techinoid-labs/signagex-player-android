package com.signagex.ai.data.state

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.utils.TimeFormats
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * SGX-050: Persistent store for the player state the CMS renders as
 * "Content change at" / "Content sync at".
 *
 * Persistence matters as much as the publish itself: `player_details` is sent once per
 * MQTT subscribe, so without an on-disk copy every reboot (and every backend restart that
 * drops the retained message) would put the CMS columns back to "—". Values are written
 * here first, then published from the stored copy.
 *
 * Writes fire [ACTION_PLAYER_STATE_CHANGED] so MqttClientService — the one component that
 * owns both a connected MqttClientHelper and the player topic — does the publishing. That
 * keeps the download UI and the MQTT message parser free of any transport concern.
 */
class PlayerStateStore(private val context: Context) {

    companion object {
        private const val TAG = "PlayerStateStore"
        private const val PREF_NAME = "signagex.player.state"

        private const val KEY_CONTENT_CHANGE_AT = "content_change_at"
        private const val KEY_CONTENT_HASH = "content_hash"
        private const val KEY_CONTENT_SYNCED_AT = "content_synced_at"
        private const val KEY_CONTENT_SYNC_STATUS = "content_sync_status"
        private const val KEY_CONTENT_SYNCED_FILES = "content_synced_files"
        private const val KEY_CONTENT_TOTAL_FILES = "content_total_files"

        /** LocalBroadcast: a tracked state field changed and is worth publishing now. */
        const val ACTION_PLAYER_STATE_CHANGED = "com.signagex.ai.action.PLAYER_STATE_CHANGED"

        /**
         * Asks MqttClientService to publish the current state without changing it.
         *
         * For events that make an existing field newly *resolvable* rather than different —
         * the location permission being granted, for instance. The CMS would otherwise wait
         * until the next reconnect to learn where the player is.
         */
        fun requestPublish(context: Context) {
            LocalBroadcastManager.getInstance(context)
                .sendBroadcast(Intent(ACTION_PLAYER_STATE_CHANGED))
        }

        /**
         * Keys stripped before hashing a playlist payload.
         *
         * The CMS re-pushes the same playlist on a number of unrelated events. Hashing the
         * raw payload would make every one of those look like a content change, turning
         * "Content change at" into a meaningless "last push received at". Any per-push
         * server timestamp must therefore be excluded from the hash — extend this list if
         * the backend starts stamping payloads with a new volatile field.
         */
        private val VOLATILE_KEYS = setOf(
            "timestamp", "sent_at", "server_time", "published_at", "request_id", "message_id",
            // A fresh id on every push once the backend enables MQTT_SYNC_ID_ENABLED.
            "sync_id",
        )
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // ── Content change ───────────────────────────────────────────────────────────────

    /**
     * Records an incoming playlist payload and reports whether the content actually changed.
     *
     * @return true when the payload differs from the last one seen (so the caller knows a
     *         re-sync is warranted), false when the CMS merely re-sent the same playlist.
     */
    fun onPlaylistReceived(payload: String): Boolean {
        val hash = try {
            hashPlaylist(payload)
        } catch (e: Exception) {
            // A payload we cannot canonicalize must not be treated as "unchanged" — that
            // would silently freeze the timestamp. Fall back to hashing the raw string.
            Log.w(TAG, "Falling back to raw payload hash: ${e.message}")
            sha256(payload)
        }

        val previous = prefs.getString(KEY_CONTENT_HASH, null)
        if (previous == hash) {
            Log.i(TAG, "Playlist re-sent with identical content — content_change_at unchanged")
            return false
        }

        val now = System.currentTimeMillis()
        prefs.edit()
            .putString(KEY_CONTENT_HASH, hash)
            .putLong(KEY_CONTENT_CHANGE_AT, now)
            .apply()

        Log.i(TAG, "Content changed at ${TimeFormats.iso(now)} (hash $hash)")
        notifyChanged()
        return true
    }

    // ── Content sync ─────────────────────────────────────────────────────────────────

    /**
     * Records the end of a media download pass.
     *
     * Partial syncs are recorded too — a player showing 8 of 10 files is genuinely more
     * up to date than one that never synced — but the counts and status travel with the
     * timestamp so the CMS can tell the two apart instead of showing a reassuring date.
     */
    fun onContentSynced(syncedFiles: Int, totalFiles: Int) {
        val now = System.currentTimeMillis()
        // A playlist with no downloadable media (0/0) counts as complete — there was
        // nothing to fetch, and reporting "partial" there would be misleading.
        val status = if (syncedFiles >= totalFiles) {
            PlayerStateKeys.SYNC_STATUS_COMPLETE
        } else {
            PlayerStateKeys.SYNC_STATUS_PARTIAL
        }

        prefs.edit()
            .putLong(KEY_CONTENT_SYNCED_AT, now)
            .putString(KEY_CONTENT_SYNC_STATUS, status)
            .putInt(KEY_CONTENT_SYNCED_FILES, syncedFiles)
            .putInt(KEY_CONTENT_TOTAL_FILES, totalFiles)
            .apply()

        Log.i(TAG, "Content synced at ${TimeFormats.iso(now)} ($syncedFiles/$totalFiles, $status)")
        notifyChanged()
    }

    // ── Reads ────────────────────────────────────────────────────────────────────────

    fun contentChangeAt(): Long = prefs.getLong(KEY_CONTENT_CHANGE_AT, 0L)

    fun contentSyncedAt(): Long = prefs.getLong(KEY_CONTENT_SYNCED_AT, 0L)

    /**
     * The state fields as published. Unset timestamps are emitted as JSON null rather than
     * omitted, so the CMS can distinguish "player reported nothing yet" from "field missing
     * because the player build is too old".
     */
    fun toJson(): JSONObject = JSONObject().apply {
        put(
            PlayerStateKeys.CONTENT_CHANGE_AT,
            TimeFormats.isoOrNull(contentChangeAt()) ?: JSONObject.NULL,
        )
        put(
            PlayerStateKeys.CONTENT_SYNCED_AT,
            TimeFormats.isoOrNull(contentSyncedAt()) ?: JSONObject.NULL,
        )
        put(
            PlayerStateKeys.CONTENT_SYNC_STATUS,
            prefs.getString(KEY_CONTENT_SYNC_STATUS, null) ?: JSONObject.NULL,
        )
        put(PlayerStateKeys.CONTENT_SYNCED_FILES, prefs.getInt(KEY_CONTENT_SYNCED_FILES, 0))
        put(PlayerStateKeys.CONTENT_TOTAL_FILES, prefs.getInt(KEY_CONTENT_TOTAL_FILES, 0))
    }

    /** Cleared alongside the playlist when the player is unpaired/deleted. */
    fun clear() {
        prefs.edit().clear().apply()
        Log.i(TAG, "Player state cleared")
    }

    private fun notifyChanged() = requestPublish(context)

    // ── Hashing ──────────────────────────────────────────────────────────────────────

    /**
     * Hashes the content-bearing part of the payload only.
     *
     * Keys are sorted recursively so a backend that serializes its JSON in a different
     * order between pushes does not register as a content change.
     */
    private fun hashPlaylist(payload: String): String {
        val root = JSONObject(payload)
        val content = root.optJSONObject("data") ?: root
        return sha256(canonicalize(content))
    }

    private fun canonicalize(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys()
            .asSequence()
            .filter { it.lowercase() !in VOLATILE_KEYS }
            .sorted()
            .joinToString(",", "{", "}") { key -> "\"$key\":${canonicalize(value.get(key))}" }

        is JSONArray -> (0 until value.length())
            .joinToString(",", "[", "]") { index -> canonicalize(value.get(index)) }

        else -> "\"$value\""
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
