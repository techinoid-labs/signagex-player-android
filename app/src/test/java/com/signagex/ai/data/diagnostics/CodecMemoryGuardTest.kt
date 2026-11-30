package com.signagex.ai.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CodecMemoryGuardTest {
    private val low = CodecMemoryGuard.LOW_MEMORY_KB - 1

    @Before
    fun fresh() = CodecMemoryGuard.reset()

    @Test
    fun `marks a restart pending only when free memory is low`() {
        assertFalse(CodecMemoryGuard.check(availableKb = 2_000_000))
        assertFalse(CodecMemoryGuard.check(availableKb = null))
        assertTrue(CodecMemoryGuard.check(availableKb = low))
        // Off-device (no su): the restart cannot run, and the pending flag is cleared.
        CodecMemoryGuard.restartIfPending()
        assertFalse(CodecMemoryGuard.restartPending)
    }

    @Test
    fun `without root it is not asked for again, so a low-memory screen is not redrawn over and over`() {
        assertTrue(CodecMemoryGuard.check(availableKb = low))
        CodecMemoryGuard.restartIfPending() // fails off-device: no su
        assertTrue(CodecMemoryGuard.restartUnavailable)
        val later = System.currentTimeMillis() + CodecMemoryGuard.MIN_RESTART_INTERVAL_MS * 2
        assertFalse(CodecMemoryGuard.check(availableKb = low, nowMs = later))
    }

    @Test
    fun `the interruption a restart causes is reported once, and only right after it`() {
        assertFalse(CodecMemoryGuard.restartedWithin(20_000))
        CodecMemoryGuard.runAsRoot = { true }
        CodecMemoryGuard.check(availableKb = low)
        CodecMemoryGuard.restartIfPending()
        assertTrue(CodecMemoryGuard.restartedWithin(20_000))
        assertTrue(CodecMemoryGuard.claimInterruptionReport())
        assertFalse(CodecMemoryGuard.claimInterruptionReport())
        assertFalse(CodecMemoryGuard.restartedWithin(20_000, nowMs = System.currentTimeMillis() + 60_000))
    }

    @Test
    fun `at most one restart per interval, even when memory stays low`() {
        CodecMemoryGuard.runAsRoot = { true }
        assertTrue(CodecMemoryGuard.check(availableKb = low))
        val restartedAt = System.currentTimeMillis()
        CodecMemoryGuard.restartIfPending()
        assertFalse(CodecMemoryGuard.restartUnavailable)

        assertFalse(CodecMemoryGuard.check(availableKb = low, nowMs = restartedAt + 60_000))
        assertTrue(
            CodecMemoryGuard.check(
                availableKb = low,
                nowMs = restartedAt + CodecMemoryGuard.MIN_RESTART_INTERVAL_MS + 1_000,
            ),
        )
    }
}
