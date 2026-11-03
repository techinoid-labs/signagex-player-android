package com.signagex.ai.data.interactivity

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.signagex.ai.domain.model.interactivity.Interactivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Fires the interactivity activations that are driven by the clock rather than by input:
 * `specific_time` one-shots and `every-hour`-style recurrences.
 *
 * Also owns the idle timer behind `interactivity_timeout` — the window after a triggered item
 * during which no further input arrives, after which the player goes back to normal playback.
 *
 * All callbacks land on the main looper, so [onActivate] may touch the UI directly.
 */
class InteractivityScheduler(
    private val store: InteractivityStore,
    private val onActivate: (Interactivity, String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val scheduled = mutableListOf<Runnable>()
    private var idleRunnable: Runnable? = null

    /**
     * Rebuilds every clock-driven activation from the current payload. Safe to call repeatedly —
     * the previous set is cancelled first, so a republished payload does not leave orphan timers
     * firing against items that no longer exist.
     */
    fun reschedule() {
        cancelScheduled()

        store.specificTimes().forEach { (item, isoLocal) -> scheduleSpecificTime(item, isoLocal) }
        store.recurring().forEach { (item, operator) -> scheduleRecurrence(item, operator) }

        Log.i(TAG, "scheduled ${scheduled.size} clock-driven activation(s)")
    }

    private fun scheduleSpecificTime(item: Interactivity, isoLocal: String) {
        val at = parseLocalDateTime(isoLocal) ?: run {
            Log.e(TAG, "unparseable specific_time '$isoLocal' on '${item.name}'")
            return
        }

        val delay = at - System.currentTimeMillis()
        if (delay <= 0) {
            // The CMS keeps sending past instants — they are history, not a reason to fire now.
            Log.i(TAG, "specific_time '$isoLocal' on '${item.name}' already passed — ignoring")
            return
        }

        post(delay) { onActivate(item, "$SOURCE_SPECIFIC_TIME:$isoLocal") }
        Log.i(TAG, "'${item.name}' scheduled at $isoLocal (in ${delay / 1000}s)")
    }

    private fun scheduleRecurrence(item: Interactivity, operator: String) {
        val period = when (operator) {
            "every-minute" -> 60_000L
            "every-hour" -> 3_600_000L
            "every-day" -> 86_400_000L
            "every-week" -> 604_800_000L
            else -> {
                Log.e(TAG, "unknown recurrence '$operator' on '${item.name}'")
                return
            }
        }

        // Align to the LOCAL boundary rather than to whenever the player happened to boot, so
        // "every hour" means on the hour. Aligning to the epoch fired at :30 in +5:30 zones.
        val now = System.currentTimeMillis()
        val local = now + java.util.TimeZone.getDefault().getOffset(now)
        val delay = period - (local % period)

        lateinit var tick: Runnable
        tick = Runnable {
            onActivate(item, "$SOURCE_RECURRING:$operator")
            handler.postDelayed(tick, period)
        }
        scheduled.add(tick)
        handler.postDelayed(tick, delay)

        Log.i(TAG, "'${item.name}' recurs $operator, first in ${delay / 1000}s")
    }

    /**
     * Starts (or restarts) the idle window: [onExpired] runs when no touch or key press re-arms
     * it within `interactivity_timeout` seconds. Re-armed on every interaction.
     */
    fun armIdleTimeout(onExpired: () -> Unit) {
        cancelIdleTimeout()

        val seconds = store.idleTimeoutSeconds() ?: return
        val runnable = Runnable {
            Log.i(TAG, "idle timeout (${seconds}s) expired")
            idleRunnable = null
            onExpired()
        }
        idleRunnable = runnable
        handler.postDelayed(runnable, seconds * 1000L)
        Log.d(TAG, "idle timeout armed for ${seconds}s")
    }

    fun cancelIdleTimeout() {
        idleRunnable?.let { handler.removeCallbacks(it) }
        idleRunnable = null
    }

    private fun cancelScheduled() {
        scheduled.forEach { handler.removeCallbacks(it) }
        scheduled.clear()
    }

    fun cancelAll() {
        cancelScheduled()
        cancelIdleTimeout()
    }

    /** Whether clock-driven activations are armed (they must survive campaign changes). */
    val hasScheduled: Boolean get() = scheduled.isNotEmpty()

    private fun post(delay: Long, action: () -> Unit) {
        val runnable = Runnable { action() }
        scheduled.add(runnable)
        handler.postDelayed(runnable, delay)
    }

    /**
     * `specific_time` carries no zone, so it is read as device-local — the only reading that
     * matches an operator setting a time while looking at the screen's own clock.
     */
    private fun parseLocalDateTime(value: String): Long? = try {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        format.parse(value.trim())?.let { parsed ->
            Calendar.getInstance().apply { time = parsed }.timeInMillis
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "InteractivityScheduler"
        const val SOURCE_SPECIFIC_TIME = "specific_time"
        const val SOURCE_RECURRING = "recurring"
    }
}
