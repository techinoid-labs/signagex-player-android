package com.signagex.ai.data.screencapture

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Polling works on API 21; Process.waitFor(timeout, unit) needs newer Android APIs. */
internal object CaptureProcess {
    suspend fun run(process: Process, timeoutMillis: Long): Int {
        // Drain output so a verbose su implementation cannot fill its pipe and stall.
        val readers = listOf(process.inputStream, process.errorStream).map { stream ->
            Thread {
                try { stream.use { it.copyTo(object : java.io.OutputStream() { override fun write(b: Int) {}
                    override fun write(b: ByteArray, off: Int, len: Int) {} }) } }
                catch (_: java.io.IOException) { }
            }.apply { isDaemon = true; start() }
        }
        try {
            process.outputStream.close()
            return withTimeout(timeoutMillis) {
                var exit: Int? = null
                while (exit == null) {
                    exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                    if (exit == null) delay(50)
                }
                exit
            }
        } finally {
            process.destroy()
            try { process.inputStream.close() } catch (_: Exception) { }
            try { process.errorStream.close() } catch (_: Exception) { }
            readers.forEach { it.interrupt() }
        }
    }
}
