package com.signagex.ai.adslot

import com.signagex.ai.adslot.model.AdScheduleRule
import com.signagex.ai.adslot.schedule.AdFrequencyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class AdFrequencyPolicyTest {

    /** A local time on Wednesday 2026-11-04 (ISO weekday 3). */
    private fun wed(hour: Int, minute: Int = 0): Calendar = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.NOVEMBER, 4, hour, minute, 0)
    }

    private val weekdaysMorning = AdScheduleRule(days = listOf(1, 2, 3, 4, 5), from = "06:00", to = "12:00", plays_per_hour = 15)

    @Test
    fun isoWeekdayIsMondayOne() {
        assertEquals(3, AdFrequencyPolicy.isoWeekday(wed(9)))
        val sunday = Calendar.getInstance().apply { clear(); set(2026, Calendar.NOVEMBER, 8, 9, 0) }
        assertEquals(7, AdFrequencyPolicy.isoWeekday(sunday))
        val monday = Calendar.getInstance().apply { clear(); set(2026, Calendar.NOVEMBER, 2, 9, 0) }
        assertEquals(1, AdFrequencyPolicy.isoWeekday(monday))
    }

    @Test
    fun parsesTimes() {
        assertEquals(360, AdFrequencyPolicy.minutesOf("06:00"))
        assertEquals(375, AdFrequencyPolicy.minutesOf("06:15:00"))
        assertEquals(1440, AdFrequencyPolicy.minutesOf("24:00"))
        assertNull(AdFrequencyPolicy.minutesOf("25:00"))
        assertNull(AdFrequencyPolicy.minutesOf("bad"))
        assertNull(AdFrequencyPolicy.minutesOf(null))
    }

    @Test
    fun capComesFromTheRuleCoveringNow() {
        assertEquals(15, AdFrequencyPolicy.playsPerHourNow(listOf(weekdaysMorning), wed(9, 30)))
        // 12:00 is the end of the window (exclusive).
        assertNull(AdFrequencyPolicy.playsPerHourNow(listOf(weekdaysMorning), wed(12, 0)))
        // Saturday is not in the rule.
        val saturday = Calendar.getInstance().apply { clear(); set(2026, Calendar.NOVEMBER, 7, 9, 0) }
        assertNull(AdFrequencyPolicy.playsPerHourNow(listOf(weekdaysMorning), saturday))
    }

    @Test
    fun overlappingRulesUseTheMostGenerous() {
        val busy = AdScheduleRule(days = listOf(3), from = "09:00", to = "10:00", plays_per_hour = 30)
        assertEquals(30, AdFrequencyPolicy.playsPerHourNow(listOf(weekdaysMorning, busy), wed(9, 15)))
        val everyLoop = AdScheduleRule(days = listOf(3), from = "09:00", to = "10:00", plays_per_hour = null)
        assertNull(AdFrequencyPolicy.playsPerHourNow(listOf(weekdaysMorning, everyLoop), wed(9, 15)))
    }

    @Test
    fun ruleWithoutDaysCoversEveryDay() {
        val allWeek = AdScheduleRule(days = null, from = "00:00", to = "24:00", plays_per_hour = 4)
        assertEquals(4, AdFrequencyPolicy.playsPerHourNow(listOf(allWeek), wed(23, 59)))
    }

    @Test
    fun noCapMeansEveryLoop() {
        assertTrue(AdFrequencyPolicy.decide(null, 999, System.currentTimeMillis(), System.currentTimeMillis()).allowed)
    }

    @Test
    fun hourlyCapStopsPlays() {
        val d = AdFrequencyPolicy.decide(cap = 15, playsThisHour = 15, lastPlayStartMs = null, nowMs = 0)
        assertFalse(d.allowed)
        assertEquals(AdFrequencyPolicy.REASON_HOURLY_CAP, d.reason)
    }

    @Test
    fun zeroCapNeverPlays() {
        assertFalse(AdFrequencyPolicy.decide(0, 0, null, 0).allowed)
    }

    /**
     * The example from the CMS: a 30 s loop holding a 20 s ad space, 15 plays per hour.
     * The ad must come about every 4 minutes (every 8th loop), not 15 times in a row at the
     * start of the hour.
     */
    @Test
    fun playsAreSpreadOverTheHour() {
        val loopMs = 30_000L
        val cap = 15
        var plays = 0
        var last: Long? = null
        val playedAt = mutableListOf<Long>()
        var t = 0L
        while (t < 3_600_000L) {
            if (AdFrequencyPolicy.decide(cap, plays, last, t).allowed) {
                plays++
                last = t
                playedAt += t
            }
            t += loopMs
        }
        assertEquals(15, plays)
        // Every gap is 4 minutes (8 loops).
        playedAt.zipWithNext { a, b -> assertEquals(240_000L, b - a) }
    }

    /** The cap is the limit even when loops are long: a 10 min loop can only reach 6 an hour. */
    @Test
    fun longLoopsPlayEveryTimeUnderTheCap() {
        var plays = 0
        var last: Long? = null
        var t = 0L
        while (t < 3_600_000L) {
            if (AdFrequencyPolicy.decide(30, plays, last, t).allowed) {
                plays++
                last = t
            }
            t += 600_000L
        }
        assertEquals(6, plays)
    }

    @Test
    fun aLoopThatDriftsALittleStillPlays() {
        // Gap for 15/h is 240 s; a play 230 s after the last one is within the tolerance.
        assertTrue(AdFrequencyPolicy.decide(15, 1, 0L, 230_000L).allowed)
        assertFalse(AdFrequencyPolicy.decide(15, 1, 0L, 200_000L).allowed)
    }
}
