package com.signagex.ai.data.downloader

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Environment
import android.util.Log
import com.signagex.ai.utils.FileUtils.getFileNameFromUrl
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * SGX-037: Professional-grade download manager with:
 * - Filesystem-first progress checking (fixes stuck download bug)
 * - Auto-retry for failed downloads (max 3 attempts)
 * - Network-loss recovery (re-enqueue on reconnect)
 * - Stalled download detection (2-minute timeout)
 * - Efficient O(N) progress checking
 */
object DownloadManagerHelper {
    private const val TAG = "DownloadManagerHelper"
    private const val MAX_RETRIES = 3
    private const val STALL_TIMEOUT_MS = 2 * 60 * 1000L  // 2 minutes

    // url → downloadId mapping for active downloads
    private val pendingDownloads = ConcurrentHashMap<String, Long>()
    // downloadId → url reverse mapping
    private val activeDownloadIds = ConcurrentHashMap<Long, String>()
    // url → retry count
    private val retryCounts = ConcurrentHashMap<String, Int>()
    // downloadId → last known bytes downloaded (for stall detection)
    private val lastBytesMap = ConcurrentHashMap<Long, Long>()
    // downloadId → timestamp of last progress change
    private val lastProgressTime = ConcurrentHashMap<Long, Long>()

    // Network callback for resume-on-reconnect
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkContext: Context? = null
    private var pendingRetryUrls = ConcurrentHashMap<String, Boolean>()

