package com.signagex.ai.utils

import android.content.Context
import android.net.Uri
import android.os.Environment.DIRECTORY_DOWNLOADS
import java.io.File

object FileUtils {
    private const val TAG = "FileUtils"

    fun getFileNameFromUrl(url: String): String {
        val uri = Uri.parse(url)
        val pathSegments = uri.pathSegments
        
        return when {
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