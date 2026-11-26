package com.signagex.ai.data.webapp

/**
 * Decides when a loaded web page has frozen: it stops answering, or answers but its animation
 * frame counter stops while it is visible. A page that is still but healthy (a menu board)
 * keeps counting frames, so it is never treated as frozen.
 *
 * Port of the Linux player's `WebStallPolicy` (lib/utils/web_stall_policy.dart), same steps
 * and timings: first a reload; frozen again soon after, the player restarts; a reboot only
 * follows a restart that did not help, at most once every few hours, so a page that always
 * freezes can never put a screen into a reboot loop.
 *
 * Pure logic (times in epoch ms) so it can be unit-tested without a WebView.
 */
class WebStallPolicy(
    private val deadlineMs: Long = 45_000L,
    private val reloadWindowMs: Long = 10 * 60_000L,
    private val restartWindowMs: Long = 30 * 60_000L,
    private val rebootSpacingMs: Long = 6 * 60 * 60_000L,
) {
    enum class Action { NONE, RELOAD, RESTART_PLAYER, REBOOT }

    private var frames: String? = null
    private var lastProgress: Long? = null
    private var lastReload: Long? = null

    /** True after a reload until the page is seen moving again. */
    var recovering = false
        private set

    /** A new page started loading, or the page was hidden: give it a fresh deadline. */
    fun reset(now: Long) {
        frames = null
        lastProgress = now
    }

    /**
     * One probe. [frames] is the page's frame counter, or null when it did not answer in time.
     * [lastRestart] / [lastReboot] are when this player last restarted or rebooted for a
     * frozen page (kept across restarts).
     */
    fun sample(
        now: Long,
        frames: String?,
        visible: Boolean = true,
        lastRestart: Long? = null,
        lastReboot: Long? = null,
    ): Action {
        val progress = lastProgress ?: now.also { lastProgress = it }
        if (frames != null && (!visible || frames != this.frames)) {
            // A hidden page may stop drawing; a counting one is alive.
            this.frames = frames
            lastProgress = now
            recovering = false
            return Action.NONE
        }
        if (now - progress < deadlineMs) return Action.NONE

        // Frozen. Space out further attempts by another deadline.
        lastProgress = now
        val reloadedRecently = lastReload?.let { now - it < reloadWindowMs } == true
        if (!reloadedRecently) {
            lastReload = now
            recovering = true
            return Action.RELOAD
        }
        val restartedRecently = lastRestart?.let { now - it < restartWindowMs } == true
        if (!restartedRecently) return Action.RESTART_PLAYER
        val rebootAllowed = lastReboot == null || now - lastReboot >= rebootSpacingMs
        if (rebootAllowed) return Action.REBOOT
        // Out of heavier options for now: keep reloading.
        lastReload = now
        recovering = true
        return Action.RELOAD
    }

    companion object {
        /** Starts a requestAnimationFrame counter once, then returns "<frames>|<visibility>". */
        const val FRAME_PROBE =
            "(function(){var w=window;if(!w.__sgxFrames){w.__sgxFrames=1;" +
                "var t=function(){w.__sgxFrames++;w.requestAnimationFrame(t);};" +
                "w.requestAnimationFrame(t);}return w.__sgxFrames+'|'+document.visibilityState;})()"
    }
}
