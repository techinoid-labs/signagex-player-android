package com.signagex.ai.ui.player

import java.util.Queue

/** Start one item at a playback boundary, skipping items removed or unavailable since enqueue. */
internal fun Queue<Pair<String, Int>>.startNextPlayable(start: (String, Int) -> Boolean): Boolean {
    while (true) {
        val (id, repeat) = poll() ?: return false
        if (start(id, repeat)) return true
    }
}
