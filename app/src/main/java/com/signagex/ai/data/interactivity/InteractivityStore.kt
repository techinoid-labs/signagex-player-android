package com.signagex.ai.data.interactivity

import android.util.Log
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_INTERACTIVITY
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.Trigger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cached `create_interactivity` payload, and the player-facing entry points onto
 * [InteractivityMatcher].
 *
 * Parsing is cached because the matchers run on the input path — the previous implementation
 * re-read SharedPreferences and re-parsed the whole payload per touch event. [invalidate] is
 * called when MQTT delivers a new payload.
 */
@Singleton
class InteractivityStore @Inject constructor(
    private val prefs: SharedPrefsHelper,
    private val restrictionEngine: RestrictionEngine,
) {
    @Volatile private var cachedJson: String? = null
    @Volatile private var cached: List<Interactivity> = emptyList()

    /** Drop the parsed copy so the next read picks up a freshly pushed payload. */
    fun invalidate() {
        cachedJson = null
        cached = emptyList()
    }

    /** Every configured item, parsed. */
    fun all(): List<Interactivity> {
        val json = prefs.getString(PREF_DEVICE_INTERACTIVITY)
        if (json.isNullOrEmpty()) return emptyList()
        if (json == cachedJson) return cached

        val parsed = InteractivityMatcher.parse(json)
        cachedJson = json
        cached = parsed
        Log.i(TAG, "parsed ${parsed.size} interactivity item(s)")
        return parsed
    }

    fun byId(id: String?): Interactivity? =
        id?.takeIf { it.isNotEmpty() }?.let { wanted -> all().firstOrNull { it.id == wanted } }

    fun primaryTrigger(interactivity: Interactivity): Trigger? =
        InteractivityMatcher.primaryTrigger(interactivity)

    fun isAllowedNow(interactivity: Interactivity, playerTags: List<String>? = null): Boolean =
        InteractivityMatcher.isAllowedNow(restrictionEngine, interactivity, playerTags)

    fun matchKeyPress(key: String, playerTags: List<String>? = null): List<Interactivity> =
        InteractivityMatcher.matchKeyPress(restrictionEngine, all(), key, playerTags)

    fun matchLocalApi(value: String, playerTags: List<String>? = null): List<Interactivity> =
        InteractivityMatcher.matchLocalApi(restrictionEngine, all(), value, playerTags)

    /** Whether any configured item listens to the Local API, so the server is worth running. */
    fun usesLocalApi(): Boolean = all().any { !it.localApi.isNullOrEmpty() }

    fun matchTouch(
        touchX: Float,
        touchY: Float,
        screenWidth: Int,
        screenHeight: Int,
        playerTags: List<String>? = null,
    ): List<Interactivity> = InteractivityMatcher.matchTouch(
        restrictionEngine, all(), touchX, touchY, screenWidth, screenHeight, playerTags
    )

    fun onDemand(): List<Interactivity> = InteractivityMatcher.onDemand(all())

    fun specificTimes(): List<Pair<Interactivity, String>> =
        InteractivityMatcher.specificTimes(all())

    fun recurring(): List<Pair<Interactivity, String>> = InteractivityMatcher.recurring(all())

    fun idleTimeoutSeconds(): Int? = InteractivityMatcher.idleTimeoutSeconds(all())

    fun idleTimeoutItem(): Interactivity? = InteractivityMatcher.idleTimeoutItem(all())

    companion object {
        private const val TAG = "InteractivityStore"
    }
}
