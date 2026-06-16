package com.signagex.ai.ui.fragments.exoplayer

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * SGX-040: ExoPlayer Pool — limits concurrent hardware MediaCodec instances.
 *
 * Problem: Each ExoPlayer allocates a hardware MediaCodec decoder. On a 4GB RK3588
 * device, 3+ simultaneous decoders cause 247% swap thrashing → OOM kill.
 *
 * Solution: Pool with max 2 concurrent instances. Excess requests are queued
 * and served when a player is released back to the pool.
 *
 * Usage:
 *   val player = ExoPlayerPool.acquire(context) // may return null if at capacity
 *   ExoPlayerPool.release(player)               // return to pool for reuse
 */
@UnstableApi
object ExoPlayerPool {
    private const val TAG = "ExoPlayerPool"

    // Max concurrent ExoPlayer instances with hardware decoders.
    // With 1080p resolution cap (SGX-043), 2 concurrent decoders fit within
    // 4GB RK3588 memory. The OOM was caused by 3+ players with 4K decode.
    // 2 at 1080p ≈ 50MB total vs 200MB+ for 2 at 4K.
    // Must be ≥ 2 so ad_slot videos can play while nested campaign videos play.
    private const val MAX_CONCURRENT_PLAYERS = 2

    // SGX-043: Cap video resolution to 1080p to prevent 4K decode allocation.
    // A single 4K MediaCodec decoder uses ~100MB+ on RK3588.
    private const val MAX_VIDEO_WIDTH = 1920
    private const val MAX_VIDEO_HEIGHT = 1080

    private var activeCount = 0
    private val activePlayers = mutableSetOf<ExoPlayer>()
    private val waitingCallbacks = ConcurrentLinkedQueue<(ExoPlayer) -> Unit>()

    /**
     * Acquire an ExoPlayer instance. Returns null if at capacity and no callback provided.
     * The player is already built but not prepared — caller must set media and call prepare().
     */
    @Synchronized
    fun acquire(context: Context): ExoPlayer? {
        if (activeCount >= MAX_CONCURRENT_PLAYERS) {
            Log.w(TAG, "At capacity ($activeCount/$MAX_CONCURRENT_PLAYERS) — cannot allocate new player")
            return null
        }

        return createPlayer(context)
    }

    /**
     * Acquire with a callback — if at capacity, the callback will be called when a slot opens.
     * Returns true if a player was immediately available, false if queued.
     */
    @Synchronized
    fun acquireAsync(context: Context, onPlayerReady: (ExoPlayer) -> Unit): Boolean {
        if (activeCount >= MAX_CONCURRENT_PLAYERS) {
            Log.i(TAG, "At capacity ($activeCount/$MAX_CONCURRENT_PLAYERS) — queuing request (${waitingCallbacks.size + 1} in queue)")
            waitingCallbacks.add { player ->
                onPlayerReady(player)
            }
            return false
        }

        val player = createPlayer(context)
        if (player != null) {
            onPlayerReady(player)
            return true
        }
        return false
    }

    /**
     * Release a player back to the pool. The player is fully released (not reused)
     * to free the hardware MediaCodec slot, then a new one is created for the next waiter.
     */
    @Synchronized
    fun release(player: ExoPlayer, context: Context? = null) {
        if (!activePlayers.remove(player)) {
            Log.w(TAG, "Attempted to release a player not tracked by the pool")
            return
        }

        try {
            player.removeListener(player as? androidx.media3.common.Player.Listener ?: return releaseCleanup(player, context))
        } catch (_: Exception) {
            // Listener might not be set
        }

        releaseCleanup(player, context)
    }

    private fun releaseCleanup(player: ExoPlayer, context: Context?) {
        try {
            player.clearVideoSurface()
            player.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing player: ${e.message}")
        }

        activeCount--
        Log.d(TAG, "Player released. Active: $activeCount/$MAX_CONCURRENT_PLAYERS, queued: ${waitingCallbacks.size}")

        // Serve waiting requests
        if (context != null && waitingCallbacks.isNotEmpty()) {
            val callback = waitingCallbacks.poll()
            if (callback != null) {
                val newPlayer = createPlayer(context)
                if (newPlayer != null) {
                    Log.i(TAG, "Serving queued request. Active: $activeCount/$MAX_CONCURRENT_PLAYERS")
                    callback(newPlayer)
                }
            }
        }
    }

    private fun createPlayer(context: Context): ExoPlayer? {
        return try {
            // SGX-040: Check memory before allocating a new decoder
            if (isMemoryCritical(context)) {
                Log.w(TAG, "Memory critically low — skipping ExoPlayer allocation")
                return null
            }

            val renderersFactory = DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                // SGX-042: Prefer software decoders when memory is tight.
                // Software decoders use less memory than hardware codecs but more CPU.
                .setExtensionRendererMode(
                    if (isMemoryTight(context))
                        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    else
                        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                )

            val player = ExoPlayer.Builder(context)
                .setRenderersFactory(renderersFactory)
                .build()

            // SGX-043: Cap video resolution to 1080p.
            // 4K videos (3840x2160) allocate ~100MB+ per hardware decoder.
            // Downscaling to 1080p cuts decoder memory by ~75%.
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setMaxVideoSize(MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT)
                .build()
            Log.d(TAG, "Video resolution capped to ${MAX_VIDEO_WIDTH}x${MAX_VIDEO_HEIGHT}")

            activeCount++
            activePlayers.add(player)
            Log.d(TAG, "Player created. Active: $activeCount/$MAX_CONCURRENT_PLAYERS")

            player
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create ExoPlayer: ${e.message}", e)
            null
        }
    }

    /**
     * SGX-042: Check if device memory is critically low (< 100MB available).
     * At this level, creating a new MediaCodec will almost certainly trigger OOM.
     */
    private fun isMemoryCritical(context: Context): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val availableMB = memInfo.availMem / (1024 * 1024)
        val isLow = availableMB < 100

        if (isLow) {
            Log.w(TAG, "Memory CRITICAL: ${availableMB}MB available (threshold: 100MB)")
        }

        return isLow
    }

    /**
     * SGX-042: Check if device memory is tight (< 250MB available).
     * At this level, prefer software decoders to reduce memory pressure.
     */
    private fun isMemoryTight(context: Context): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val availableMB = memInfo.availMem / (1024 * 1024)
        val isTight = availableMB < 250

        if (isTight) {
            Log.i(TAG, "Memory tight: ${availableMB}MB available — preferring software decoders")
        }

        return isTight
    }

    /**
     * Get current pool stats for logging.
     */
    @Synchronized
    fun getStats(): String {
        return "ExoPlayerPool: active=$activeCount/$MAX_CONCURRENT_PLAYERS, queued=${waitingCallbacks.size}"
    }

    /**
     * Force release all players (e.g., on activity destroy).
     */
    @Synchronized
    fun releaseAll() {
        activePlayers.forEach { player ->
            try {
                player.clearVideoSurface()
                player.release()
            } catch (e: Exception) {
                Log.e(TAG, "Error force-releasing player: ${e.message}")
            }
        }
        activePlayers.clear()
        activeCount = 0
        waitingCallbacks.clear()
        Log.d(TAG, "All players released and queue cleared")
    }
}
