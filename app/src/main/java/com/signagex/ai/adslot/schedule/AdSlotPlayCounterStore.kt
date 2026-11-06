package com.signagex.ai.adslot.schedule

import android.content.Context
import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.adslot.model.PerTimeFrameAllocation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdSlotPlayCounterStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val dateKey: String
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(System.currentTimeMillis())

    fun syncBaseline(slot: AdSlotPayload) {
        val slotId = slot.slot_timeline_id
        slot.schedule?.allocation?.per_time_frame?.forEach { frame ->
            val remaining = frame.remaining_seconds
                ?: ((frame.total_seconds ?: 0) - (frame.used_seconds ?: 0))
            val syncToken = frame.used_seconds ?: 0
            val tokenKey = syncTokenKey(slotId, frame.time_frame)
            val editor = prefs.edit()
                .putInt(baselineKey(slotId, frame.time_frame), remaining.coerceAtLeast(0))
            if (prefs.getInt(tokenKey, -1) != syncToken) {
                editor
                    .putInt(consumedKey(slotId, frame.time_frame), 0)
                    .putInt(countKey(slotId, frame.time_frame), 0)
                    .putInt(tokenKey, syncToken)
            }
            editor.apply()
        }
    }

    fun getRemainingSeconds(slotId: String, daypart: String): Int {
        return prefs.getInt(baselineKey(slotId, daypart), Int.MAX_VALUE)
    }

    fun getPlayCount(slotId: String, daypart: String): Int {
        return prefs.getInt(countKey(slotId, daypart), 0)
    }

    fun recordPlay(
        slotId: String,
        daypart: String,
        durationSeconds: Int,
        startedAtMs: Long = System.currentTimeMillis(),
    ) {
        val consumed = prefs.getInt(consumedKey(slotId, daypart), 0) + durationSeconds
        val count = prefs.getInt(countKey(slotId, daypart), 0) + 1
        val hourKey = hourKey(slotId, startedAtMs)
        prefs.edit()
            .putInt(consumedKey(slotId, daypart), consumed)
            .putInt(countKey(slotId, daypart), count)
            .putInt(hourKey, prefs.getInt(hourKey, 0) + 1)
            .putLong(lastStartKey(slotId), startedAtMs)
            .apply()
        pruneOldKeys()
    }

    /** Plays of this ad space counted in the clock hour of [nowMs]. */
    fun getHourPlayCount(slotId: String, nowMs: Long = System.currentTimeMillis()): Int =
        prefs.getInt(hourKey(slotId, nowMs), 0)

    /** When the last counted play of this ad space started, or null. */
    fun getLastPlayStartMs(slotId: String): Long? =
        prefs.getLong(lastStartKey(slotId), -1L).takeIf { it > 0 }

    /** Counters are per day; drop older days once in a while so the file does not grow forever. */
    private fun pruneOldKeys() {
        val all = prefs.all
        if (all.size < PRUNE_ABOVE) return
        val today = dateKey
        val editor = prefs.edit()
        all.keys
            .filter { it.startsWith("adslot.") && !it.startsWith("adslot.last.") && !it.contains(today) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    fun getConsumedSeconds(slotId: String, daypart: String): Int {
        return prefs.getInt(consumedKey(slotId, daypart), 0)
    }

    fun getFrequencyCap(slot: AdSlotPayload, daypart: String): Int {
        return slot.frequency_cap?.per_time_frame?.get(daypart) ?: Int.MAX_VALUE
    }

    fun findAllocation(slot: AdSlotPayload, daypart: String): PerTimeFrameAllocation? {
        return slot.schedule?.allocation?.per_time_frame?.find {
            it.time_frame.equals(daypart, ignoreCase = true)
        }
    }

    private fun baselineKey(slotId: String, daypart: String) =
        "adslot.baseline.$dateKey.$slotId.$daypart"

    private fun consumedKey(slotId: String, daypart: String) =
        "adslot.consumed.$dateKey.$slotId.$daypart"

    private fun countKey(slotId: String, daypart: String) =
        "adslot.count.$dateKey.$slotId.$daypart"

    private fun syncTokenKey(slotId: String, daypart: String) =
        "adslot.sync.$dateKey.$slotId.$daypart"

    private fun hourKey(slotId: String, atMs: Long) =
        "adslot.hour.${SimpleDateFormat("yyyy-MM-dd-HH", Locale.US).format(atMs)}.$slotId"

    private fun lastStartKey(slotId: String) = "adslot.last.$slotId"

    companion object {
        private const val PREFS_NAME = "adslot.play.counters"
        private const val PRUNE_ABOVE = 500
    }
}
