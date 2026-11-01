package com.signagex.ai.data.interactivity

import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.domain.model.interactivity.ControlRegion
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.InteractivityData
import com.signagex.ai.domain.model.interactivity.RestrictionGroup

/**
 * The pure half of interactivity: parsing a payload, deciding whether an item may run, and
 * answering which item a key press or a touch activates.
 *
 * Kept free of Android state so it can be exercised directly — the signage boxes this player ships
 * on have no touch digitizer, so touch-region geometry can only be verified off-device.
 * [InteractivityStore] adds the caching and the SharedPreferences read on top.
 */
object InteractivityMatcher {

    private const val TAG = "InteractivityMatcher"
    private const val MAX_GROUP_DEPTH = 10

    private val gson = Gson()

    /**
     * Returns empty — never throws — on a malformed payload: a bad push must not take the player
     * off air.
     */
    fun parse(json: String): List<Interactivity> = try {
        gson.fromJson(json, InteractivityData::class.java)?.interactivity.orEmpty()
            .filter { it.id.isNotEmpty() }
    } catch (e: Exception) {
        Log.e(TAG, "failed to parse interactivity payload (${json.length} chars)", e)
        emptyList()
    }

    /** The trigger that drives playback. The CMS authors one; later entries are ignored. */
    fun primaryTrigger(interactivity: Interactivity): com.signagex.ai.domain.model.interactivity.Trigger? =
        interactivity.triggers.orEmpty().firstOrNull()

    // ---------------------------------------------------------------- gating

    /**
     * Whether [interactivity] may run right now. `always_play` short-circuits; otherwise every
     * top-level restriction group must be satisfied.
     *
     * This is the ONLY gate — the synthetic campaign built by [InteractivityCampaignMapper] is
     * marked `always_play` so it is not re-evaluated (and re-denied) by the campaign scheduler
     * against a flattened shape that cannot express OR.
     */
    fun isAllowedNow(
        engine: RestrictionEngine,
        interactivity: Interactivity,
        playerTags: List<String>? = null,
    ): Boolean {
        if (interactivity.schedule?.alwaysPlay == true) return true

        val groups = interactivity.restrictionGroups.orEmpty()
        if (groups.isEmpty()) {
            // No gate was configured and always_play is false. A campaign would deny here, but a
            // campaign plays unattended — an interactivity item only runs because somebody touched
            // the screen or pressed a key, and refusing that input is never what the operator
            // meant.
            Log.d(TAG, "'${interactivity.name}' has no restriction groups — allowing")
            return true
        }

        return groups.all { isGroupSatisfied(engine, it, playerTags, depth = 0) }.also {
            Log.i(TAG, "gate for '${interactivity.name}' (${interactivity.id}) = $it")
        }
    }

    private fun isGroupSatisfied(
        engine: RestrictionEngine,
        group: RestrictionGroup,
        playerTags: List<String>?,
        depth: Int,
    ): Boolean {
        if (depth > MAX_GROUP_DEPTH) {
            Log.e(TAG, "restriction group nested deeper than $MAX_GROUP_DEPTH — treating as satisfied")
            return true
        }

        val terms: List<() -> Boolean> =
            group.restrictions.orEmpty().map { restriction ->
                { engine.evaluateRestriction(restriction, playerTags) }
            } + group.groups.orEmpty().map { nested ->
                { isGroupSatisfied(engine, nested, playerTags, depth + 1) }
            }

        // An empty group constrains nothing, so it passes. Reading it as "deny" would make an item
        // the operator never put a condition on unreachable.
        if (terms.isEmpty()) return true

        return if (group.operator?.trim().equals("OR", ignoreCase = true)) {
            terms.any { it() }
        } else {
            terms.all { it() }
        }
    }

    // -------------------------------------------------------------- matchers

    /**
     * The item bound to [key], or null. [key] is the lowercase character form produced by
     * [android.view.KeyEvent.keyCodeToString] minus its `KEYCODE_` prefix.
     *
     * Two items in a payload may legitimately claim the same key; the first one whose gate passes
     * wins, so a tag- or time-restricted binding can shadow a general one without the CMS having
     * to deduplicate.
     */
    fun matchKeyPress(
        engine: RestrictionEngine,
        items: List<Interactivity>,
        key: String,
        playerTags: List<String>? = null,
    ): Interactivity? {
        val wanted = key.trim().lowercase()
        if (wanted.isEmpty()) return null

        return items.firstOrNull { item ->
            item.keyPress.orEmpty().any { it.trim().lowercase() == wanted } &&
                isAllowedNow(engine, item, playerTags)
        }
    }

