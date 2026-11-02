package com.signagex.ai.data.settings

import com.google.gson.JsonElement
import com.signagex.ai.domain.ScheduleSlot
import java.util.Calendar

/**
 * Time-range maths shared by the working schedule, the download schedule and scheduled
 * brightness. Pure (the clock is passed in) so it is unit tested on the JVM.
 *
 * The CMS contract: days are a Sunday-first string of seven 0/1 flags, times are "HH:mm" in
 * the player's local time, and a range whose end is not after its start runs past midnight —
 * it then belongs to the day it STARTS on ("Fri 22:00-06:00" covers Saturday 03:00).
 */
object ScheduleWindow {

    /** A parsed range. Minutes since midnight; [days] indexed Sunday = 0. */
    data class Range(val days: BooleanArray, val fromMinute: Int, val toMinute: Int) {
        val overnight: Boolean get() = toMinute <= fromMinute

        override fun equals(other: Any?): Boolean =
            other is Range && days.contentEquals(other.days) &&
                fromMinute == other.fromMinute && toMinute == other.toMinute

        override fun hashCode(): Int =
            (days.contentHashCode() * 31 + fromMinute) * 31 + toMinute
    }

    private const val MINUTES_PER_DAY = 24 * 60

    /** "HH:mm" → minutes since midnight, or null when malformed. "24:00" is end of day. */
    fun parseTime(value: String?): Int? {
        val parts = value?.trim()?.split(":") ?: return null
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h == 24 && m == 0) return MINUTES_PER_DAY
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /** Accepts `"0111110"`, `["0111110"]` or a JSON null; anything else ticks no day. */
    fun parseDays(element: JsonElement?): BooleanArray {
        val raw = when {
            element == null || element.isJsonNull -> null
            element.isJsonArray -> element.asJsonArray.firstOrNull()?.takeIf { it.isJsonPrimitive }?.asString
            element.isJsonPrimitive -> element.asString
            else -> null
        }?.trim()
        if (raw == null || raw.length != 7 || raw.any { it != '0' && it != '1' }) return BooleanArray(7)
        return BooleanArray(7) { raw[it] == '1' }
    }

    /** Ranges that can ever apply: malformed times and day-less rows are dropped. */
    fun parse(slots: List<ScheduleSlot>?): List<Range> = slots.orEmpty().mapNotNull { slot ->
        val from = parseTime(slot.from) ?: return@mapNotNull null
        val to = parseTime(slot.to) ?: return@mapNotNull null
        val days = parseDays(slot.days)
        if (days.none { it }) null else Range(days, from, to)
    }

    /** Sunday = 0 … Saturday = 6, from a [Calendar]. */
    private fun dayIndex(calendar: Calendar): Int = calendar.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY

    private fun minuteOfDay(calendar: Calendar): Int =
        calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)

    fun isInside(range: Range, now: Calendar): Boolean {
        val day = dayIndex(now)
        val minute = minuteOfDay(now)
        if (!range.overnight) return range.days[day] && minute >= range.fromMinute && minute < range.toMinute
        val yesterday = (day + 6) % 7
        return (range.days[day] && minute >= range.fromMinute) ||
            (range.days[yesterday] && minute < range.toMinute)
    }

    fun isInsideAny(ranges: List<Range>, now: Calendar): Boolean = ranges.any { isInside(it, now) }

    /**
     * The next moment (wall clock, millis) any range starts, searching up to a week ahead.
     * Null when there is no range. Used for "Opens at …" on the closed screen.
     */
    fun nextStart(ranges: List<Range>, now: Calendar): Calendar? {
        if (ranges.isEmpty()) return null
        var best: Calendar? = null
        for (offset in 0..7) {
            val day = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val index = dayIndex(day)
            for (range in ranges) {
                if (!range.days[index]) continue
                val start = (day.clone() as Calendar).apply {
                    set(Calendar.HOUR_OF_DAY, range.fromMinute / 60)
                    set(Calendar.MINUTE, range.fromMinute % 60)
                }
                if (start.after(now) && (best == null || start.before(best))) best = start
            }
            if (best != null) return best
        }
        return best
    }
}
