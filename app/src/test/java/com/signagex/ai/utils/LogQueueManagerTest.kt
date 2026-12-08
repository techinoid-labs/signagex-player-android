package com.signagex.ai.utils

import org.junit.Assert.*
import org.junit.Test

class LogQueueManagerTest {
    @Test fun `offline backlog is bounded and oldest logs are discarded`() {
        val queue = LogQueueManager()
        repeat(1000) { queue.addLog("player_logs", "event-$it", LogLevel.INFO, "test") }
        val logs = queue.retrieveLogs()
        // December contract C3: at most 300 lines are kept (was 200).
        assertEquals(300, logs.size)
        assertEquals("event-700", logs.first().log)
        assertTrue(queue.retrieveLogs().isEmpty())
    }
    @Test fun `individual messages and metadata are bounded`() {
        val queue = LogQueueManager(); val large = "x".repeat(10000)
        queue.addLog(large, large, LogLevel.ERROR, large)
        val event = queue.retrieveLogs().single()
        assertEquals(2048, event.log.length)
        assertEquals(128, event.name.length)
        assertEquals(128, event.action.length)
    }
}
