package com.signagex.ai.ui.fragments.exoplayer

import android.media.MediaCodec
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager

object ExoPlayerHelper {
    private const val TAG = "ExoPlayerHelper"

    fun handleExoError(error: PlaybackException, logManager: LogQueueManager): Boolean {
        val errorCode = error.errorCode
        val errorMessage = error.message ?: "Unknown error"
        var shouldSkipImmediately = false
        
        when {
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> {
                val cause = error.cause
                when {
                    cause is MediaCodecRenderer.DecoderInitializationException -> {
                        val decoderName = cause.codecInfo?.name ?: "unknown"
                        val mimeType = cause.mimeType ?: "unknown"
                        val logMessage = "Decoder init failed: $decoderName, Format: $mimeType. " +
                                "Video resolution may exceed device capabilities."
                        Log.e(TAG, logMessage)
                        Log.e(TAG, "DecoderInitializationException details: ${cause.diagnosticInfo}")
                        logManager.addLog("player_logs", logMessage, LogLevel.ERROR, "")
                        shouldSkipImmediately = true
                    }
                    cause is MediaCodec.CodecException -> {
                        Log.e(TAG, "CodecException: ${cause.diagnosticInfo}")
                        val logMessage = if (cause.isRecoverable) {
                            Log.w(TAG, "Recoverable codec error, retrying...")
                            "Recoverable codec error, retrying..."
                        } else {
                            Log.e(TAG, "Non-recoverable codec error.")
                            "Non-recoverable codec error: ${cause.diagnosticInfo}"
                        }
                        logManager.addLog("player_logs", logMessage, if (cause.isRecoverable) LogLevel.INFO else LogLevel.ERROR, "")
                        if (!cause.isRecoverable) {
                            shouldSkipImmediately = true
                        }
                    }
                    else -> {
                        val logMessage = "Decoder initialization failed: $errorMessage"
                        Log.e(TAG, logMessage)
                        logManager.addLog("player_logs", logMessage, LogLevel.ERROR, "")
                        shouldSkipImmediately = true
                    }
                }
            }
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> {
                val logMessage = "Network connection failed: $errorMessage"
                Log.e(TAG, logMessage)
                logManager.addLog("player_logs", logMessage, LogLevel.ERROR, "")
            }
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> {
                val logMessage = "Malformed media file: $errorMessage"
                Log.e(TAG, logMessage)
                logManager.addLog("player_logs", logMessage, LogLevel.ERROR, "")
                shouldSkipImmediately = true
            }
            else -> {
                val cause = error.cause
                when (cause) {
                    is MediaCodec.CodecException -> {
                        Log.e(TAG, "CodecException: ${cause.diagnosticInfo}")
                        val logMessage = if (cause.isRecoverable) {
                            Log.w(TAG, "Recoverable codec error, retrying...")
                            "Recoverable codec error, retrying..."
                        } else {
                            Log.e(TAG, "Non-recoverable codec error.")
                            "Non-recoverable codec error: ${cause.diagnosticInfo}"
                        }
                        logManager.addLog("player_logs", logMessage, if (cause.isRecoverable) LogLevel.INFO else LogLevel.ERROR, "")
                        if (!cause.isRecoverable) {
                            shouldSkipImmediately = true
                        }
                    }
                    else -> {
                        if (errorMessage.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
                            errorMessage.contains("exceeds capabilities", ignoreCase = true) ||
                            errorMessage.contains("format_supported=NO_EXCEEDS_CAPABILITIES", ignoreCase = true)) {
                            val logMessage = "Video exceeds device capabilities: $errorMessage"
                            Log.e(TAG, logMessage)
                            logManager.addLog("player_logs", logMessage, LogLevel.ERROR, "")
                            shouldSkipImmediately = true
                        } else {
                            Log.e(TAG, "Unhandled error: $errorMessage")
                            logManager.addLog("player_logs", "Unhandled error: $errorMessage", LogLevel.ERROR, "")
                        }
                    }
                }
            }
        }
        
        return shouldSkipImmediately
    }
}
