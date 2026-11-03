package com.signagex.ai.ui.player

import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.*
import org.junit.Test

class OnDemandQueueTest {
    @Test fun queuedItemsStartAtSuccessiveBoundaries() {
        val queue = ConcurrentLinkedQueue(listOf("removed" to 1, "first" to 2, "second" to 3))
        val played = mutableListOf<Pair<String, Int>>()
        val start = { id: String, repeat: Int -> id != "removed" && played.add(id to repeat) }
        assertTrue(queue.startNextPlayable(start))
        assertEquals(listOf("first" to 2), played)
        assertTrue(queue.startNextPlayable(start))
        assertEquals(listOf("first" to 2, "second" to 3), played)
        assertFalse(queue.startNextPlayable(start))
    }
}
