package com.signagex.ai.data.restriction

import android.util.Log
import com.signagex.ai.domain.model.campaign.CampaignSchedule
import com.signagex.ai.domain.model.campaign.Restriction
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class RestrictionEngine {
    private val TAG = "RestrictionEngine"
    /**
     * Formatters are built per use, in the zone in force NOW. Shared instances were fixed to the
     * zone at start-up (so a timezone change shifted every window until a restart), and
     * SimpleDateFormat is not thread-safe while this engine is read from the scheduler's
     * background loop and the main thread at once.
     */
    private val dateFormatter: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }

    companion object {
        /** Time operators that describe a repeat interval rather than a window. */
        val RECURRENCE_OPERATORS = setOf("every-hour", "every-minute", "every-day", "every-week")

        private val TIME_PATTERNS = listOf("HH:mm", "H:mm", "h:mm a", "h:mma", "hh:mm a", "hh:mma")

        /**
         * This screen's player attributes (written by plugins, apps and the CMS), for
         * `player_attribute` restrictions. Set once by the service; every engine reads it.
         */
        @Volatile
        var attributeSource: (() -> Map<String, Any>)? = null

        /**
         * This screen's coordinates (device fix, then the CMS's, then the IP estimate), for
         * coordinate `location` restrictions. Null when nothing is known yet.
         */
        @Volatile
        var locationSource: (() -> Pair<Double, Double>?)? = null

        /** Radius used when a coordinate location rule does not give one (as on Linux). */
        private const val DEFAULT_LOCATION_RADIUS_METRES = 500.0
    }

    /**
     * Who this screen is, for `player_tag` / `player_name` / `player_os` restrictions.
     * Written once the pairing response is parsed; read from the scheduler's background loop.
     */
    @Volatile
    private var playerContext: PlayerContext = PlayerContext.EMPTY
    
    private val timeFormatters: List<SimpleDateFormat>
        get() = TIME_PATTERNS.map { SimpleDateFormat(it, Locale.US).apply { timeZone = TimeZone.getDefault() } }

    /**
     * SGX-056: tells the engine which screen it is running on, so identity restrictions
     * (`player_tag`, `player_name`, `player_os`) can actually be answered.
     */
    fun updatePlayerContext(context: PlayerContext) {
        if (context != playerContext) {
            Log.i(TAG, "Player context updated: tags=${context.tags}, name=${context.name}, os=${context.os}")
        }
        playerContext = context
    }

    /**
     * SGX-056: merges what the latest payload actually told us about this screen, keeping
     * anything it did not mention.
     *
     * `startSignage()` re-reads the device-details blob on every MQTT message, and not every
     * message carries the full CMS record — an `action_setup_player` refresh can arrive with
     * no `data` block at all. Assigning the parsed values straight in made the player's own
     * name flip to null moments after it was resolved, so a `player_name` restriction would
     * pass and then fail for no reason the operator could see. A null or blank field means
     * "not sent", never "cleared".
     */
    fun mergePlayerIdentity(
        tags: List<String>?,
        name: String?,
        os: String?,
        locationName: String? = null,
    ) {
        val current = playerContext
        updatePlayerContext(
            current.copy(
                // The pairing record's `tags` is the screen's full tag list: a present but
                // empty list means every tag was removed in the CMS, so it clears them.
                tags = tags ?: current.tags,
                name = name?.takeIf { it.isNotBlank() } ?: current.name,
                os = os?.takeIf { it.isNotBlank() } ?: current.os,
                locationName = locationName?.takeIf { it.isNotBlank() } ?: current.locationName,
            )
        )
    }

    /**
     * Tags arrive on the campaign payload rather than the pairing response, so they are
     * filled in once the playlist is parsed — media-item restrictions have no campaign
     * object of their own to read them from.
     */
    fun updatePlayerTags(tags: List<String>) {
        updatePlayerContext(playerContext.copy(tags = tags))
    }

    fun isCampaignScheduled(schedule: CampaignSchedule?): Boolean =
        isCampaignScheduled(schedule, null)

    /**
     * @param playerTags the `player_tags` array that came down with this campaign — the CMS
     *        fills it with THIS player's tags. Null falls back to the tags in
     *        [updatePlayerContext], so callers that only hold a schedule still work.
     */
    fun isCampaignScheduled(schedule: CampaignSchedule?, playerTags: List<String>?): Boolean {
        if (schedule == null) {
            Log.w(TAG, "Campaign schedule is null, denying playback")
            return false
        }
        return isScheduled(schedule.always_play, schedule.restrictions, playerTags, "campaign")
    }

    /**
     * Evaluates ONE restriction against the current date, time and player identity.
     *
     * Interactivity gates arrive as a nested `restriction_groups` tree with explicit AND/OR
     * operators, which [isScheduled]'s flat all-must-pass walk cannot express. The tree walk
     * lives in InteractivityStore; this is the leaf it calls, so both paths share one set of
     * operator semantics instead of growing a second copy.
     */
    fun evaluateRestriction(restriction: Restriction, playerTags: List<String>?): Boolean {
        val context = playerTags?.takeIf { it.isNotEmpty() }
            ?.let { playerContext.copy(tags = it) }
            ?: playerContext
        return evaluateRestriction(restriction, getCurrentDate(), getCurrentTime(), context)
    }

    /**
     * SGX-056: the same evaluation for a single media item's schedule. Item-level schedules
     * used to be parsed into a shape with no `restrictions` field and were never read by
     * anything, so per-item scheduling silently did nothing.
     */
    fun isMediaScheduled(
        alwaysPlay: Boolean?,
        restrictions: List<Restriction>?,
        playerTags: List<String>? = null,
    ): Boolean = isScheduled(alwaysPlay, restrictions, playerTags, "media item")

    private fun isScheduled(
        alwaysPlay: Boolean?,
        restrictions: List<Restriction>?,
        playerTags: List<String>?,
        what: String,
    ): Boolean {
        return try {
            if (alwaysPlay == true) {
                Log.d(TAG, "$what has always_play=true, allowing playback")
                return true
            }

            if (restrictions.isNullOrEmpty()) {
                // Nothing restricts it, so nothing blocks it (same as the Linux player). The
                // backend drops rules saved without a value and can leave always_play false.
                Log.d(TAG, "No restrictions defined on $what and always_play=false, allowing playback")
                return true
            }

            val currentDate = getCurrentDate()
            val currentTime = getCurrentTime()
            // An empty array is "not sent", not "this screen has no tags" — fall back to the
            // identity established from the pairing response rather than clearing it.
            val context = playerTags?.takeIf { it.isNotEmpty() }
                ?.let { playerContext.copy(tags = it) }
                ?: playerContext
            Log.d(
                TAG,
                "Evaluating ${restrictions.size} restrictions on $what at " +
                    "date=${formatDate(currentDate)}, time=${formatTime(currentTime)}, " +
                    "tz=${TimeZone.getDefault().id}, tags=${context.tags}"
            )

            // AND within a group, OR between groups (logic_operator; see RestrictionLogic).
            RestrictionLogic.passes(restrictions) { restriction ->
                evaluateRestriction(restriction, currentDate, currentTime, context).also { result ->
                    if (!result) {
                        Log.d(TAG, "Restriction failed: type=${restriction.type}, operator=${restriction.operator}, values=${restriction.values}")
                    }
                }
            }.also { result ->
                if (result) Log.d(TAG, "All restrictions passed, $what is scheduled")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error evaluating $what schedule: ${e.message}", e)
            false
        }
    }

    private fun evaluateRestriction(
        restriction: Restriction,
        currentDate: Calendar,
        currentTime: Calendar,
        context: PlayerContext,
    ): Boolean {
        return try {
            val result = when (restriction.type.lowercase()) {
                "date" -> evaluateDateRestriction(restriction, currentDate)
                "time" -> evaluateTimeRestriction(restriction, currentTime)
                "player_tag" -> evaluateTextRestriction(restriction, context.tags, "player_tag")
                "player_name" -> evaluateTextRestriction(
                    restriction, listOfNotNull(context.name), "player_name"
                )
                "player_os", "player_platform" -> evaluateTextRestriction(
                    restriction, listOf(context.os), "player_os"
                )
                "player_attribute" -> evaluateAttributeRestriction(restriction)
                "location" -> evaluateLocationRestriction(restriction, context)
                else -> {
                    // SGX-056: fail OPEN, not closed. The CMS adds restriction types without a
                    // coordinated player release, and it has already decided this campaign
                    // belongs on this screen before publishing it. Denying on an unrecognised
                    // type turns every new CMS feature into a black screen on older players —
                    // which is exactly the bug this whole change exists to fix.
                    Log.e(
                        TAG,
                        "Unsupported restriction type '${restriction.type}' " +
                            "(operator=${restriction.operator}, values=${restriction.values}) — " +
                            "ignoring it instead of blocking playback"
                    )
                    true
                }
            }
            // A "don't play when" rule the backend could not turn into the opposite operator.
            if (restriction.logic_operator?.trim()?.equals("NOT", ignoreCase = true) == true) {
                Log.d(TAG, "${restriction.type} rule is negated (NOT): $result -> ${!result}")
                !result
            } else {
                result
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error evaluating restriction (type=${restriction.type}, operator=${restriction.operator}): ${e.message}", e)
            false
        }
    }

    /**
     * Shared evaluation for the identity restrictions. [actual] is what this player has —
     * a tag list, or a single-element list holding the player name / OS. Matching is
     * case-insensitive because the CMS free-texts tags and names.
     *
     * Operators mirror the CMS editor (`RestrictionDetailEditor.tsx`): `is`, `is-not`,
     * `contains`, `not-contains`, `empty`, `not-empty`.
     */
    private fun evaluateTextRestriction(
        restriction: Restriction,
        actual: List<String>,
        label: String,
    ): Boolean {
        val present = actual.map { it.trim() }.filter { it.isNotEmpty() }
        val wanted = restriction.values.map { it.trim() }.filter { it.isNotEmpty() }
        val operator = restriction.operator.trim().lowercase().replace('_', '-')

        // A rule saved without a value (older CMS playlist editors did this for Device Tag /
        // Name / OS) restricts nothing; the Linux player plays it too.
        if (wanted.isEmpty() && operator != "empty" && operator != "not-empty") {
            Log.w(TAG, "$label $operator rule has no value, ignoring it")
            return true
        }
        val result = when (operator) {
            "empty" -> present.isEmpty()
            "not-empty" -> present.isNotEmpty()
            "is", "in", "is-one-of" ->
                wanted.any { value -> present.any { it.equals(value, ignoreCase = true) } }
            "is-not", "not-in" ->
                wanted.none { value -> present.any { it.equals(value, ignoreCase = true) } }
            "contains" ->
                wanted.any { value -> present.any { it.contains(value, ignoreCase = true) } }
            "not-contains", "does-not-contain" ->
                wanted.none { value -> present.any { it.contains(value, ignoreCase = true) } }
            else -> {
                Log.e(TAG, "Unknown $label operator '${restriction.operator}' — ignoring restriction")
                true
            }
        }
        Log.d(TAG, "$label $operator check: player=$present, values=$wanted = $result")
        return result
    }

    /**
     * `player_attribute` (backend docs/PLAYER_PLUGIN_CONTRACT.md §4): `values[0]` is the
     * attribute key, the operands follow. Numbers compare numerically when both sides parse,
     * otherwise as text (case-sensitive); booleans as "true"/"false". With no value stored
     * only `empty` matches, so a "play only when" rule waits for the plugin's first value.
     */
    private fun evaluateAttributeRestriction(restriction: Restriction): Boolean {
        val key = restriction.values.firstOrNull()?.trim().orEmpty()
        if (key.isEmpty()) return true
        val operands = restriction.values.drop(1)
        val stored = attributeSource?.invoke()?.get(key)
        val value = when (stored) {
            null -> null
            is List<*> -> stored.joinToString(",")
            else -> stored.toString()
        }
        val operator = restriction.operator.trim().lowercase().replace('_', '-')
        fun num(s: String?) = s?.trim()?.toDoubleOrNull()
        fun equalsOperand(op: String): Boolean {
            val a = num(value); val b = num(op)
            return if (a != null && b != null) a == b else value == op
        }
        val result = when (operator) {
            "empty" -> value == null
            "not-empty" -> value != null
            "is" -> value != null && operands.firstOrNull()?.let { equalsOperand(it) } == true
            "is-not" -> value != null && operands.firstOrNull()?.let { !equalsOperand(it) } == true
            "contains" -> value != null && operands.firstOrNull()?.let { value.contains(it) } == true
            "not-contains" -> value != null && operands.firstOrNull()?.let { !value.contains(it) } == true
            "greater-than" -> num(value)?.let { v -> num(operands.firstOrNull())?.let { v > it } } == true
            "less-than" -> num(value)?.let { v -> num(operands.firstOrNull())?.let { v < it } } == true
            "is-between" -> num(value)?.let { v ->
                val lo = num(operands.getOrNull(0)); val hi = num(operands.getOrNull(1))
                lo != null && hi != null && v >= minOf(lo, hi) && v <= maxOf(lo, hi)
            } == true
            else -> {
                Log.e(TAG, "Unknown player_attribute operator '${restriction.operator}' — ignoring restriction")
                true
            }
        }
        Log.d(TAG, "player_attribute $key $operator $operands: value=$value = $result")
        return result
    }

    /**
     * `location`: `is-inside`, `is-not-inside`, `is-inside-any`, `is-not-inside-any`.
     * Values are either location names, matched against this screen's CMS location name, or
     * `[lat, lng, radiusMetres?]`, matched against its coordinates. Same rules as the Linux
     * player: a rule this screen cannot answer (no name / no coordinates) does not block.
     */
    private fun evaluateLocationRestriction(restriction: Restriction, context: PlayerContext): Boolean {
        val operator = restriction.operator.trim().lowercase().replace('_', '-')
        val negated = operator == "is-not-inside" || operator == "is-not-inside-any"
        val values = restriction.values

        val target = parseCoordinates(values)
        if (target != null) {
            val here = runCatching { locationSource?.invoke() }.getOrNull()
            if (here == null || (here.first == 0.0 && here.second == 0.0)) {
                Log.d(TAG, "location rule needs coordinates this screen does not have, not blocking")
                return true
            }
            val metres = metresBetween(here.first, here.second, target[0], target[1])
            val inside = metres <= target[2]
            Log.d(TAG, "location ${metres.toInt()}m from target, radius ${target[2].toInt()}m: inside=$inside")
            return if (negated) !inside else inside
        }

        val have = context.locationName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (have == null) {
            Log.d(TAG, "no location set on this screen, location rule not blocking")
            return true
        }
        val wanted = values.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return true
        val inside = have in wanted
        Log.d(TAG, "location '$have' in $wanted: $inside (operator=$operator)")
        return if (negated) !inside else inside
    }

    /** `[lat, lng, radiusMetres]` when the values look like coordinates, else null. */
    private fun parseCoordinates(values: List<String>): DoubleArray? {
        if (values.size < 2) return null
        val lat = values[0].trim().toDoubleOrNull() ?: return null
        val lng = values[1].trim().toDoubleOrNull() ?: return null
        if (kotlin.math.abs(lat) > 90 || kotlin.math.abs(lng) > 180) return null
        val radius = values.getOrNull(2)?.trim()?.toDoubleOrNull() ?: DEFAULT_LOCATION_RADIUS_METRES
        return doubleArrayOf(lat, lng, radius)
    }

    /** Great-circle distance in metres (haversine). */
    private fun metresBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = Math.pow(Math.sin(dLat / 2), 2.0) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2.0)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)))
    }

    private fun evaluateDateRestriction(restriction: Restriction, currentDate: Calendar): Boolean {
        val values = restriction.values
        if (values.isEmpty()) {
            Log.w(TAG, "Date restriction has no values")
            return false
        }

        return when (restriction.operator.lowercase()) {
            "is-between" -> {
                if (values.size < 2) {
                    Log.w(TAG, "is-between operator requires at least 2 values")
                    return false
                }
                val startDate = parseDate(values[0])
                val endDate = parseDate(values[1])
                if (startDate == null || endDate == null) {
                    Log.e(TAG, "Failed to parse dates for is-between: ${values[0]}, ${values[1]}")
                    return false
                }
                val result = compareDates(currentDate, startDate) >= 0 && compareDates(currentDate, endDate) <= 0
                Log.d(TAG, "Date is-between check: ${formatDate(currentDate)} between ${formatDate(startDate)} and ${formatDate(endDate)} = $result")
                result
            }
            "not-on" -> {
                val result = values.none { dateStr ->
                    parseDate(dateStr)?.let { compareDates(currentDate, it) == 0 } ?: false
                }
                Log.d(TAG, "Date not-on check: ${formatDate(currentDate)} not in ${values} = $result")
                result
            }
            "on" -> {
                val result = values.any { dateStr ->
                    parseDate(dateStr)?.let { compareDates(currentDate, it) == 0 } ?: false
                }
                Log.d(TAG, "Date on check: ${formatDate(currentDate)} in ${values} = $result")
                result
            }
            "is-before" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-before operator requires at least 1 value")
                    return false
                }
                val targetDate = parseDate(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse date for is-before: ${values[0]}")
                    return false
                }
                val result = compareDates(currentDate, targetDate) < 0
                Log.d(TAG, "Date is-before check: ${formatDate(currentDate)} before ${formatDate(targetDate)} = $result")
                result
            }
            "is-after" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-after operator requires at least 1 value")
                    return false
                }
                val targetDate = parseDate(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse date for is-after: ${values[0]}")
                    return false
                }
                val result = compareDates(currentDate, targetDate) > 0
                Log.d(TAG, "Date is-after check: ${formatDate(currentDate)} after ${formatDate(targetDate)} = $result")
                result
            }
            else -> {
                Log.w(TAG, "Unknown date operator: ${restriction.operator}")
                false
            }
        }
    }

    private fun evaluateTimeRestriction(restriction: Restriction, currentTime: Calendar): Boolean {
        val values = restriction.values

        // A recurrence says WHEN something fires, not whether it is allowed to — it carries no
        // values to compare against, so the generic "no values means deny" rule below would
        // black-hole it. The firing itself is the interactivity scheduler's job; as a gate a
        // recurrence is always satisfied.
        if (restriction.operator.trim().lowercase().replace('_', '-') in RECURRENCE_OPERATORS) {
            Log.d(TAG, "Time recurrence '${restriction.operator}' is scheduling, not gating — passing")
            return true
        }

        if (values.isEmpty()) {
            Log.w(TAG, "Time restriction has no values")
            return false
        }

        return when (restriction.operator.lowercase()) {
            "is-between" -> {
                if (values.size < 2) {
                    Log.w(TAG, "is-between operator requires at least 2 values")
                    return false
                }
                val startTimeStr = values[0]
                val endTimeStr = values[1]
                val startTime = parseTime(startTimeStr)
                val endTime = parseTime(endTimeStr)
                
                if (startTime == null || endTime == null) {
                    Log.e(TAG, "Failed to parse times for is-between: start='$startTimeStr' parsed=$startTime, end='$endTimeStr' parsed=$endTime")
                    return false
                }
                
                val startCompare = compareTimes(startTime, endTime)
                val currentToStart = compareTimes(currentTime, startTime)
                val currentToEnd = compareTimes(currentTime, endTime)
                
                val result = when {
                    startCompare <= 0 -> {
                        val afterStart = currentToStart >= 0
                        val beforeEnd = currentToEnd <= 0
                        val inRange = afterStart && beforeEnd
                        Log.d(TAG, "Time is-between (normal): current=${formatTime(currentTime)}, start=${formatTime(startTime)}, end=${formatTime(endTime)}, afterStart=$afterStart, beforeEnd=$beforeEnd, result=$inRange")
                        inRange
                    }
                    else -> {
                        val afterStart = currentToStart >= 0
                        val beforeEnd = currentToEnd <= 0
                        val inRange = afterStart || beforeEnd
                        Log.d(TAG, "Time is-between (overnight): current=${formatTime(currentTime)}, start=${formatTime(startTime)}, end=${formatTime(endTime)}, afterStart=$afterStart, beforeEnd=$beforeEnd, result=$inRange")
                        inRange
                    }
                }
                result
            }
            "not-on" -> {
                val result = values.none { timeStr ->
                    parseTime(timeStr)?.let { compareTimesToMinute(currentTime, it) == 0 } ?: false
                }
                Log.d(TAG, "Time not-on check: ${formatTime(currentTime)} not in ${values} = $result")
                result
            }
            "on" -> {
                val result = values.any { timeStr ->
                    parseTime(timeStr)?.let { compareTimesToMinute(currentTime, it) == 0 } ?: false
                }
                Log.d(TAG, "Time on check: ${formatTime(currentTime)} in ${values} = $result")
                result
            }
            "is-before" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-before operator requires at least 1 value")
                    return false
                }
                val targetTime = parseTime(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse time for is-before: ${values[0]}")
                    return false
                }
                val result = compareTimes(currentTime, targetTime) < 0
                Log.d(TAG, "Time is-before check: ${formatTime(currentTime)} before ${formatTime(targetTime)} = $result")
                result
            }
            "is-after" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-after operator requires at least 1 value")
                    return false
                }
                val targetTime = parseTime(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse time for is-after: ${values[0]}")
                    return false
                }
                val result = compareTimes(currentTime, targetTime) >= 0
                Log.d(TAG, "Time is-after check: ${formatTime(currentTime)} after ${formatTime(targetTime)} = $result")
                result
            }
            else -> {
                Log.w(TAG, "Unknown time operator: ${restriction.operator}")
                false
            }
        }
    }

    private fun parseDate(dateStr: String): Calendar? {
        return try {
            val date = dateFormatter.parse(dateStr.trim())
            if (date == null) {
                Log.e(TAG, "Failed to parse date: $dateStr")
                return null
            }
            val cal = Calendar.getInstance()
            cal.time = date
            resetTimeToMidnight(cal)
            cal
        } catch (e: ParseException) {
            Log.e(TAG, "Failed to parse date: $dateStr", e)
            null
        }
    }

    private fun parseTime(timeStr: String): Calendar? {
        val trimmed = timeStr.trim()
        if (trimmed.isEmpty()) {
            Log.w(TAG, "Time string is empty")
            return null
        }

        for (formatter in timeFormatters) {
            try {
                val date = formatter.parse(trimmed)
                if (date != null) {
                    val cal = Calendar.getInstance()
                    cal.time = date
                    resetDateToEpoch(cal)
                    return cal
                }
            } catch (e: ParseException) {
                continue
            }
        }

        try {
            val normalized = normalizeTimeString(trimmed)
            for (formatter in timeFormatters) {
                try {
                    val date = formatter.parse(normalized)
                    if (date != null) {
                        val cal = Calendar.getInstance()
                        cal.time = date
                        resetDateToEpoch(cal)
                        return cal
                    }
                } catch (e: ParseException) {
                    continue
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to normalize time string: $trimmed", e)
        }

        Log.e(TAG, "Failed to parse time with any format: $timeStr")
        return null
    }

    private fun normalizeTimeString(timeStr: String): String {
        var normalized = timeStr.trim()
        val upper = normalized.uppercase()

        if (upper.contains("AM") || upper.contains("PM")) {
            normalized = normalized.replace("am", "AM", ignoreCase = true)
                .replace("pm", "PM", ignoreCase = true)
            
            if (normalized.contains(" ")) {
                val parts = normalized.split(" ")
                if (parts.size == 2) {
                    val timePart = parts[0]
                    val ampmPart = parts[1]
                    normalized = "$timePart $ampmPart"
                }
            } else {
                val ampmIndex = if (upper.contains("AM")) upper.indexOf("AM") else upper.indexOf("PM")
                if (ampmIndex > 0) {
                    val timePart = normalized.substring(0, ampmIndex)
                    val ampmPart = normalized.substring(ampmIndex)
                    normalized = "$timePart $ampmPart"
                }
            }
        }

        return normalized
    }

    private fun getCurrentDate(): Calendar {
        val cal = Calendar.getInstance()
        resetTimeToMidnight(cal)
        return cal
    }

    private fun getCurrentTime(): Calendar {
        val cal = Calendar.getInstance()
        resetDateToEpoch(cal)
        return cal
    }

    private fun resetTimeToMidnight(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    private fun resetDateToEpoch(cal: Calendar) {
        cal.set(Calendar.YEAR, 1970)
        cal.set(Calendar.MONTH, Calendar.JANUARY)
        cal.set(Calendar.DAY_OF_MONTH, 1)
    }

    private fun compareDates(date1: Calendar, date2: Calendar): Int {
        val year1 = date1.get(Calendar.YEAR)
        val year2 = date2.get(Calendar.YEAR)
        if (year1 != year2) return year1 - year2

        val day1 = date1.get(Calendar.DAY_OF_YEAR)
        val day2 = date2.get(Calendar.DAY_OF_YEAR)
        return day1 - day2
    }

    /**
     * SGX-056: "time is on 14:00" means DURING the minute 14:00, not at the instant
     * 14:00:00. [compareTimes] includes seconds, and the CMS only ever sends HH:mm (so the
     * parsed value has seconds = 0) — an `on` restriction was therefore true for exactly one
     * second per day and the scheduler, which wakes every 30s, could essentially never catch
     * it. The screen stayed on "No Scheduled Content Found" all day.
     */
    private fun compareTimesToMinute(time1: Calendar, time2: Calendar): Int {
        val hour1 = time1.get(Calendar.HOUR_OF_DAY)
        val hour2 = time2.get(Calendar.HOUR_OF_DAY)
        if (hour1 != hour2) return hour1 - hour2
        return time1.get(Calendar.MINUTE) - time2.get(Calendar.MINUTE)
    }

    private fun compareTimes(time1: Calendar, time2: Calendar): Int {
        val hour1 = time1.get(Calendar.HOUR_OF_DAY)
        val hour2 = time2.get(Calendar.HOUR_OF_DAY)
        if (hour1 != hour2) return hour1 - hour2

        val min1 = time1.get(Calendar.MINUTE)
        val min2 = time2.get(Calendar.MINUTE)
        if (min1 != min2) return min1 - min2

        val sec1 = time1.get(Calendar.SECOND)
        val sec2 = time2.get(Calendar.SECOND)
        return sec1 - sec2
    }

    private fun formatDate(cal: Calendar): String {
        return dateFormatter.format(cal.time)
    }

    private fun formatTime(cal: Calendar): String {
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    fun getCampaignEndTime(schedule: CampaignSchedule?): Long? {
        if (schedule == null) return null

        return try {
            if (schedule.always_play == true) return null

            val restrictions = schedule.restrictions
            if (restrictions.isNullOrEmpty()) return null

            var latestEndDateTime: Calendar? = null

            restrictions.forEach { restriction ->
                when (restriction.type.lowercase()) {
                    "date" -> {
                        when (restriction.operator.lowercase()) {
                            "is-between" -> {
                                if (restriction.values.size >= 2) {
                                    parseDate(restriction.values[1])?.let { endDate ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = endDate.timeInMillis
                                        endDateTime.set(Calendar.HOUR_OF_DAY, 23)
                                        endDateTime.set(Calendar.MINUTE, 59)
                                        endDateTime.set(Calendar.SECOND, 59)
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                            "is-before" -> {
                                if (restriction.values.isNotEmpty()) {
                                    parseDate(restriction.values[0])?.let { beforeDate ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = beforeDate.timeInMillis
                                        endDateTime.add(Calendar.SECOND, -1)
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // SGX-056: a `time` restriction is a DAILY window, not an end of life.
                    // It used to contribute here, and CampaignScheduler treats the end time as
                    // terminal — once passed it marks the campaign invalid and stops
                    // re-evaluating it. A campaign restricted to 17:04–20:04 with no date range
                    // therefore died at 20:04 on its first evening and never came back the next
                    // day. Only `date` restrictions can end a campaign; the daily window is
                    // enforced by the per-tick isCampaignScheduled() check instead.
                }
            }

            latestEndDateTime?.timeInMillis
        } catch (e: Exception) {
            Log.e(TAG, "Error calculating campaign end time: ${e.message}", e)
            null
        }
    }

    fun hasReachedEndTime(schedule: CampaignSchedule?): Boolean {
        val endTime = getCampaignEndTime(schedule) ?: return false
        val hasReached = System.currentTimeMillis() >= endTime
        if (hasReached) {
            Log.d(TAG, "Campaign has reached end time. Current: ${System.currentTimeMillis()}, End: $endTime")
        }
        return hasReached
    }
}
