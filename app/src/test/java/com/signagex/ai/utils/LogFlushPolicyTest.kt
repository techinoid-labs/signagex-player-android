package com.signagex.ai.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C3: data saving batches player_logs every 15 min; offline they wait; at most 300 kept. */
class LogFlushPolicyTest {

    private val interval = 15 * 60_000L

    @Test
    fun `normal mode sends every tick while connected`() {
        assertTrue(LogFlushPolicy.shouldFlush(connected = true, dataSaving = false, msSinceLastFlush = 10_000L, intervalMs = interval))
    }

    @Test
    fun `data saving holds lines until 15 minutes passed`() {
        assertFalse(LogFlushPolicy.shouldFlush(true, true, interval - 1, interval))
        assertTrue(LogFlushPolicy.shouldFlush(true, true, interval, interval))
    }

    @Test
    fun `turning data saving off flushes at the next tick`() {
        assertTrue(LogFlushPolicy.shouldFlush(true, false, 1_000L, interval))
    }

    @Test
    fun `offline lines are kept for the next flush`() {
        assertFalse(LogFlushPolicy.shouldFlush(false, false, interval * 4, interval))
        assertFalse(LogFlushPolicy.shouldFlush(false, true, interval * 4, interval))
    }
}
