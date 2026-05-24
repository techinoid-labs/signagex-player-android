package com.signagex.ai.adslot.schedule

import android.util.Log
import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.data.restriction.TimePlanner
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdSlotScheduleEvaluator @Inject constructor(
    private val timePlanner: TimePlanner,
    private val playCounterStore: AdSlotPlayCounterStore,
) {
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFormatters = listOf(
        SimpleDateFormat("HH:mm:ss", Locale.US),
        SimpleDateFormat("HH:mm", Locale.US),
    )

    init {
        dateFormatter.timeZone = java.util.TimeZone.getDefault()
        timeFormatters.forEach { it.timeZone = java.util.TimeZone.getDefault() }
    }

    fun shouldPlay(slot: AdSlotPayload): Boolean {
        playCounterStore.syncBaseline(slot)

        if (slot.skip_playback) {
            Log.d(TAG, "skip_playback=true for ${slot.slot_timeline_id}")
            return false
        }

        if (!isLiveStatus(slot.status) || !isLiveStatus(slot.flight_status)) {
            Log.d(TAG, "slot not live: status=${slot.status} flight=${slot.flight_status}")
            return false
        }

        if (!isWithinFlightDates(slot)) {
            Log.d(TAG, "outside flight dates for ${slot.slot_timeline_id}")
            return false
        }

        if (!isWithinFlightTimes(slot)) {
            Log.d(TAG, "outside flight times for ${slot.slot_timeline_id}")
            return false
        }

        val daypart = DaypartResolver.currentDaypart()
        val schedule = slot.schedule

        if (schedule?.enabled == true) {
            val allowedDayparts = schedule.dayparts.orEmpty()
            if (allowedDayparts.isNotEmpty() && allowedDayparts.none { it.equals(daypart, ignoreCase = true) }) {
                Log.d(TAG, "daypart $daypart not in $allowedDayparts")
                return false
            }
        }

        val frequencyCap = playCounterStore.getFrequencyCap(slot, daypart)
        val playCount = playCounterStore.getPlayCount(slot.slot_timeline_id, daypart)
        if (playCount >= frequencyCap) {
            Log.d(TAG, "frequency cap reached: $playCount >= $frequencyCap")
            return false
        }

        val adDuration = schedule?.ad_duration_seconds
            ?: slot.items?.minByOrNull { it.sort_order }?.duration_seconds
            ?: 0
        if (adDuration <= 0) {
            Log.w(TAG, "invalid ad duration for ${slot.slot_timeline_id}")
            return false
        }

        val baselineRemaining = playCounterStore.getRemainingSeconds(slot.slot_timeline_id, daypart)
        val consumed = playCounterStore.getConsumedSeconds(slot.slot_timeline_id, daypart)
        val effectiveRemaining = if (baselineRemaining == Int.MAX_VALUE) {
            playCounterStore.findAllocation(slot, daypart)?.remaining_seconds ?: Int.MAX_VALUE
        } else {
            baselineRemaining - consumed
        }

        if (effectiveRemaining < adDuration) {
            Log.d(TAG, "allocation exhausted: remaining=$effectiveRemaining need=$adDuration")
            return false
        }

        return true
    }

    private fun isLiveStatus(status: String?): Boolean {
        if (status.isNullOrBlank()) return true
        return status.equals("live", ignoreCase = true)
    }

    private fun isWithinFlightDates(slot: AdSlotPayload): Boolean {
        val start = slot.start_date ?: return true
        val end = slot.end_date ?: return true
        val startCal = parseDate(start) ?: return false
        val endCal = parseDate(end) ?: return false
        return timePlanner.isDateInRange(startCal, endCal)
    }

    private fun isWithinFlightTimes(slot: AdSlotPayload): Boolean {
        val start = slot.start_time ?: return true
        val end = slot.end_time ?: return true
        val startCal = parseTime(start) ?: return false
        val endCal = parseTime(end) ?: return false
        return timePlanner.isTimeInRange(startCal, endCal)
    }

    private fun parseDate(dateStr: String): Calendar? {
        return try {
            val date = dateFormatter.parse(dateStr.trim()) ?: return null
            Calendar.getInstance().apply { time = date }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseTime(timeStr: String): Calendar? {
        for (formatter in timeFormatters) {
            try {
                val date = formatter.parse(timeStr.trim()) ?: continue
                return Calendar.getInstance().apply {
                    time = date
                    set(Calendar.YEAR, 1970)
                    set(Calendar.MONTH, Calendar.JANUARY)
                    set(Calendar.DAY_OF_MONTH, 1)
                }
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }

    companion object {
        private const val TAG = "AdSlotScheduleEvaluator"
    }
}
