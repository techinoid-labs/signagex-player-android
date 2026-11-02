package com.signagex.ai.data.pop

/**
 * Remembers when the viewer last touched the screen (or activated an interactivity with a key),
 * so a finished play can say whether it was touched (`user_touched`).
 *
 * Fed from [com.signagex.ai.ui.player.PlayerActivity.dispatchTouchEvent], which sees every
 * gesture before the content does.
 */
object UserInteractionMonitor {
    @Volatile
    private var lastInteractionAtMs: Long = 0L

    fun onInteraction(nowMs: Long = System.currentTimeMillis()) {
        lastInteractionAtMs = nowMs
    }

    /** True when an interaction happened at or after [sinceMs] (wall clock). */
    fun interactedSince(sinceMs: Long): Boolean = lastInteractionAtMs >= sinceMs
}
