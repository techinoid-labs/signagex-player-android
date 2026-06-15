package com.signagex.ai.ui.fragments.exoplayer

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.signagex.ai.R
import com.signagex.ai.data.AnimUtils.applyTransition
import com.signagex.ai.data.MediaUtils.setMediaRatio
import com.signagex.ai.domain.DefaultSettings
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.ui.fragments.exoplayer.ExoPlayerHelper.handleExoError
import com.signagex.ai.utils.FileUtils.getFilePath
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job

/**
 * SGX-040: ExoPlayerFragment now uses ExoPlayerPool to limit concurrent
 * hardware MediaCodec instances. If the pool is at capacity, the fragment
 * waits for a slot to open (shows nothing until a player is available).
 */
@AndroidEntryPoint
class ExoPlayerFragment : BaseFragment(), Player.Listener {

    private var mExoPlayer: ExoPlayer? = null
    // SGX-034: Guard against double release
    private var isReleased = false
    private var isWaitingForPlayer = false

    private var durationJob: Job? = null
    private lateinit var mPlayerView: PlayerView

    @UnstableApi
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.vlc_player_fragment, container, false)
        mPlayerView = view.findViewById(R.id.surface)
        mPlayerView.useController = false

        return view
    }


    @UnstableApi
    override fun onResume() {
        super.onResume()
        isReleased = false
        acquirePlayerAndPlay()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
        cancelDuration()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        releasePlayer()
        Log.d(TAG, "onDestroyView")
    }

    @UnstableApi
    private fun acquirePlayerAndPlay() {
        if (mExoPlayer != null) {
            // Already have a player — just restart playback
            createPlayer()
            return
        }

        val context = context ?: return

        // SGX-040: Try to acquire from pool
        val player = ExoPlayerPool.acquire(context)
        if (player != null) {
            mExoPlayer = player
            mPlayerView.player = player
            Log.d(TAG, "Player acquired from pool. ${ExoPlayerPool.getStats()}")
            createPlayer()
        } else {
            // Pool at capacity — queue and wait
            isWaitingForPlayer = true
            Log.i(TAG, "Pool at capacity — queuing. ${ExoPlayerPool.getStats()}")

            ExoPlayerPool.acquireAsync(context) { newPlayer ->
                Handler(Looper.getMainLooper()).post {
                    if (isAdded && !isReleased) {
                        mExoPlayer = newPlayer
                        mPlayerView.player = newPlayer
                        isWaitingForPlayer = false
                        Log.d(TAG, "Player received from queue. ${ExoPlayerPool.getStats()}")
                        createPlayer()
                    } else {
                        // Fragment was destroyed while waiting — release immediately
                        Log.w(TAG, "Fragment destroyed while waiting for player — releasing back to pool")
                        ExoPlayerPool.release(newPlayer, context)
                    }
                }
            }
        }
    }


    private fun createPlayer() {
        val player = mExoPlayer ?: return

        media?.let { mediaData ->
            val path = getFilePath(mediaData.mediaUrl, requireActivity())
            val mediaItem = MediaItem.fromUri(path)

            player.setMediaItem(mediaItem)
            player.addListener(this)

            player.prepare()
            player.play()

            mediaData.settings?.volume?.let { setVolumeForExoPlayer(it) }
        }
    }

    @UnstableApi
    private fun releasePlayer() {
        if (isReleased) return
        isReleased = true

        val player = mExoPlayer ?: return

        Log.d(TAG, "Releasing player...")
        try {
            player.removeListener(this)
            // SGX-040: Return to pool instead of direct release
            ExoPlayerPool.release(player, context)
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing player: ${e.message}", e)
        }
        mExoPlayer = null
        mPlayerView.player = null
    }

    override fun onPlayerError(error: PlaybackException) {
        val shouldSkipImmediately = handleExoError(error, logManager)

        if (shouldSkipImmediately) {
            Log.w(TAG, "Video exceeds device capabilities, skipping immediately")
            playNextMedia()
        } else {
            Handler(Looper.getMainLooper()).postDelayed({
                playNextMedia()
            }, 3000)
        }
    }

    override fun onPlaybackStateChanged(state: Int) = onExoPlayerStateChanged(state)

    private fun setVolumeForExoPlayer(volumeLevel: Int) {
        val player = mExoPlayer ?: return
        val clampedVolume = volumeLevel.coerceIn(0, 100)
        val normalizedVolume = clampedVolume / 100f

        player.volume = normalizedVolume

        Log.d(TAG, "Volume set to: $clampedVolume%")
    }


    private fun applyDefaultSettings(settings: DefaultSettings) {
        applyTransition(requireView(), settings.transition)
        Log.d(TAG, "transition ${settings.transition}")

        setVolumeForExoPlayer(settings.volume.toInt())
        setMediaRatio(mPlayerView, media?.settings?.ratio)
    }


    private fun cancelDuration() {
        durationJob?.cancel()
    }

    private fun onExoPlayerStateChanged(state: Int) {
        when (state) {
            Player.STATE_IDLE -> Log.d(TAG, "Player is idle.")
            Player.STATE_READY -> Log.d(TAG, "Player is ready.")
            Player.STATE_BUFFERING -> Log.d(TAG, "Player is buffering.")
            Player.STATE_ENDED -> {
                Log.d(TAG, "video end reached !!!")
                mExoPlayer?.seekTo(0)
            }
        }
    }


    companion object {
        private const val TAG = "ExoPlayerFragment"
    }
}
