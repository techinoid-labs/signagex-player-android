package com.signagex.ai.data.diagnostics

import android.util.Log
import com.signagex.ai.data.ShellExecutor
import java.io.File

/**
 * Safety net for vendor video-decoder memory leaks.
 *
 * On the RK3588 boxes the Codec2 HAL (`android.hardware.media.c2@1.1-service`) keeps the
 * dma-buf frame buffers of every hardware decoder the player opens and closes — ~1.8 MB per
 * 720p frame, thousands of them, ~2 GB an hour with multi-video campaigns. The memory is held
 * by that vendor service, not by this app, so it is not freed when the app dies; the device
 * runs out of RAM and the low-memory killer keeps killing the player.
 *
 * When free memory falls below [LOW_MEMORY_KB] the guard marks a restart as pending; the
 * player then restarts that service (root only) at the next item change, which releases the
 * leaked buffers at once — init restarts the service by itself. Without root nothing happens.
 */
object CodecMemoryGuard {
    private const val TAG = "CodecMemoryGuard"
    const val LOW_MEMORY_KB = 600_000L

    /** The vendor Codec2 / OMX media services; init restarts them when killed. */
    private const val RESTART_COMMAND =
        "for p in \$(pidof android.hardware.media.c2@1.0-service android.hardware.media.c2@1.1-service " +
            "android.hardware.media.c2@1.2-service vendor.media.c2@1.0-service 2>/dev/null); do kill \$p; done"

    @Volatile var restartPending = false
        private set

    /** /proc/meminfo MemAvailable in kB, or null when unreadable. */
    fun memAvailableKb(): Long? = try {
        File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
        }
    } catch (e: Exception) {
        null
    }

    /** Periodic check; marks a restart as pending when memory is low. */
    fun check(availableKb: Long? = memAvailableKb()): Boolean {
        if (availableKb != null && availableKb < LOW_MEMORY_KB && !restartPending) {
            Log.w(TAG, "low memory (${availableKb / 1024} MB available) — decoder service restart pending")
            restartPending = true
        }
        return restartPending
    }

    /**
     * Restarts the decoder service if a restart is pending. Blocking (runs su) — call off the
     * main thread, at a content boundary. Returns the MB freed, or null when nothing ran.
     */
    fun restartIfPending(): Long? {
        if (!restartPending) return null
        restartPending = false
        val before = memAvailableKb() ?: 0
        if (!ShellExecutor.run(RESTART_COMMAND)) {
            Log.w(TAG, "decoder service restart unavailable (no root)")
            return null
        }
        Thread.sleep(1_000)
        val freedMb = ((memAvailableKb() ?: before) - before) / 1024
        Log.i(TAG, "restarted the video decoder service, freed ~$freedMb MB")
        return freedMb
    }
}
