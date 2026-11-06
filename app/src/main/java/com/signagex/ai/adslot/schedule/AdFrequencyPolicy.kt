package com.signagex.ai.adslot.schedule

import com.signagex.ai.adslot.model.AdScheduleRule
import java.util.Calendar

/**
 * How often an ad may play, read from the weekly rules the CMS sends in `schedule.rules`.
 *
 * Each rule is `{days, from, to, plays_per_hour}`: days are ISO weekdays (1 = Monday …
 * 7 = Sunday), times are the screen's local `HH:mm` (`24:00` = end of day), and
 * `plays_per_hour` is a cap per clock hour (absent = every loop). The CMS already decides
 * WHEN an ad plays (pause, rules, skip dates) and republishes when that changes; the player
 * only has to keep to the hourly cap, and spreads the plays over the hour instead of using
 * them all in the first minutes.
 *
 * Ads saved before rules existed carry no `rules`; they keep the old daypart cap
 * (see [AdSlotScheduleEvaluator]).
 *
 * Pure Kotlin (no Android types) so it can be unit tested.
 */
object AdFrequencyPolicy {

    /** Plays may come a little early: loops never line up exactly with the ideal gap. */
    const val SPACING_TOLERANCE = 0.9

    const val REASON_HOURLY_CAP = "hourly_cap"
    const val REASON_SPACING = "spacing"
    const val REASON_NO_PLAYS = "no_plays_allowed"

    data class Decision(val allowed: Boolean, val reason: String? = null)

    /** ISO weekday of [cal]: 1 = Monday … 7 = Sunday. */
    fun isoWeekday(cal: Calendar): Int = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1

    /** `HH:mm` or `HH:mm:ss` to minutes since midnight; `24:00` is 1440. Null when invalid. */
    fun minutesOf(raw: String?): Int? {
        val parts = raw?.trim()?.split(":") ?: return null
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h == 24 && m == 0) return 1440
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /** The rules that cover [now] (its weekday and time of day). */
    fun rulesCovering(rules: List<AdScheduleRule>, now: Calendar): List<AdScheduleRule> {
        val day = isoWeekday(now)
        val minutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return rules.filter { rule ->
            val days = rule.days.orEmpty()
            val from = minutesOf(rule.from) ?: return@filter false
            val to = minutesOf(rule.to) ?: return@filter false
            (days.isEmpty() || day in days) && minutes >= from && minutes < to
        }
    }

    /**
     * The hourly cap right now, or null for no cap. When rules overlap the most generous one
     * wins (a rule without a cap means every loop). Outside every rule there is no cap here:
     * the CMS stops sending the ad's items outside its schedule, and the player must not go
     * blank because its clock is a minute off the CMS's.
     */
    fun playsPerHourNow(rules: List<AdScheduleRule>, now: Calendar): Int? {
        val covering = rulesCovering(rules, now)
        if (covering.isEmpty()) return null
        if (covering.any { it.plays_per_hour == null }) return null
        return covering.mapNotNull { it.plays_per_hour }.maxOrNull()
    }

    /**
     * @param cap plays allowed this clock hour (null = no cap)
     * @param playsThisHour plays already counted in this clock hour
     * @param lastPlayStartMs when the previous play started (null = none yet)
     */
    fun decide(cap: Int?, playsThisHour: Int, lastPlayStartMs: Long?, nowMs: Long): Decision {
        if (cap == null) return Decision(true)
        if (cap <= 0) return Decision(false, REASON_NO_PLAYS)
        if (playsThisHour >= cap) return Decision(false, REASON_HOURLY_CAP)
        if (lastPlayStartMs != null) {
            val gapMs = 3_600_000L / cap
            if (nowMs - lastPlayStartMs < (gapMs * SPACING_TOLERANCE).toLong()) {
                return Decision(false, REASON_SPACING)
            }
        }
        return Decision(true)
    }
}
