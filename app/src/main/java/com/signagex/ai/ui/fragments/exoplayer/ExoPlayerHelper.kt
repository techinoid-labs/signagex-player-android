package com.signagex.ai.ui.fragments.exoplayer

import android.media.MediaCodec
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import com.signagex.ai.data.diagnostics.CodecMemoryGuard
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager

/**
 * Turns a video playback error into a line the CMS Device Events tab can show to anyone:
 * what happened, in plain words, and what the screen does about it, then a short technical
 * detail for support. It used to send the decoder's raw text ("Unhandled error:
 * MediaCodecVideoRenderer error, index=0, format=Format(1, null, video/mp4 ...") as an Error,
 * even when the screen carried on normally.
 *
 * Errors right after this player restarted the video decoder service to free memory
 * (CodecMemoryGuard) are expected: the videos on screen lose their decoder. They are reported
 * once, as information, not as one error per video.
 */
object ExoPlayerHelper {
    private const val TAG = "ExoPlayerHelper"

    /** Errors this soon after a decoder service restart come from that restart. */
    private const val RESTART_GRACE_MS = 20_000L

    /** What a playback error means for the people looking at the CMS. */
    data class Reading(
        val what: String,
        val next: String,
        val level: LogLevel,
        val skipNow: Boolean,
        /** The decoder stopped: what a decoder service restart causes. */
        val decoderStopped: Boolean,
    )

    /**
     * Plain-language reading of an error. Pure (no Android types) so it can be tested.
     * [codecRecoverable] is set when the cause is a MediaCodec.CodecException.
     */
    internal fun read(
        errorCode: Int,
        message: String,
        initFailedWithDecoderInfo: Boolean,
        codecRecoverable: Boolean?,
    ): Reading {
        val exceedsCapabilities = message.contains("EXCEEDS_CAPABILITIES", ignoreCase = true) ||
            message.contains("exceeds capabilities", ignoreCase = true)
        return when {
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && codecRecoverable == true ->
                Reading("the screen's video decoder hiccuped while starting it.", "The player is retrying.",
                    LogLevel.INFO, skipNow = false, decoderStopped = true)
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && initFailedWithDecoderInfo ->
                Reading("this screen cannot play this video's format or resolution.",
                    "It was skipped. Re-export it as 1080p H.264 MP4 to play it here.",
                    LogLevel.ERROR, skipNow = true, decoderStopped = false)
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                Reading("the screen's video decoder could not start for it.", "It was skipped.",
                    LogLevel.ERROR, skipNow = true, decoderStopped = true)
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                Reading("the video could not be loaded over the network.",
                    "The player moves on and tries it again next time.",
                    LogLevel.WARNING, skipNow = false, decoderStopped = false)
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                Reading("the video file on the screen is damaged or incomplete.",
                    "It was skipped and will be downloaded again.",
                    LogLevel.ERROR, skipNow = true, decoderStopped = false)
            codecRecoverable == true ->
                Reading("the screen's video decoder hiccuped.", "The player is retrying.",
                    LogLevel.INFO, skipNow = false, decoderStopped = true)
            codecRecoverable == false ->
                Reading("the screen's video decoder stopped while playing it.", "It was skipped.",
                    LogLevel.ERROR, skipNow = true, decoderStopped = true)
            exceedsCapabilities ->
                Reading("the video's resolution or format is beyond what this screen can play.",
                    "It was skipped. Re-export it as 1080p H.264 MP4 to play it here.",
                    LogLevel.ERROR, skipNow = true, decoderStopped = false)
            errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                message.contains("MediaCodecVideoRenderer", ignoreCase = true) ||
                message.contains("MediaCodecAudioRenderer", ignoreCase = true) ->
                Reading("the screen's video decoder stopped while playing it.",
                    "The player moved on to the next item.",
                    LogLevel.WARNING, skipNow = false, decoderStopped = true)
            else ->
                Reading("the video could not be played.", "The player moved on to the next item.",
                    LogLevel.ERROR, skipNow = false, decoderStopped = false)
        }
    }

    /** "Details: …", short enough to read; the full text stays in the device log. */
    internal fun details(codeName: String, message: String): String {
        val firstPart = message.substringBefore(", format=").trim().take(120)
        return "Details: $codeName${if (firstPart.isNotEmpty()) " ($firstPart)" else ""}."
    }

    /**
     * Logs [error] for the CMS and says whether to skip the video at once (true) or let the
     * caller retry shortly (false). [videoName] names the video in the message when known.
     */
    fun handleExoError(
        error: PlaybackException,
        logManager: LogQueueManager,
        videoName: String? = null,
    ): Boolean {
        val message = error.message ?: ""
        val cause = error.cause
        val reading = read(
            errorCode = error.errorCode,
            message = message,
            initFailedWithDecoderInfo = cause is MediaCodecRenderer.DecoderInitializationException,
            codecRecoverable = (cause as? MediaCodec.CodecException)?.isRecoverable,
        )
        Log.e(TAG, "playback error ${error.errorCodeName}: $message", error)

        if (reading.decoderStopped && CodecMemoryGuard.restartedWithin(RESTART_GRACE_MS)) {
            if (CodecMemoryGuard.claimInterruptionReport()) {
                logManager.addLog(
                    "player_logs",
                    "Videos on screen restarted for a moment while the player freed memory. " +
                        "Nothing is wrong with them; playback carries on.",
                    LogLevel.INFO,
                    "",
                )
            }
            // The usual short retry: the service is back within a second or two. Skipping at
            // once would race through every video while it restarts.
            return false
        }

        val subject = videoName?.trim()?.takeIf { it.isNotEmpty() }?.let { "Video \"$it\"" } ?: "A video"
        logManager.addLog(
            "player_logs",
            "$subject could not be played: ${reading.what} ${reading.next} " +
                details(error.errorCodeName, message),
            reading.level,
            "",
        )
        return reading.skipNow
    }
}
