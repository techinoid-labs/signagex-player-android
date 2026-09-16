package com.signagex.ai.adslot.schedule

import android.util.Log
import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.data.restriction.TimePlanner
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdSlotScheduleEvaluator @Inject constructor(
    private val timePlanner: TimePlanner,
    private val playCounterStore: AdSlotPlayCounterStore,
) {
    // SGX-048: Server sends times in UTC — parse as UTC, then convert to device local.
    private val utcTimeZone = TimeZone.getTimeZone("UTC")
    private val localTimeZone = TimeZone.getDefault()

    private val dateFormatterUtc = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = utcTimeZone
    }
    private val timeFormattersUtc = listOf(
        SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = utcTimeZone },
        SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = utcTimeZone },
    )

    // For debug logging only
    private val localTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
        timeZone = localTimeZone
    }
    private val localDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = localTimeZone
    }

    fun shouldPlay(slot: AdSlotPayload): Boolean {
        playCounterStore.syncBaseline(slot)

        // SGX-045: skip_playback flag is ignored — time-based scheduling controls playback.
        if (slot.skip_playback) {
            Log.d(TAG, "skip_playback=true for ${slot.slot_timeline_id}, ignoring — using time-based scheduling")
        }

        if (!isLiveStatus(slot.status) || !isLiveStatus(slot.flight_status)) {
            Log.d(TAG, "slot status: status=${slot.status} flight=${slot.flight_status} (non-cancelled statuses allowed)")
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

        // SGX-054: no duration gate here.
        //
        // This used to reject the slot when neither schedule.ad_duration_seconds nor the first
        // item carried a duration. Duration is not a scheduling question, and treating a
        // missing one as "do not play" made an unconfigured slot indistinguishable from an
        // out-of-flight one — the zone just went black, and the only clue was
        // "invalid ad duration" buried in logcat. AdSlotPlaybackCoordinator already resolves
        // duration with a full fallback chain ending at 10s, so nothing is lost by letting it
        // decide. What genuinely stops playback is having no playable item, and the
        // coordinator reports that on its own as NO_PLAYABLE_ITEM.
        Log.d(TAG, "ad slot ${slot.slot_timeline_id} allowed to play (time-based)")
        return true
    }

    /**
     * SGX-045: Status check is permissive — only "cancelled" blocks playback.
     * "pending", "live", null/blank all allow playback since time-based scheduling
     * (flight dates/times) is the primary gate.
     */
    private fun isLiveStatus(status: String?): Boolean {
        if (status.isNullOrBlank()) return true
        return !status.equals("cancelled", ignoreCase = true)
    }

    private fun isWithinFlightDates(slot: AdSlotPayload): Boolean {
        val start = slot.start_date ?: return true
        val end = slot.end_date ?: return true
        val startCal = parseDateUtcToLocal(start) ?: return false
        val endCal = parseDateUtcToLocal(end) ?: return false
        Log.d(TAG, "flight dates: start=${localDateFormat.format(startCal.time)} end=${localDateFormat.format(endCal.time)} (UTC→local)")
        return timePlanner.isDateInRange(startCal, endCal)
    }

    private fun isWithinFlightTimes(slot: AdSlotPayload): Boolean {
        val start = slot.start_time ?: return true
        val end = slot.end_time ?: return true
        val startCal = parseTimeUtcToLocal(start) ?: return false
        val endCal = parseTimeUtcToLocal(end) ?: return false
        Log.d(TAG, "flight times: UTC ${start}-${end} → local ${localTimeFormat.format(startCal.time)}-${localTimeFormat.format(endCal.time)}")
        return timePlanner.isTimeInRange(startCal, endCal)
    }

    /**
     * SGX-048: Parse date string as UTC, convert to device-local Calendar for comparison.
     */
    private fun parseDateUtcToLocal(dateStr: String): Calendar? {
        return try {
            val date = dateFormatterUtc.parse(dateStr.trim()) ?: return null
            Calendar.getInstance(localTimeZone).apply { time = date }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * SGX-048: Parse time string as UTC, convert to device-local Calendar.
     * The time is converted from UTC to local timezone (e.g., 15:36 UTC → 20:36 PKT).
     * Date fields are reset to epoch for time-only comparison.
     */
    private fun parseTimeUtcToLocal(timeStr: String): Calendar? {
        for (formatter in timeFormattersUtc) {
            try {
                val date = formatter.parse(timeStr.trim()) ?: continue
                // date is now a Date object representing that time in UTC.
                // Create a Calendar in local timezone — the hour/minute will auto-convert.
                return Calendar.getInstance(localTimeZone).apply {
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

