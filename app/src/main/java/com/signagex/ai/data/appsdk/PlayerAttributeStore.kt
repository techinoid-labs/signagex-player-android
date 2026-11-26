package com.signagex.ai.data.appsdk

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Player attributes: named values per screen (`stop_id = "4521"`, `promo_mode = true`) that
 * web apps read and some apps or plugins write. Guide §9.
 *
 * Persisted as `{ key: { value, updated_at, source } }` in its own SharedPreferences file so it
 * survives a reboot and is never wiped along with the playlist cache. Values held in memory are
 * already normalised by [AppSdkRules], so readers never see a value that breaks the rules.
 */
@Singleton
class PlayerAttributeStore @Inject constructor(context: Context) {

    private data class Entry(val value: Any, val updatedAt: Long, val source: String)

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    init {
        load()
    }

    /** When [key] was last written here (epoch ms), or null if it is not stored. */
    fun updatedAt(key: String): Long? = synchronized(lock) { entries[key]?.updatedAt }

    /** Plain values for every stored attribute, for the welcome `state.attrs`. */
    fun values(): Map<String, Any> = synchronized(lock) { entries.mapValues { it.value.value } }

    /**
     * Stores every valid pair from [changes] and returns what actually changed. A null value
     * removes the key, from any source: the SDK sends one for `setPlayerAttribute(key, null)`.
     *
     * New keys past [AppSdkRules.MAX_ATTRIBUTES] are dropped; updates to existing keys are not.
     */
    fun put(changes: Map<String, Any?>, source: String): Map<String, Any?> {
        val changed = LinkedHashMap<String, Any?>()
        val now = System.currentTimeMillis()
        synchronized(lock) {
            for ((key, raw) in changes) {
                if (!AppSdkRules.isValidAttributeKey(key)) {
                    Log.w(TAG, "dropping attribute with invalid key '$key' from $source")
                    continue
                }
                if (raw == null) {
                    if (entries.remove(key) != null) changed[key] = null
                    continue
                }
                val value = AppSdkRules.normalizeAttributeValue(raw)
                if (value == null) {
                    Log.w(TAG, "dropping attribute '$key' from $source: value breaks the rules")
                    continue
                }
                if (key !in entries && entries.size >= AppSdkRules.MAX_ATTRIBUTES) {
                    Log.w(TAG, "dropping new attribute '$key' from $source: store is full")
                    continue
                }
                if (entries[key]?.value == value) continue
                entries[key] = Entry(value, now, source)
                changed[key] = value
            }
            if (changed.isNotEmpty()) save()
        }
        return changed
    }

    /**
     * Forgets every attribute. Used when the screen is unpaired or transferred: what the old
     * organisation's plugins and CMS wrote must not answer the new owner's restrictions.
     */
    fun clear() {
        synchronized(lock) {
            entries.clear()
            prefs.edit().remove(KEY_ENTRIES).apply()
        }
    }

    private fun load() {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return
        try {
            val json = JSONObject(raw)
            for (key in json.keys()) {
                val entry = json.optJSONObject(key) ?: continue
                val value = AppSdkRules.normalizeAttributeValue(fromJson(entry.opt("value")))
                if (!AppSdkRules.isValidAttributeKey(key) || value == null) continue
                entries[key] = Entry(
                    value = value,
                    updatedAt = entry.optLong("updated_at"),
                    source = entry.optString("source"),
                )
            }
        } catch (e: Exception) {
            // A corrupt store must not take web apps down with it; start empty instead.
            Log.e(TAG, "stored player attributes are unreadable — starting empty", e)
        }
    }

    private fun save() {
        val json = JSONObject()
        for ((key, entry) in entries) {
            json.put(
                key,
                JSONObject()
                    .put("value", toJson(entry.value))
                    .put("updated_at", entry.updatedAt)
                    .put("source", entry.source),
            )
        }
        prefs.edit().putString(KEY_ENTRIES, json.toString()).apply()
    }

    companion object {
        private const val TAG = "PlayerAttributeStore"
        private const val PREFS_NAME = "signagex.player.attributes"
        private const val KEY_ENTRIES = "entries"

        /** org.json value → plain Kotlin (List for arrays, null for JSONObject.NULL). */
        fun fromJson(value: Any?): Any? = when (value) {
            null, JSONObject.NULL -> null
            is JSONArray -> (0 until value.length()).map { fromJson(value.opt(it)) }
            else -> value
        }

        /** Plain Kotlin value → something JSONObject.put accepts. */
        fun toJson(value: Any?): Any = when (value) {
            null -> JSONObject.NULL
            is List<*> -> JSONArray().apply { value.forEach { put(toJson(it)) } }
            else -> value
        }
    }
}
