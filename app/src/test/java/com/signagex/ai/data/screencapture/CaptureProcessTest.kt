package com.signagex.ai.data.screencapture

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*

class CaptureProcessTest {
    private class FakeProcess(private val code: Int?) : Process() {
        var destroyed = false
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int = error("Unbounded wait must not be used")
        override fun exitValue(): Int = code ?: throw IllegalThreadStateException()
        override fun destroy() { destroyed = true }
    }

    @Test fun `successful capture process exits and is cleaned up`() = runBlocking {
        val process = FakeProcess(0)
        assertEquals(0, CaptureProcess.run(process, 500))
        assertTrue(process.destroyed)
    }
    @Test fun `failed command preserves its exit status`() = runBlocking {
        val process = FakeProcess(1)
        assertEquals(1, CaptureProcess.run(process, 500))
        assertTrue(process.destroyed)
    }
    @Test fun `hung capture times out and destroys its process`() = runBlocking {
        val process = FakeProcess(null)
        try {
            CaptureProcess.run(process, 100)
            fail("Expected timeout")
        } catch (_: TimeoutCancellationException) { }
        assertTrue(process.destroyed)
    }
    @Test fun `stopping capture cancels a hung process`() = runBlocking {
        val process = FakeProcess(null)
        val job = launch { CaptureProcess.run(process, 10_000) }
        yield()
        job.cancelAndJoin()
        assertTrue(process.destroyed)
    }
}