    /**
     * Register network listener for auto-resume on reconnect.
     * Call once from DownloadFragment.onViewCreated().
     */
    fun registerNetworkListener(context: Context) {
        if (networkCallback != null) return  // Already registered

        networkContext = context.applicationContext
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(TAG, "Network available — checking for downloads to resume")
                retryFailedDownloads(context.applicationContext)
            }
        }

        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback!!)
            Log.d(TAG, "Network callback registered for download resume")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register network callback: ${e.message}", e)
        }
    }

    /**
     * Unregister network listener. Call from DownloadFragment.onDestroyView().
     */
    fun unregisterNetworkListener() {
        networkCallback?.let { callback ->
            try {
                val cm = networkContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(callback)
                Log.d(TAG, "Network callback unregistered")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to unregister network callback: ${e.message}", e)
            }
        }
        networkCallback = null
        networkContext = null
    }

    /**
     * Enqueue downloads for the given URLs. Skips files that already exist on disk
     * or are already being downloaded.
     */
    fun enqueueDownloads(context: Context, urls: List<String>, onProgress: ((Int, Int) -> Unit)? = null) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        val urlsToDownload = urls.filter { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)

            when {
                filePath.exists() && filePath.length() > 0 -> {
                    Log.d(TAG, "File already exists, skipping: $fileName (${filePath.length()} bytes)")
                    false
                }
                pendingDownloads.containsKey(url) -> {
                    Log.d(TAG, "Download already pending, skipping: $fileName")
                    false
                }
                else -> true
            }
        }

        if (urlsToDownload.isEmpty()) {
            Log.d(TAG, "All files already downloaded or pending")
            onProgress?.invoke(getTotalProgress(context, urls).first, urls.size)
            return
        }

        Log.d(TAG, "Enqueuing ${urlsToDownload.size} new downloads out of ${urls.size} total")

        urlsToDownload.forEach { url ->
            enqueueSingleDownload(context, downloadManager, url)
        }

        Log.d(TAG, "Total pending downloads: ${pendingDownloads.size}")

        // Call progress callback after enqueuing
        val (completed, total) = getTotalProgress(context, urls)
        onProgress?.invoke(completed, total)
    }

    /**
     * Enqueue a single download, cleaning up any partial files first.
     */
    private fun enqueueSingleDownload(context: Context, downloadManager: DownloadManager, url: String): Long? {
        return try {
            val fileName = getFileNameFromUrl(url)

            // SGX-037: Clean up partial/corrupted files before re-enqueue
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            if (filePath.exists() && filePath.length() == 0L) {
                filePath.delete()
                Log.d(TAG, "Deleted empty partial file: $fileName")
            }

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
            lastBytesMap[downloadId] = 0L
            lastProgressTime[downloadId] = System.currentTimeMillis()

            // Remove from failed retry queue if present
            pendingRetryUrls.remove(url)

            Log.d(TAG, "Enqueued download: $fileName (ID: $downloadId) from URL: $url")
            downloadId
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue download for $url", e)
            null
        }
    }

    /**
     * Check download status for a single URL.
     * Also performs stall detection and auto-retry for failed downloads.
     */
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
                        cleanupDownloadTracking(url, downloadId)
                        DownloadStatus.COMPLETED
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        Log.e(TAG, "Download failed for $url, reason: $reason")
                        cleanupDownloadTracking(url, downloadId)

                        // SGX-037: Auto-retry failed downloads
                        val retries = retryCounts.getOrDefault(url, 0)
                        if (retries < MAX_RETRIES) {
                            retryCounts[url] = retries + 1
                            Log.i(TAG, "Scheduling retry ${retries + 1}/$MAX_RETRIES for: ${getFileNameFromUrl(url)}")
                            pendingRetryUrls[url] = true
                            // Actual retry happens via retryFailedDownloads()
                        } else {
                            Log.e(TAG, "Max retries ($MAX_RETRIES) reached for: ${getFileNameFromUrl(url)}")
                        }

                        DownloadStatus.FAILED
                    }
                    DownloadManager.STATUS_RUNNING -> {
                        val progress = if (totalBytes > 0) {
                            ((bytesDownloaded * 100) / totalBytes).toInt()
                        } else {
                            0
                        }

                        // SGX-037: Stall detection
                        val lastBytes = lastBytesMap.getOrDefault(downloadId, 0L)
                        if (bytesDownloaded > lastBytes) {
                            // Progress is being made — update tracking
                            lastBytesMap[downloadId] = bytesDownloaded
                            lastProgressTime[downloadId] = System.currentTimeMillis()
                        } else {
                            // No progress — check if stalled
                            val lastTime = lastProgressTime.getOrDefault(downloadId, System.currentTimeMillis())
                            val stallDuration = System.currentTimeMillis() - lastTime
                            if (stallDuration > STALL_TIMEOUT_MS) {
                                Log.w(TAG, "Download stalled for ${stallDuration / 1000}s: ${getFileNameFromUrl(url)} — cancelling and retrying")
                                downloadManager.remove(downloadId)
                                cleanupDownloadTracking(url, downloadId)

                                val retries = retryCounts.getOrDefault(url, 0)
                                if (retries < MAX_RETRIES) {
                                    retryCounts[url] = retries + 1
                                    pendingRetryUrls[url] = true
                                }
                                return DownloadStatus.FAILED
                            }
                        }

                        DownloadStatus.DOWNLOADING(progress)
                    }
                    DownloadManager.STATUS_PENDING -> DownloadStatus.PENDING
                    else -> DownloadStatus.UNKNOWN
                }
            } else {
                // Download ID not found in system — might have been cleared
                cleanupDownloadTracking(url, downloadId)
                DownloadStatus.NOT_FOUND
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking download status for $url", e)
            DownloadStatus.UNKNOWN
        } finally {
            cursor?.close()
        }
    }

    /**
     * SGX-037: Filesystem-first progress calculation.
     * Files that already exist on disk are ALWAYS counted as complete,
     * regardless of in-memory state. This fixes the stuck download bug.
     */
    fun getTotalProgress(context: Context, allUrls: List<String>): Pair<Int, Int> {
        val total = allUrls.size
        if (total == 0) return Pair(0, 0)

        var completed = 0

        allUrls.forEach { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)

            // RULE 1: If file exists on disk with content, it's COMPLETE — period.
            // This is the filesystem-first approach that fixes the stuck bug.
            // Previous code required an in-memory flag that was lost on app restart.
            if (filePath.exists() && filePath.length() > 0) {
                completed++
                // Clean up tracking if this URL was being tracked
                pendingDownloads.remove(url)?.let { downloadId ->
                    activeDownloadIds.remove(downloadId)
                    lastBytesMap.remove(downloadId)
                    lastProgressTime.remove(downloadId)
                }
                return@forEach
            }

            // RULE 2: Check active download status
            val downloadId = pendingDownloads[url]
            if (downloadId != null) {
                val status = getDownloadStatus(context, url)
                when (status) {
                    is DownloadStatus.COMPLETED -> {
                        // Double-check file actually landed on disk
                        if (filePath.exists() && filePath.length() > 0) {
                            completed++
                        }
                    }
                    is DownloadStatus.FAILED -> {
                        // Will be retried via retryFailedDownloads()
                        Log.w(TAG, "Download failed for $fileName — awaiting retry")
                    }
                    is DownloadStatus.DOWNLOADING -> {
                        Log.d(TAG, "Downloading $fileName: ${status.progress}%")
                    }
                    is DownloadStatus.PENDING -> {
                        Log.d(TAG, "Download pending for $fileName")
                    }
                    is DownloadStatus.NOT_FOUND -> {
                        Log.w(TAG, "Download not found in system for $fileName")
                    }
                    else -> {
                        Log.d(TAG, "Download status for $fileName: $status")
                    }
                }
            }
            // If no pending download and file doesn't exist, it's simply not downloaded yet
        }

        // Process any pending retries
        if (pendingRetryUrls.isNotEmpty()) {
            retryFailedDownloads(context)
        }

        Log.d(TAG, "Progress: $completed/$total (pending: ${pendingDownloads.size}, retrying: ${pendingRetryUrls.size})")
        return Pair(completed, total)
    }

    /**
     * Re-enqueue all failed downloads that are pending retry.
     */
    private fun retryFailedDownloads(context: Context) {
        if (pendingRetryUrls.isEmpty()) return

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val urlsToRetry = pendingRetryUrls.keys().toList()

        Log.i(TAG, "Retrying ${urlsToRetry.size} failed downloads")

        urlsToRetry.forEach { url ->
            val retries = retryCounts.getOrDefault(url, 0)
            if (retries <= MAX_RETRIES) {
                Log.i(TAG, "Retrying download (attempt $retries/$MAX_RETRIES): ${getFileNameFromUrl(url)}")

                // Clean up partial file
                val fileName = getFileNameFromUrl(url)
                val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
                if (filePath.exists()) {
                    filePath.delete()
                    Log.d(TAG, "Deleted partial file before retry: $fileName")
                }

                enqueueSingleDownload(context, downloadManager, url)
            } else {
                pendingRetryUrls.remove(url)
                Log.e(TAG, "Giving up on download after $MAX_RETRIES retries: ${getFileNameFromUrl(url)}")
            }
        }
    }

    /**
     * Clean up all tracking maps for a completed/failed download.
     */
    private fun cleanupDownloadTracking(url: String, downloadId: Long) {
        pendingDownloads.remove(url)
        activeDownloadIds.remove(downloadId)
        lastBytesMap.remove(downloadId)
        lastProgressTime.remove(downloadId)
    }

    fun getAllDownloadStatuses(context: Context): Map<String, DownloadStatus> {
        val statuses = mutableMapOf<String, DownloadStatus>()
        pendingDownloads.keys.forEach { url ->
            statuses[url] = getDownloadStatus(context, url)
        }
        return statuses
    }

    fun isDownloading(url: String): Boolean {
        return pendingDownloads.containsKey(url)
    }

    fun cancelDownload(context: Context, url: String) {
        val downloadId = pendingDownloads[url] ?: return

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        downloadManager.remove(downloadId)

        cleanupDownloadTracking(url, downloadId)
        pendingRetryUrls.remove(url)
        retryCounts.remove(url)

        Log.d(TAG, "Cancelled download: $url")
    }

    fun cancelAllDownloads(context: Context) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        activeDownloadIds.keys.forEach { downloadId ->
            downloadManager.remove(downloadId)
        }

        pendingDownloads.clear()
        activeDownloadIds.clear()
        lastBytesMap.clear()
        lastProgressTime.clear()
        pendingRetryUrls.clear()
        retryCounts.clear()

        Log.d(TAG, "Cancelled all downloads")
    }

    fun clearCompleted() {
        retryCounts.clear()
    }

    /**
     * Check if there are any downloads that are completely stuck
     * (all failed, max retries exhausted, no pending).
     * Used by DownloadFragment for the global timeout fallback.
     */
    fun hasUnrecoverableFailures(allUrls: List<String>, context: Context): Boolean {
        return allUrls.any { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            val notOnDisk = !filePath.exists() || filePath.length() == 0L
            val notPending = !pendingDownloads.containsKey(url)
            val notRetrying = !pendingRetryUrls.containsKey(url)
            val exhaustedRetries = (retryCounts.getOrDefault(url, 0) >= MAX_RETRIES)

            notOnDisk && notPending && notRetrying && exhaustedRetries
        }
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
