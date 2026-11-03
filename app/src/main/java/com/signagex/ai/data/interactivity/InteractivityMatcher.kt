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
            // A paused trigger stays configured in the CMS but must not react to anything.
            .filter { it.id.isNotEmpty() && !it.pause }
    } catch (e: Exception) {
        Log.e(TAG, "failed to parse interactivity payload (${json.length} chars)", e)
        emptyList()
    }

    /** The first action. Its type (play / enqueue / stop) decides how the item takes the screen. */
    fun primaryTrigger(interactivity: Interactivity): com.signagex.ai.domain.model.interactivity.Trigger? =
        interactivity.triggers.orEmpty().firstOrNull()

    /**
     * Which of [matches] an input event activates, in order: the first, then each following one
     * for as long as the previous allows the event to carry on (`propagate`). OnSign's rule, so
     * overlapping touch areas or shared keys do not all fire at once unless asked to.
     */
    fun propagated(matches: List<Interactivity>): List<Interactivity> {
        val out = mutableListOf<Interactivity>()
        for (item in matches) {
            out += item
            if (!item.propagate) break
        }
        return out
    }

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
    ): List<Interactivity> {
        val wanted = key.trim().lowercase()
        if (wanted.isEmpty()) return emptyList()

        return propagated(items.filter { item ->
            item.keyPress.orEmpty().any { it.trim().lowercase() == wanted } &&
                isAllowedNow(engine, item, playerTags)
        })
    }

    /**
     * Items a Local API call activates (`POST /trigger/{value}` on the player). OnSign matches
     * "contains": a configured `brazil-goal` fires for `brazil-goal-2`. A configured value that
     * is a valid regular expression is also tried as one.
     */
    fun matchLocalApi(
        engine: RestrictionEngine,
        items: List<Interactivity>,
        value: String,
        playerTags: List<String>? = null,
    ): List<Interactivity> {
        val received = value.trim()
        if (received.isEmpty()) return emptyList()
        return propagated(items.filter { item ->
            item.localApi.orEmpty().any { pattern -> localApiMatches(pattern, received) } &&
                isAllowedNow(engine, item, playerTags)
        })
    }

    internal fun localApiMatches(pattern: String, received: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return false
        if (received.contains(p, ignoreCase = true)) return true
        return try {
            Regex(p, RegexOption.IGNORE_CASE).containsMatchIn(received)
        } catch (_: Exception) {
            false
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
    ): List<Interactivity> {
        if (screenWidth <= 0 || screenHeight <= 0) {
            Log.w(TAG, "touch ignored: screen reported as ${screenWidth}x$screenHeight")
            return emptyList()
        }

        val candidates = items.filter { it.touchRegion && !it.control.isNullOrEmpty() }
        if (candidates.isEmpty()) {
            Log.d(TAG, "touch at ($touchX,$touchY): no item declares a touch region")
            return emptyList()
        }

        val hits = candidates.filter { item ->
            item.control.orEmpty().any { control ->
                control.contains(item, touchX, touchY, screenWidth, screenHeight)
            } && isAllowedNow(engine, item, playerTags)
        }
        if (hits.isEmpty()) {
            Log.i(
                TAG,
                "touch at ($touchX,$touchY) on ${screenWidth}x$screenHeight matched none of " +
                    "${candidates.size} touch-region item(s)"
            )
        }
        return propagated(hits)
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