    /**
     * The item whose touch region contains ([touchX], [touchY]) in screen pixels, or null.
     *
     * Regions are matched against `relative` when the CMS sent it, because that is resolution
     * independent — the absolute rectangle is authored against the item's own
     * `resolution_width`/`resolution_height`, which is not necessarily this panel's size. The old
     * code hard-coded a 1920x1080 reference, so every region on a non-FHD screen was misplaced.
     */
    fun matchTouch(
        engine: RestrictionEngine,
        items: List<Interactivity>,
        touchX: Float,
        touchY: Float,
        screenWidth: Int,
        screenHeight: Int,
        playerTags: List<String>? = null,
    ): Interactivity? {
        if (screenWidth <= 0 || screenHeight <= 0) {
            Log.w(TAG, "touch ignored: screen reported as ${screenWidth}x$screenHeight")
            return null
        }

        val candidates = items.filter { it.touchRegion && !it.control.isNullOrEmpty() }
        if (candidates.isEmpty()) {
            Log.d(TAG, "touch at ($touchX,$touchY): no item declares a touch region")
            return null
        }

        return candidates.firstOrNull { item ->
            item.control.orEmpty().any { control ->
                control.contains(item, touchX, touchY, screenWidth, screenHeight)
            } && isAllowedNow(engine, item, playerTags)
        } ?: run {
            Log.i(
                TAG,
                "touch at ($touchX,$touchY) on ${screenWidth}x$screenHeight matched none of " +
                    "${candidates.size} touch-region item(s)"
            )
            null
        }
    }

    private fun ControlRegion.contains(
        item: Interactivity,
        touchX: Float,
        touchY: Float,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        if (anyRegion) return true

        val relative = relative
        val left: Float
        val top: Float
        val right: Float
        val bottom: Float

        if (relative != null) {
            left = relative.x.toFloat() * screenWidth
            top = relative.y.toFloat() * screenHeight
            right = (relative.x + relative.width).toFloat() * screenWidth
            bottom = (relative.y + relative.height).toFloat() * screenHeight
        } else {
            val refWidth = item.resolutionWidth.takeIf { it > 0 } ?: screenWidth
            val refHeight = item.resolutionHeight.takeIf { it > 0 } ?: screenHeight
            val scaleX = screenWidth.toFloat() / refWidth
            val scaleY = screenHeight.toFloat() / refHeight
            left = x * scaleX
            top = y * scaleY
            right = (x + width) * scaleX
            bottom = (y + height) * scaleY
        }

        return touchX in left..right && touchY in top..bottom
    }

    // ------------------------------------------------------- scheduled sources

    /** Items the CMS marked on-demand, i.e. triggered remotely rather than by local input. */
    fun onDemand(items: List<Interactivity>): List<Interactivity> = items.filter { it.onDemand }

    /** Items carrying a `specific_time` activation, paired with each local-time instant. */
    fun specificTimes(items: List<Interactivity>): List<Pair<Interactivity, String>> =
        items.flatMap { item -> item.specificTime.orEmpty().map { item to it } }

    /**
     * Items whose gate is a time recurrence (`every-hour`), paired with the recurrence operator.
     * These fire on a repeating timer rather than on input.
     */
    fun recurring(items: List<Interactivity>): List<Pair<Interactivity, String>> =
        items.mapNotNull { item ->
            item.restrictionGroups.orEmpty()
                .flatMap { it.restrictions.orEmpty() }
                .firstOrNull { restriction ->
                    restriction.type.equals("time", ignoreCase = true) &&
                        restriction.operator.normalizeOperator() in
                        RestrictionEngine.RECURRENCE_OPERATORS
                }
                ?.let { item to it.operator.normalizeOperator() }
        }

    /**
     * The shortest configured `interactivity_timeout`, in seconds, or null when none is set. This
     * is the idle window after a trigger before the player returns to normal playback.
     */
    fun idleTimeoutSeconds(items: List<Interactivity>): Int? =
        items.mapNotNull { it.interactivityTimeout }.filter { it > 0 }.minOrNull()

    /** The item carrying the idle timeout, so its own trigger can be run when the timer expires. */
    fun idleTimeoutItem(items: List<Interactivity>): Interactivity? =
        items.filter { (it.interactivityTimeout ?: 0) > 0 }.minByOrNull { it.interactivityTimeout!! }

    private fun String.normalizeOperator(): String = trim().lowercase().replace('_', '-')
}
