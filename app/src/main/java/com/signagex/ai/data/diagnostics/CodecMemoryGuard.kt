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
 * player then restarts that service (root only) at the next campaign change, which releases
 * the leaked buffers at once — init restarts the service by itself. Without root nothing
 * happens. A screen with one campaign never changes campaign, so the player makes a change
 * for it (PlayerViewModel); the check also runs before every campaign is shown, so a player
 * just killed for memory frees the buffers its dead decoders left before drawing again.
 */
object CodecMemoryGuard {
    private const val TAG = "CodecMemoryGuard"
    const val LOW_MEMORY_KB = 600_000L

    /** The vendor Codec2 / OMX media services; init restarts them when killed. */
    private const val RESTART_COMMAND =
        "for p in \$(pidof android.hardware.media.c2@1.0-service android.hardware.media.c2@1.1-service " +
            "android.hardware.media.c2@1.2-service vendor.media.c2@1.0-service 2>/dev/null); do kill \$p; done"

    /** At most one restart per this long: when a restart frees nothing, it must not repeat. */
    const val MIN_RESTART_INTERVAL_MS = 5 * 60_000L

    /** Below this, the restart is worth cutting the current campaign short for. */
    const val CRITICAL_MEMORY_KB = 400_000L

    @Volatile var restartPending = false
        private set

    /** No root: the restart can never run, so it is not asked for again. */
    @Volatile var restartUnavailable = false
        private set

    @Volatile private var lastRestartAtMs = 0L

    /** When the decoder service was last restarted (0 = never), and whether that was reported. */
    @Volatile private var restartedAtMs = 0L
    @Volatile private var interruptionReported = true

    /**
     * True for a short while after this player restarted the decoder service. Videos playing
     * at that moment lose their decoder and fail: an expected, harmless interruption, not a
     * fault in the video or the screen.
     */
    fun restartedWithin(windowMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
        restartedAtMs > 0 && nowMs - restartedAtMs in 0..windowMs

    /** True once per restart: so the interruption is reported once, not once per video. */
    @Synchronized
    fun claimInterruptionReport(): Boolean {
        if (interruptionReported) return false
        interruptionReported = true
        return true
    }

    /** Runs the restart as root; replaced in tests. */
    internal var runAsRoot: (String) -> Boolean = ShellExecutor::run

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
    fun check(
        availableKb: Long? = memAvailableKb(),
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (availableKb != null && availableKb < LOW_MEMORY_KB && !restartPending &&
            !restartUnavailable && nowMs - lastRestartAtMs >= MIN_RESTART_INTERVAL_MS
        ) {
            Log.w(TAG, "low memory (${availableKb / 1024} MB available) — decoder service restart pending")
            restartPending = true
        }
        return restartPending
    }

    /** For tests: back to a fresh start. */
    internal fun reset() {
        restartPending = false
        restartUnavailable = false
        lastRestartAtMs = 0L
        restartedAtMs = 0L
        interruptionReported = true
        runAsRoot = ShellExecutor::run
    }

    /**
     * Restarts the decoder service if a restart is pending. Blocking (runs su) — call off the
     * main thread, at a content boundary. Returns the MB freed, or null when nothing ran.
     */
    fun restartIfPending(): Long? {
        if (!restartPending) return null
        restartPending = false
        lastRestartAtMs = System.currentTimeMillis()
        val before = memAvailableKb() ?: 0
        if (!runAsRoot(RESTART_COMMAND)) {
            Log.w(TAG, "decoder service restart unavailable (no root)")
            restartUnavailable = true
            return null
        }
        restartedAtMs = System.currentTimeMillis()
        interruptionReported = false
        Thread.sleep(1_000)
        val freedMb = ((memAvailableKb() ?: before) - before) / 1024
        Log.i(TAG, "restarted the video decoder service, freed ~$freedMb MB")
        return freedMb
    }
}
