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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.signagex.ai.R
import com.signagex.ai.data.AnimUtils.applyTransition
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

    /**
     * Signage video pauses (and goes quiet) while a kiosk campaign covers the screen, and carries
     * on where it was when the kiosk leaves.
     */
    private val kioskListener: (Boolean) -> Unit = { covering ->
        if (::mExoPlayer.isInitialized && !isReleased) {
            if (covering) mExoPlayer.pause() else mExoPlayer.play()
        }
    }

    @UnstableApi
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.vlc_player_fragment, container, false)
        mPlayerView = view.findViewById(R.id.surface)
        // A publish is holding the last picture on screen: it waits for this video's first frame.
        handoverToken = com.signagex.ai.ui.player.ScreenHandoverOverlay.waitFor()

        // SGX-053: set here, not from applyDefaultSettings() — that method is never called
        // from anywhere, which is also why the CMS `ratio` setting has never reached video.
        applyVideoFit(media?.settings?.ratio)

        val renderersFactory = SafeVideoMode.apply(DefaultRenderersFactory(requireContext()))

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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Images animated in with their transition but videos never did: the only
        // call was in applyDefaultSettings(), which nothing invokes. The surface is
        // a TextureView, so fades and slides render on video too.
        applyTransition(view, media?.settings?.transition)
    }


    override fun onResume() {
        super.onResume()
        isReleased = false
        createPlayer()
        com.signagex.ai.data.kiosk.KioskCoverage.addListener(kioskListener)
    }

    override fun onStop() {
        super.onStop()
        com.signagex.ai.data.kiosk.KioskCoverage.removeListener(kioskListener)
        releasePlayer()
        cancelDuration()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handoverDone()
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
            // Under a kiosk campaign it waits, ready, until the kiosk leaves.
            if (!com.signagex.ai.data.kiosk.KioskCoverage.covering) mExoPlayer.play()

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

    /** Set while a publish holds the last picture until this video has drawn (ScreenHandover). */
    private var handoverToken: Int? = null

    private fun handoverDone() {
        val token = handoverToken ?: return
        handoverToken = null
        com.signagex.ai.ui.player.ScreenHandoverOverlay.done(token)
    }

    override fun onRenderedFirstFrame() = handoverDone()

    override fun onPlayerError(error: PlaybackException) {
        handoverDone()
        val shouldSkipImmediately = handleExoError(error, logManager, readableFileName(media?.mediaUrl))
        discardUnusableLocalFile(error)

        if (shouldSkipImmediately) {
            // SGX-052: this used to claim "exceeds device capabilities" for every skip,
            // including source and parse errors — which sent debugging down the wrong path
            // entirely on the truncated-download bug. Report what actually happened.
            Log.w(TAG, "Skipping immediately: ${error.errorCodeName} (${error.message})")
            reportMediaFailed("video_error: ${error.errorCodeName}")
        } else {
            Handler(Looper.getMainLooper()).postDelayed({
                if (isAdded) reportMediaFailed("video_error: ${error.errorCodeName}")
            }, 3000)
        }
    }

    /**
     * SGX-052: Deletes a local media file that cannot be parsed, so the next campaign sync
     * fetches it again.
     *
     * This is the recovery half of the truncated-download fix. The .part scheme in
     * DownloadManagerHelper stops new partial files from ever reaching a player, but players
     * already in the field hold truncated files at their final path — and every filesystem
     * check treats a non-empty file as complete, so nothing would re-fetch them. Without this
     * the affected zone stays black until someone clears app data by hand.
     *
     * Deliberately limited to container/parse and missing-file errors. A codec-capability
     * error means the file is fine and the hardware is not; deleting it would cause an endless
     * re-download of a video this device can never play.
     */
    /**
     * The video's file name for a log line people read: the last path part, decoded, without
     * the id prefixes storage adds ("<uuid>-<uuid>-sample.mp4" -> "sample.mp4"). Null when
     * nothing readable is left.
     */
    private fun readableFileName(url: String?): String? {
        val last = url?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: return null
        val decoded = runCatching { java.net.URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
        val uuid = Regex("^(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}-?)+")
        return decoded.replace(uuid, "").trim().takeIf { it.isNotEmpty() }
    }

    private fun discardUnusableLocalFile(error: PlaybackException) {
        val isFileUnusable = when (error.errorCode) {
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            -> true

            else -> false
        }
        if (!isFileUnusable) return

        val url = media?.mediaUrl ?: return

        // One attempt per process: if the re-downloaded copy is malformed on the server too,
        // this must not turn into a delete/download loop.
        if (!discardedUrls.add(url)) {
            Log.w(TAG, "Already discarded once this session, leaving it alone: $url")
            return
        }

        try {
            val file = java.io.File(getFilePath(url, requireContext()))
            if (file.exists()) {
                val size = file.length()
                if (file.delete()) {
                    Log.w(
                        TAG,
                        "Deleted unusable media file (${error.errorCodeName}, $size bytes): " +
                            "${file.name} — it will be re-downloaded on the next sync",
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not delete unusable media file", e)
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        // Audio-only items never render a video frame: ready (or ended) is as drawn as they get.
        if (state == Player.STATE_ENDED || (state == Player.STATE_READY && !hasVideoTrack())) handoverDone()
        onExoPlayerStateChanged(state)
    }

    private fun hasVideoTrack(): Boolean = try {
        mExoPlayer.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)
    } catch (e: Exception) {
        false
    }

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
        applyVideoFit(media?.settings?.ratio)
        // setMediaRatio used to run here too and gave the video view a fixed
        // 1920x1080 px size for any stored ratio value (stretch_to_fill_region
        // included), whatever the zone's size: in a smaller zone only the
        // top-left of an oversized video showed. The view fills its zone and
        // applyVideoFit decides how the frame fills the view.
    }

    /**
     * SGX-056: how the video fills its zone.
     *
     * The default is RESIZE_MODE_FILL — stretch to the zone box — for the same reason as
     * ImageFragment.scaleTypeFor: the CMS preview renders video as
     * `<video className="w-full h-full object-fill">` (signageX-frontend,
     * RegionPreviewPlayer.tsx), so FILL is the picture the designer approved. FIT (the
     * PlayerView default) letterboxes, and RESIZE_MODE_ZOOM (SGX-053) crops the frame.
     *
     * Mirrors ImageFragment.scaleTypeFor: an explicit CMS ratio still wins.
     */
    @UnstableApi
    private fun applyVideoFit(ratio: String?) {
        // Every video fills its zone: the content's owner matches it to the zone,
        // and a mismatch must never leave bars. The CMS no longer offers a ratio;
        // older stored "keep aspect ratio" / "fit" values (which letterboxed) are
        // treated as stretch. Crop values still crop, which fills the zone too.
        mPlayerView.resizeMode = when (ratio) {
            "fill_region", "crop_to_fill_region", "zoom_to_fill" ->
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM

            // stretch, the old fit values, and everything unset
            else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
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

        /**
         * SGX-052: URLs whose local file this process has already thrown away, so a file that
         * is malformed at the source cannot drive a delete/re-download loop. Static because a
         * fragment instance is recreated for every media item.
         */
        private val discardedUrls = java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        )
    }
}
