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
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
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

@AndroidEntryPoint
class ExoPlayerFragment : BaseFragment(), Player.Listener {

    private lateinit var mExoPlayer: ExoPlayer
    // SGX-034: Guard against double release. Both onStop() and onDestroyView() call releasePlayer(),
    // so without this flag the player gets released twice per lifecycle (observed 58 releases for 22 videos).
    private var isReleased = false

    private var durationJob: Job? = null
    private lateinit var mPlayerView: PlayerView

    @UnstableApi
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.vlc_player_fragment, container, false)
        mPlayerView = view.findViewById(R.id.surface)

//        mPlayerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL

        val renderersFactory = DefaultRenderersFactory(requireContext())
            .setEnableDecoderFallback(true)

        mExoPlayer = ExoPlayer.Builder(requireContext())
            .setRenderersFactory(renderersFactory)
            .build()

        // SGX-043: Cap video resolution to 1080p to prevent 4K decode OOM.
        // A 4K hardware decoder allocates ~100MB+ on RK3588.
        // Downscaling to 1080p cuts decoder memory by ~75%.
        mExoPlayer.trackSelectionParameters = mExoPlayer.trackSelectionParameters
            .buildUpon()
            .setMaxVideoSize(MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT)
            .build()

        mPlayerView.player = mExoPlayer
        mPlayerView.useController = false


        return view
    }


    override fun onResume() {
        super.onResume()
        isReleased = false
        createPlayer()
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


    private fun createPlayer() {
        media?.let { mediaData ->
            val path = getFilePath(mediaData.mediaUrl, requireActivity())
            val mediaItem = MediaItem.fromUri(path)

            mExoPlayer.setMediaItem(mediaItem)
            mExoPlayer.addListener(this)

            mExoPlayer.prepare()
            mExoPlayer.play()

            mediaData.settings?.volume?.let { setVolumeForExoPlayer(it) }
        }
    }

    private fun releasePlayer() {
        if (isReleased) return
        isReleased = true

        Log.d(TAG, "Releasing player...")
        try {
            mExoPlayer.removeListener(this)
            mExoPlayer.clearVideoSurface()
            mExoPlayer.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing player: ${e.message}", e)
        }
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
        val clampedVolume = volumeLevel.coerceIn(0, 100)
        val normalizedVolume = clampedVolume / 100f

        mExoPlayer.volume = normalizedVolume
        mExoPlayer.volume = normalizedVolume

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
                mExoPlayer.seekTo(0)
            }
        }
    }


    companion object {
        private const val TAG = "ExoPlayerFragment"
        // SGX-043: Cap video resolution to prevent 4K decode OOM
        private const val MAX_VIDEO_WIDTH = 1920
        private const val MAX_VIDEO_HEIGHT = 1080
    }
}
