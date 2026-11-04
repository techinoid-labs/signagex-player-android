package com.signagex.ai.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecMemoryGuardTest {
    @Test
    fun `marks a restart pending only when free memory is low`() {
        assertFalse(CodecMemoryGuard.check(availableKb = 2_000_000))
        assertFalse(CodecMemoryGuard.check(availableKb = null))
        assertTrue(CodecMemoryGuard.check(availableKb = CodecMemoryGuard.LOW_MEMORY_KB - 1))
        // Off-device (no su): the restart cannot run, and the pending flag is cleared.
        CodecMemoryGuard.restartIfPending()
        assertFalse(CodecMemoryGuard.restartPending)
    }
}
