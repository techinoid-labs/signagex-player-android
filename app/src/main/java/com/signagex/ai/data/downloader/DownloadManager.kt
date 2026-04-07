package com.signagex.ai.data.downloader

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.util.Log
import com.signagex.ai.utils.FileUtils.getFileNameFromUrl
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object DownloadManagerHelper {
    private const val TAG = "DownloadManagerHelper"
    private const val WORK_NAME = "FileDownloadWork"
    
    private val pendingDownloads = ConcurrentHashMap<String, Long>()
    private val completedDownloads = ConcurrentHashMap<String, Boolean>()
    private val activeDownloadIds = ConcurrentHashMap<Long, String>()

    fun enqueueDownloads(context: Context, urls: List<String>, onProgress: ((Int, Int) -> Unit)? = null) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        
        val urlsToDownload = urls.filter { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            
            if (filePath.exists() && filePath.length() > 0) {
                Log.d(TAG, "File already exists, skipping: $fileName (${filePath.length()} bytes)")
                completedDownloads[url] = true
                false
            } else if (pendingDownloads.containsKey(url)) {
                Log.d(TAG, "Download already pending, skipping: $fileName")
                false
            } else {
                true
            }
        }

        if (urlsToDownload.isEmpty()) {
            Log.d(TAG, "All files already downloaded or pending")
            // Still call progress callback with current status
            onProgress?.invoke(getTotalProgress(context, urls).first, urls.size)
            return
        }

        Log.d(TAG, "Enqueuing ${urlsToDownload.size} new downloads out of ${urls.size} total")

        urlsToDownload.forEach { url ->
            try {
                val fileName = getFileNameFromUrl(url)
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle("Downloading: $fileName")
                    .setDescription("Please wait...")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationInExternalFilesDir(
                        context,
                        Environment.DIRECTORY_DOWNLOADS,
                        fileName
                    )
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)

                val downloadId = downloadManager.enqueue(request)
                pendingDownloads[url] = downloadId
                activeDownloadIds[downloadId] = url
                
                Log.d(TAG, "Enqueued download: $fileName (ID: $downloadId) from URL: $url")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to enqueue download for $url", e)
            }
        }
        
        Log.d(TAG, "Total pending downloads: ${pendingDownloads.size}")
        
        // Call progress callback after enqueuing
        val (completed, total) = getTotalProgress(context, urls)
        onProgress?.invoke(completed, total)
    }

    fun getDownloadStatus(context: Context, url: String): DownloadStatus {
        val downloadId = pendingDownloads[url] ?: return DownloadStatus.NOT_FOUND
        
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(downloadId)
        val cursor: Cursor? = downloadManager.query(query)

        return try {
            if (cursor?.moveToFirst() == true) {
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val bytesDownloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val totalBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        pendingDownloads.remove(url)
                        activeDownloadIds.remove(downloadId)
                        completedDownloads[url] = true
                        DownloadStatus.COMPLETED
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        Log.e(TAG, "Download failed for $url, reason: $reason")
                        pendingDownloads.remove(url)
                        activeDownloadIds.remove(downloadId)
                        DownloadStatus.FAILED
                    }
                    DownloadManager.STATUS_RUNNING -> {
                        val progress = if (totalBytes > 0) {
                            ((bytesDownloaded * 100) / totalBytes).toInt()
                        } else {
                            0
                        }
                        Log.d(TAG, "download progress $progress%")
                        DownloadStatus.DOWNLOADING(progress)
                    }
                    DownloadManager.STATUS_PENDING -> DownloadStatus.PENDING
                    else -> DownloadStatus.UNKNOWN
                }
            } else {
                DownloadStatus.NOT_FOUND
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking download status for $url", e)
            DownloadStatus.UNKNOWN
        } finally {
            cursor?.close()
        }
    }

    fun getAllDownloadStatuses(context: Context): Map<String, DownloadStatus> {
        val statuses = mutableMapOf<String, DownloadStatus>()
        
        pendingDownloads.keys.forEach { url ->
            statuses[url] = getDownloadStatus(context, url)
        }
        
        return statuses
    }

    fun getTotalProgress(context: Context, allUrls: List<String>): Pair<Int, Int> {
        var completed = 0
        var total = allUrls.size

        if (total == 0) {
            return Pair(0, 0)
        }

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        
        allUrls.forEach { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            
            // First, check if there's an active download
            val downloadId = pendingDownloads[url]
            if (downloadId != null) {
                // Check DownloadManager status first - this is the source of truth
                val status = getDownloadStatus(context, url)
                when (status) {
                    is DownloadStatus.DOWNLOADING -> {
                        Log.d(TAG, "Download in progress for $fileName: ${status.progress}%")
                        // Not completed yet - file might exist but download is still in progress
                        // Don't mark as complete even if file exists
                    }
                    DownloadStatus.COMPLETED -> {
                        // Only mark as completed if DownloadManager says it's successful
                        if (filePath.exists() && filePath.length() > 0) {
                            Log.d(TAG, "Download completed for $fileName")
                            completed++
                            completedDownloads[url] = true
                        } else {
                            Log.w(TAG, "Download marked as completed but file doesn't exist: $fileName")
                        }
                    }
                    DownloadStatus.FAILED -> {
                        Log.e(TAG, "Download failed for $fileName")
                    }
                    DownloadStatus.PENDING -> {
                        Log.d(TAG, "Download pending for $fileName")
                    }
                    DownloadStatus.NOT_FOUND -> {
                        Log.w(TAG, "Download ID found but not in DownloadManager for $fileName")
                        // Download might have been removed, check if file exists
                        if (filePath.exists() && filePath.length() > 0) {
                            Log.d(TAG, "File exists but download not found in system - marking as complete: $fileName")
                            completed++
                            completedDownloads[url] = true
                            pendingDownloads.remove(url)
                        }
                    }
                    else -> {
                        Log.d(TAG, "Download status for $fileName: $status")
                    }
                }
            } else {
                // No pending download ID - check if file exists (might be from previous download)
                // But also verify it's not currently downloading by checking DownloadManager
                val query = DownloadManager.Query()
                val cursor: Cursor? = downloadManager.query(query)
                
                try {
                    var foundInSystem = false
                    var isCurrentlyDownloading = false
                    
                    if (cursor?.moveToFirst() == true) {
                        do {
                            val id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                            val uri = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI))
                            
                            if (uri == url) {
                                foundInSystem = true
                                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                                
                                // Check if it's still downloading or pending
                                if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING) {
                                    isCurrentlyDownloading = true
                                    Log.d(TAG, "Download still in progress for $fileName (status: $status)")
                                    // Add to pending downloads if not already there
                                    pendingDownloads[url] = id
                                    activeDownloadIds[id] = url
                                } else if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                    // Only mark as completed if DownloadManager confirms success AND file exists
                                    if (filePath.exists() && filePath.length() > 0) {
                                        Log.d(TAG, "Found completed download in system for $fileName")
                                        completed++
                                        completedDownloads[url] = true
                                    }
                                }
                                break
                            }
                        } while (cursor.moveToNext())
                    }
                    
                    // If file exists but not found in DownloadManager, it might be from a previous session
                    // Only count it as complete if we're sure it's not downloading
                    if (!foundInSystem && !isCurrentlyDownloading && filePath.exists() && filePath.length() > 0) {
                        // File exists but no active download - might be from previous session
                        // Verify it's actually complete by checking if it's in completedDownloads
                        if (completedDownloads[url] == true) {
                            Log.d(TAG, "File exists from previous download: $fileName")
                            completed++
                        } else {
                            Log.d(TAG, "File exists but download status unknown for $fileName - not counting as complete")
                        }
                    } else if (!foundInSystem && !filePath.exists()) {
                        Log.w(TAG, "Download not found in system and file doesn't exist for $fileName")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking download status for $fileName", e)
                } finally {
                    cursor?.close()
                }
            }
        }

        Log.d(TAG, "Total progress: $completed/$total (pending downloads: ${pendingDownloads.size})")
        return Pair(completed, total)
    }

    fun isDownloading(url: String): Boolean {
        return pendingDownloads.containsKey(url)
    }

    fun cancelDownload(context: Context, url: String) {
        val downloadId = pendingDownloads[url] ?: return
        
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        downloadManager.remove(downloadId)
        
        pendingDownloads.remove(url)
        activeDownloadIds.remove(downloadId)
        
        Log.d(TAG, "Cancelled download: $url")
    }

    fun cancelAllDownloads(context: Context) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        
        activeDownloadIds.keys.forEach { downloadId ->
            downloadManager.remove(downloadId)
        }
        
        pendingDownloads.clear()
        activeDownloadIds.clear()
        
        Log.d(TAG, "Cancelled all downloads")
    }

    fun clearCompleted() {
        completedDownloads.clear()
    }

    sealed class DownloadStatus {
        object NOT_FOUND : DownloadStatus()
        object PENDING : DownloadStatus()
        data class DOWNLOADING(val progress: Int) : DownloadStatus()
        object COMPLETED : DownloadStatus()
        object FAILED : DownloadStatus()
        object UNKNOWN : DownloadStatus()
    }
}
