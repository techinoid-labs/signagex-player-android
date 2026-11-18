package com.signagex.ai.data.kiosk

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether a kiosk campaign covers the screen right now, for the parts of the player that must
 * yield to it without depending on the kiosk manager:
 * - signage video pauses (and goes quiet) underneath ([ExoPlayerFragment]);
 * - signage hidden under the kiosk is not counted as played (proof of play, [coveredDuring]);
 * - triggers and on-demand content wait, and touch/key triggers never see the kiosk's taps.
 *
 * Set on the main thread by the kiosk surface when the page is actually shown over signage.
 */
object KioskCoverage {

    @Volatile
    var covering: Boolean = false
        private set

    /** Covered periods in wall-clock millis (start, end; end = null while still covering). */
    private val periods = ArrayDeque<LongArray>()
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    /** Called by the kiosk surface; listeners run on the main thread. */
    fun set(value: Boolean, nowMillis: Long = System.currentTimeMillis()) {
        if (value == covering) return
        covering = value
        synchronized(periods) {
            if (value) {
                periods.addLast(longArrayOf(nowMillis, -1L))
                while (periods.size > MAX_PERIODS) periods.removeFirst()
            } else {
                periods.lastOrNull()?.let { if (it[1] < 0) it[1] = nowMillis }
            }
        }
        val run = Runnable { listeners.forEach { runCatching { it(value) } } }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    fun addListener(listener: (Boolean) -> Unit) { listeners += listener }
    fun removeListener(listener: (Boolean) -> Unit) { listeners -= listener }

    /**
     * True when the kiosk covered the screen at any moment between [fromMillis] and [toMillis]:
     * signage shown in that span was (at least partly) hidden, so it is not a play.
     */
    fun coveredDuring(fromMillis: Long, toMillis: Long = System.currentTimeMillis()): Boolean =
        synchronized(periods) {
            periods.any { p ->
                val end = if (p[1] < 0) Long.MAX_VALUE else p[1]
                p[0] < toMillis && end > fromMillis
            }
        }

    private const val MAX_PERIODS = 50
}
