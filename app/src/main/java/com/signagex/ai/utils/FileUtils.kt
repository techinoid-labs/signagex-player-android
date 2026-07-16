package com.signagex.ai.utils

import android.content.Context
import android.net.Uri
import android.os.Environment.DIRECTORY_DOWNLOADS
import java.io.File
import java.security.MessageDigest

object FileUtils {
    private const val TAG = "FileUtils"

    /**
     * Maximum filename length allowed. Android filesystems (ext4/f2fs) support 255 bytes,
     * but we use 150 as a safe margin to account for directory path length and multi-byte chars.
     */
    private const val MAX_FILENAME_LENGTH = 150

    fun getFileNameFromUrl(url: String): String {
        val uri = Uri.parse(url)
        val pathSegments = uri.pathSegments
        
        val rawName = when {
            url.contains("/web-app-instance-offline/") -> {
                val instanceIndex = pathSegments.indexOf("web-app-instance-offline")
                if (instanceIndex >= 0 && instanceIndex + 1 < pathSegments.size) {
                    val instanceId = pathSegments[instanceIndex + 1]
                    // SGX-038: Handle both base URL and /download suffix.
                    // URL formats:
                    //   .../web-app-instance-offline/{id}           → {id}.html
                    //   .../web-app-instance-offline/{id}/download  → {id}.html
                    // Previously, the /download suffix caused "download" to be
                    // treated as the instance ID, breaking file lookup.
                    if (instanceId == "download") {
                        // Edge case: shouldn't happen with proper URLs
                        uri.lastPathSegment ?: "web_app_${System.currentTimeMillis()}.html"
                    } else {
                        "$instanceId.html"
                    }
                } else {
                    uri.lastPathSegment ?: "web_app_${System.currentTimeMillis()}.html"
                }
            }
            else -> {
                uri.lastPathSegment ?: "downloaded_file_${System.currentTimeMillis()}"
            }
        }

        return sanitizeFileName(url, rawName)
    }

    /**
     * Ensures the filename is safe for Android's filesystem.
     * If the raw filename exceeds [MAX_FILENAME_LENGTH], it is replaced with a
     * deterministic SHA-256 hash of the full URL (first 32 hex chars) plus the
     * original file extension. This guarantees:
     * - Same URL always produces the same filename (deterministic)
     * - No filesystem length errors
     * - File extension is preserved for MIME type detection and media playback
     */
    private fun sanitizeFileName(url: String, rawName: String): String {
        if (rawName.length <= MAX_FILENAME_LENGTH) return rawName

        val extension = if (rawName.contains('.')) {
            rawName.substringAfterLast('.')
        } else {
            ""
        }

        val hash = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)

        return if (extension.isNotEmpty()) "$hash.$extension" else hash
    }

    fun hasDownloadable(context: Context, path: String): Boolean {
        try {
            val downloadPath = context.getExternalFilesDir(DIRECTORY_DOWNLOADS)
            return !File(downloadPath, getFileNameFromUrl(path)).exists()
        } catch (e: Exception) {
            return false
        }
    }

    fun getFilePath(path: String, context: Context): String {
        return File(
            context.getExternalFilesDir(DIRECTORY_DOWNLOADS), getFileNameFromUrl(path)
        ).absolutePath
    }
}