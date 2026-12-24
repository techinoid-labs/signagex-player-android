package com.signagex.ai.ui.player

/**
 * Keeps the last picture on screen while newly published content gets ready.
 *
 * A publish rebuilds the layout at once: the old zones are removed and the new ones start
 * loading. A web page (a Photo Wall, any web app) draws nothing until its WebView has loaded,
 * and the WebView is transparent, so for one to two seconds the dark player background showed
 * (QA, Qbic BXP-320: 1.94 s at brightness 18/255). The activity captures the screen before the
 * swap and shows it over the new content; this class decides when that picture may go:
 *
 *  - every web page / video started during the hold registers with [waitFor] and reports
 *    [done] once it has drawn (or failed, or gone);
 *  - the picture goes once [settleMs] has passed (time for the new zones to start their items)
 *    and nothing is still waiting;
 *  - it never stays longer than [maxHoldMs] from the first hold, whatever the content does;
 *  - [release] lets it go at once (another screen such as a download, errors, teardown).
 *
 * Pure Kotlin (timers come from [Scheduler]) so it is unit tested on the JVM. Main thread only.
 * Same rules as the Linux player's ScreenHandover.
 */
class ScreenHandover(
    private val scheduler: Scheduler,
    val maxHoldMs: Long = MAX_HOLD_MS,
    val settleMs: Long = SETTLE_MS,
) {
    fun interface Cancellable {
        fun cancel()
    }

    fun interface Scheduler {
        fun schedule(delayMs: Long, task: () -> Unit): Cancellable
    }

    enum class Reason { READY, TIMEOUT, RELEASED }

    /** Called once when a hold ends; the picture should fade out (or go at once). */
    var onRelease: ((Reason) -> Unit)? = null

    /** A picture is being held. */
    var holding: Boolean = false
        private set

    private var generation = 0
    private var pending = 0
    private var settled = false
    private var maxTimer: Cancellable? = null
    private var settleTimer: Cancellable? = null

    /**
     * Starts holding (the caller has just put the captured picture on screen). A hold while one
     * is already running restarts the wait for the newest content but keeps the original
     * deadline, so back-to-back publishes cannot hold the screen past [maxHoldMs].
     */
    fun hold() {
        generation++
        pending = 0
        settled = false
        settleTimer?.cancel()
        if (!holding) {
            holding = true
            maxTimer = scheduler.schedule(maxHoldMs) { end(Reason.TIMEOUT) }
        }
        val gen = generation
        settleTimer = scheduler.schedule(settleMs) {
            if (gen != generation || !holding) return@schedule
            settled = true
            releaseWhenReady()
        }
    }

    /**
     * New content that needs time to draw (a web page, a video) is starting. Returns a token
     * for [done], or null when nothing is held (then there is nothing to report).
     */
    fun waitFor(): Int? {
        if (!holding) return null
        pending++
        return generation
    }

    /** The content behind [token] has drawn its first frame, failed, or gone. Idempotent per token holder. */
    fun done(token: Int?) {
        if (token == null || !holding || token != generation) return
        if (pending > 0) pending--
        releaseWhenReady()
    }

    /** Lets the picture go now. */
    fun release() = end(Reason.RELEASED)

    private fun releaseWhenReady() {
        if (settled && pending == 0) end(Reason.READY)
    }

    private fun end(reason: Reason) {
        if (!holding) return
        holding = false
        generation++ // late done() calls from this hold are ignored
        pending = 0
        settled = false
        maxTimer?.cancel()
        maxTimer = null
        settleTimer?.cancel()
        settleTimer = null
        onRelease?.invoke(reason)
    }

    /** For tests. */
    internal val pendingCount: Int get() = pending

    companion object {
        const val MAX_HOLD_MS = 6_000L
        const val SETTLE_MS = 500L

        /** Extra time after a page reports loaded, for its first paint (API < 23 has no visual-state callback). */
        const val PAGE_PAINT_MS = 300L
        const val FADE_MS = 250L

        /** A publish whose layout did not appear within this long no longer asks for a hold. */
        const val REQUEST_TTL_MS = 10_000L
    }
}
