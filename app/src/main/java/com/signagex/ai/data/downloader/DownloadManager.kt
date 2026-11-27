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

    /** SGX-057: how stale a `.part` must be before [cleanupOrphanedParts] will delete it. */
    private const val ORPHAN_AGE_MS = 6 * 60 * 60 * 1000L  // 6 hours

    /**
     * SGX-052: Downloads land here first and are renamed to the real filename only once
     * complete, so a file at the final path always means a whole file.
     *
     * This is what the filesystem-first checks below were missing. Android's DownloadManager
     * PRE-ALLOCATES the destination file at its full length and fills it in as bytes arrive —
     * measured on the RK3399: `length()` already read 79,945,799 while the download reported
     * 55%. So `exists() && length() > 0`, the rule the progress calculation used to declare a
     * file complete, was true from the first instant of every download. File size can never
     * indicate completeness here; only the download's own status can. A 4K mp4 still being
     * fetched therefore reported 100%, DownloadFragment moved on, and ExoPlayer opened a
     * half-written file:
     *
     *   ParserException: Invalid NAL length {contentIsMalformed=true, dataType=1}
     *       at FragmentedMp4Extractor.readSample
     *
     * Measured on the RK3399 player: playback failed at 16:42:05 while the file was still
     * growing; it finished at 16:45:06 at its full 79,945,799 bytes. Worse, nothing recovered
     * afterwards — the partial file kept looking complete, so it was never re-fetched.
     */
    private const val PART_SUFFIX = ".part"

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
     *
     * [refresh] downloads again even when a copy exists (web apps after a republish). The new
     * copy is written to `.part` and replaces the old one only once it is complete, so a
     * failed refresh leaves the previous copy playing instead of nothing.
     */
    fun enqueueDownloads(
        context: Context,
        urls: List<String>,
        refresh: Boolean = false,
        onProgress: ((Int, Int) -> Unit)? = null,
    ) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        val urlsToDownload = urls.filter { url ->
            val fileName = getFileNameFromUrl(url)
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)

            when {
                // SGX-052: reliable now that partials live at "$fileName.part" — see PART_SUFFIX.
                !refresh && filePath.exists() && filePath.length() > 0 -> {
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

    /** The real, playable path. Its existence means the file is complete (SGX-052). */
    private fun finalFile(context: Context, url: String): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), getFileNameFromUrl(url))

    /** Where an in-flight download is written. Never handed to a player. */
    private fun partFile(context: Context, url: String): File =
        File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            getFileNameFromUrl(url) + PART_SUFFIX,
        )

    /**
     * Promotes a finished download to its real filename.
     *
     * STATUS_SUCCESSFUL from the system DownloadManager is what actually establishes
     * completeness — the size comparison below is only a cheap sanity check and cannot detect
     * truncation on its own, since the destination file is pre-allocated at full length (see
     * [PART_SUFFIX]). It still earns its place for the case where the server closes the
     * connection having sent a shorter body than it advertised.
     *
     * @return true when the complete file is now at its final path.
     */
    private fun promoteCompletedDownload(context: Context, url: String, expectedBytes: Long): Boolean {
        val part = partFile(context, url)
        val target = finalFile(context, url)
        val fileName = target.name

        if (!part.exists()) {
            // Already promoted by an earlier poll — both DownloadFragment's broadcast receiver
            // and its progress poller reach this path.
            return target.exists() && target.length() > 0
        }

        if (expectedBytes > 0 && part.length() != expectedBytes) {
            Log.e(
                TAG,
                "Refusing to promote truncated download: $fileName has ${part.length()} of " +
                    "$expectedBytes bytes — deleting and retrying",
            )
            part.delete()
            return false
        }

        if (part.length() == 0L) {
            Log.e(TAG, "Refusing to promote empty download: $fileName")
            part.delete()
            return false
        }

        // Replace any older copy; renameTo will not overwrite on some filesystems.
        if (target.exists()) target.delete()

        if (!part.renameTo(target)) {
            Log.e(TAG, "Failed to rename ${part.name} to $fileName")
            return false
        }

        Log.i(TAG, "Download complete: $fileName (${target.length()} bytes)")
        return true
    }

    /**
     * Enqueue a single download, cleaning up any partial files first.
     */
    private fun enqueueSingleDownload(context: Context, downloadManager: DownloadManager, url: String): Long? {
        return try {
            val fileName = getFileNameFromUrl(url)

            // SGX-052: no Range header is sent, so a leftover .part cannot be resumed —
            // DownloadManager would append to it and produce a corrupt file. Start clean.
            val part = partFile(context, url)
            if (part.exists()) {
                part.delete()
                Log.d(TAG, "Discarded stale partial file: ${part.name}")
            }

            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle("Downloading: $fileName")
                .setDescription("Please wait...")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(
                    context,
                    Environment.DIRECTORY_DOWNLOADS,
                    part.name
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
     * SGX-055: Shared stall check for both RUNNING and PAUSED downloads.
     *
     * Extracted so a parked download gets the same treatment as a dead running one — that
     * asymmetry is what let a fully stalled sync go unnoticed. Cancels and queues a retry when
     * no new bytes have arrived for [STALL_TIMEOUT_MS].
     *
     * @return true when the download was cancelled and should be reported as failed.
     */
    private fun isStalled(
        context: Context,
        downloadManager: DownloadManager,
        url: String,
        downloadId: Long,
        bytesDownloaded: Long,
    ): Boolean {
        val lastBytes = (lastBytesMap[downloadId] ?: 0L)
        if (bytesDownloaded > lastBytes) {
            // Progress is being made — update tracking
            lastBytesMap[downloadId] = bytesDownloaded
            lastProgressTime[downloadId] = System.currentTimeMillis()
            return false
        }

        val lastTime = (lastProgressTime[downloadId] ?: System.currentTimeMillis())
        val stallDuration = System.currentTimeMillis() - lastTime
        if (stallDuration <= STALL_TIMEOUT_MS) return false

        Log.w(
            TAG,
            "Download stalled for ${stallDuration / 1000}s: ${getFileNameFromUrl(url)} " +
                "— cancelling and retrying",
        )
        downloadManager.remove(downloadId)
        // SGX-052: whatever was written so far is unusable and cannot be resumed, so it must
        // not survive into the next attempt.
        partFile(context, url).delete()
        cleanupDownloadTracking(url, downloadId)

        val retries = (retryCounts[url] ?: 0)
        if (retries < MAX_RETRIES) {
            retryCounts[url] = retries + 1
            pendingRetryUrls[url] = true
        }
        return true
    }

    /** Human-readable [DownloadManager] pause reason, for logs. */
    private fun pauseReasonName(reason: Int): String = when (reason) {
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "waiting_to_retry"
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "waiting_for_network"
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "queued_for_wifi"
        DownloadManager.PAUSED_UNKNOWN -> "unknown"
        else -> "reason_$reason"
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
                        // SGX-052: the file only becomes visible at its playable path here,
                        // after its size has been checked against the server's.
                        val promoted = promoteCompletedDownload(context, url, totalBytes)
                        cleanupDownloadTracking(url, downloadId)

                        if (promoted) {
                            DownloadStatus.COMPLETED
                        } else {
                            // Treated as a failure so the existing retry path re-fetches it
                            // instead of leaving a hole in the campaign.
                            val retries = (retryCounts[url] ?: 0)
                            if (retries < MAX_RETRIES) {
                                retryCounts[url] = retries + 1
                                pendingRetryUrls[url] = true
                            }
                            DownloadStatus.FAILED
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        Log.e(TAG, "Download failed for $url, reason: $reason")
                        partFile(context, url).delete()
                        cleanupDownloadTracking(url, downloadId)

                        // SGX-037: Auto-retry failed downloads
                        val retries = (retryCounts[url] ?: 0)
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
                        if (isStalled(context, downloadManager, url, downloadId, bytesDownloaded)) {
                            return DownloadStatus.FAILED
                        }

                        DownloadStatus.DOWNLOADING(progress)
                    }

                    // SGX-055: the system has parked this download — waiting to retry after an
                    // HTTP error, waiting for a network, or queued for Wi-Fi. Previously this
                    // fell to `else -> UNKNOWN` and no caller did anything with it, so a whole
                    // campaign could park and the download screen would sit at 0/N until the
                    // global timeout fired. Reusing the same stall detection means a download
                    // that stays parked is cancelled and retried like any other dead transfer.
                    DownloadManager.STATUS_PAUSED -> {
                        val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        Log.w(
                            TAG,
                            "Download paused (${pauseReasonName(reason)}): ${getFileNameFromUrl(url)} " +
                                "— $bytesDownloaded/$totalBytes bytes",
                        )

                        if (isStalled(context, downloadManager, url, downloadId, bytesDownloaded)) {
                            return DownloadStatus.FAILED
                        }

                        DownloadStatus.PAUSED(reason)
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
     * SGX-057: Promotes every finished-but-still-`.part` download, without needing any
     * in-memory state or a live DownloadFragment.
     *
     * Before this, [promoteCompletedDownload] could only be reached through
     * [getDownloadStatus], which needs `pendingDownloads[url]` — an in-memory map — and is
     * only polled while the download screen is on top. A download that finished after the
     * player had moved on to playback therefore stayed at its `.part` path forever: the
     * renderer looked for the real filename, did not find it, and drew an empty zone.
     *
     * Measured on the RK3399 (player 96900E): `Bus signs.jpg` reported SUCCESS at 19:35:34,
     * playback resumed two seconds later, and the file sat at
     * `…-Bus signs.jpg.part` (2,284,434 bytes — complete) showing a white screen until an
     * unrelated publish at 19:38:43 happened to re-run the polling path and promote it.
     *
     * This reads the system DownloadManager's own rows instead, so it works after the
     * fragment is gone and after the process has been restarted. Safe to call at any time.
     *
     * @return how many files were promoted.
     */
    fun sweepCompletedDownloads(context: Context): Int {
        return try {
            val downloadManager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val cursor = downloadManager.query(DownloadManager.Query()) ?: return 0

            var promoted = 0
            cursor.use { c ->
                val statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val localIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                val sizeIdx = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                if (statusIdx < 0 || localIdx < 0) return 0

                while (c.moveToNext()) {
                    if (c.getInt(statusIdx) != DownloadManager.STATUS_SUCCESSFUL) continue

                    val localUri = c.getString(localIdx) ?: continue
                    val part = Uri.parse(localUri).path?.let { File(it) } ?: continue
                    if (!part.name.endsWith(PART_SUFFIX) || !part.exists()) continue

                    val expected = if (sizeIdx >= 0) c.getLong(sizeIdx) else -1L
                    if (promotePartFile(part, expected)) promoted++
                }
            }

            if (promoted > 0) Log.i(TAG, "Swept $promoted completed download(s) into place")
            promoted
        } catch (e: Exception) {
            Log.e(TAG, "Error sweeping completed downloads: ${e.message}", e)
            0
        }
    }

    /**
     * SGX-057: promotes one `.part` file, given only the file itself. Shares the truncation
     * and rename rules with [promoteCompletedDownload], which still handles the in-session
     * path where the URL and download id are known.
     */
    private fun promotePartFile(part: File, expectedBytes: Long): Boolean {
        val target = File(part.parentFile, part.name.removeSuffix(PART_SUFFIX))

        if (expectedBytes > 0 && part.length() != expectedBytes) {
            Log.e(
                TAG,
                "Refusing to promote truncated download: ${target.name} has ${part.length()} " +
                    "of $expectedBytes bytes — deleting so it is re-fetched",
            )
            part.delete()
            return false
        }
        if (part.length() == 0L) {
            Log.e(TAG, "Refusing to promote empty download: ${target.name}")
            part.delete()
            return false
        }

        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            Log.e(TAG, "Failed to rename ${part.name} to ${target.name}")
            return false
        }

        Log.i(TAG, "Download complete (swept): ${target.name} (${target.length()} bytes)")
        return true
    }

    /**
     * SGX-057: deletes `.part` files the system DownloadManager no longer knows about.
     *
     * A cancelled or force-stopped download leaves its sidecar behind with no row to promote
     * it and no row to retry it — dead weight that never goes away. One such orphan
     * (`d3825554-….html-1.part`, 680 KB) had been sitting on the 96900E player since
     * 14 September. Only files older than [ORPHAN_AGE_MS] are touched, so a download that is
     * actively being written is never at risk.
     */
    fun cleanupOrphanedParts(context: Context): Int {
        return try {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return 0
            val parts = dir.listFiles { f -> f.isFile && f.name.endsWith(PART_SUFFIX) }
                ?: return 0
            if (parts.isEmpty()) return 0

            val known = knownPartPaths(context)
            val cutoff = System.currentTimeMillis() - ORPHAN_AGE_MS
            var removed = 0

            parts.forEach { part ->
                if (part.absolutePath in known) return@forEach
                if (part.lastModified() > cutoff) return@forEach
                if (part.delete()) {
                    removed++
                    Log.i(TAG, "Deleted orphaned partial: ${part.name} (${part.length()} bytes)")
                }
            }
            removed
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning orphaned partials: ${e.message}", e)
            0
        }
    }

    /** Absolute paths of every `.part` the system DownloadManager still has a row for. */
    private fun knownPartPaths(context: Context): Set<String> {
        val downloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = downloadManager.query(DownloadManager.Query()) ?: return emptySet()
        val paths = mutableSetOf<String>()
        cursor.use { c ->
            val localIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            if (localIdx < 0) return emptySet()
            while (c.moveToNext()) {
                val localUri = c.getString(localIdx) ?: continue
                Uri.parse(localUri).path?.let { paths.add(it) }
            }
        }
        return paths
    }

    /**
     * SGX-057: bytes fetched vs bytes expected across [allUrls], for the progress readout.
     *
     * The download screen used to show `completedFiles * 100 / totalFiles`, which for the
     * common single-file campaign is 0% for the entire download and then 100%. On a slow
     * link that is a frozen "0% — 0/1" for minutes, and it is indistinguishable from a hung
     * player — measured on the 96900E screen: a 2.28 MB image took 5 minutes at ~10 KB/s and
     * the operator reasonably reported the player as stuck. The byte counts were already
     * known and even logged per file; they just never reached the UI.
     *
     * Files already on disk count as fully fetched. Returns `null` when no size is known for
     * anything yet, so the caller can fall back to the file count rather than show a
     * meaningless 0%.
     */
    fun getByteProgress(context: Context, allUrls: List<String>): Pair<Long, Long>? {
        if (allUrls.isEmpty()) return null

        var downloaded = 0L
        var total = 0L
        var sawAnySize = false

        val downloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        allUrls.forEach { url ->
            val finalPath = finalFile(context, url)
            if (finalPath.exists() && finalPath.length() > 0) {
                val len = finalPath.length()
                downloaded += len
                total += len
                sawAnySize = true
                return@forEach
            }

            val downloadId = pendingDownloads[url] ?: return@forEach
            try {
                downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
                    ?.use { c ->
                        if (!c.moveToFirst()) return@use
                        val soFar = c.getLong(
                            c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        )
                        val size = c.getLong(
                            c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                        )
                        if (size > 0) {
                            downloaded += soFar.coerceAtMost(size)
                            total += size
                            sawAnySize = true
                        }
                    }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read byte progress for ${getFileNameFromUrl(url)}: ${e.message}")
            }
        }

        return if (sawAnySize && total > 0) Pair(downloaded, total) else null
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

            // RULE 1: a file at the final path is COMPLETE.
            //
            // SGX-037 introduced this filesystem-first rule to fix a stuck-download bug —
            // correctly, because an in-memory flag is lost on app restart. SGX-052 made the
            // rule actually true: in-flight downloads now write to a .part sidecar, so the
            // final path can no longer be a half-written file the way it used to be.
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
                    // SGX-055: surface it instead of letting it disappear into the else branch.
                    is DownloadStatus.PAUSED -> {
                        Log.w(TAG, "Download paused for $fileName (${pauseReasonName(status.reason)})")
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
            val retries = (retryCounts[url] ?: 0)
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
        pendingDownloads[url]?.let { downloadId ->
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            downloadManager.remove(downloadId)
            cleanupDownloadTracking(url, downloadId)
        }

        // SGX-052: a cancelled download leaves an unresumable partial behind.
        partFile(context, url).delete()

        pendingRetryUrls.remove(url)
        retryCounts.remove(url)

        Log.d(TAG, "Cancelled download: $url")
    }

    /** Drop work superseded by the current playlist, including failed/retry-only entries. */
    fun retainDownloads(context: Context, urls: List<String>) {
        val wanted = urls.toSet()
        val tracked = pendingDownloads.keys.toSet() + pendingRetryUrls.keys + retryCounts.keys
        (tracked - wanted).forEach { cancelDownload(context, it) }
    }

    fun cancelAllDownloads(context: Context) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        activeDownloadIds.forEach { (downloadId, url) ->
            downloadManager.remove(downloadId)
            // SGX-052: same reasoning as cancelDownload — no orphaned partials.
            partFile(context, url).delete()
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
            val exhaustedRetries = ((retryCounts[url] ?: 0) >= MAX_RETRIES)

            notOnDisk && notPending && notRetrying && exhaustedRetries
        }
    }

    /** File names from [allUrls] not yet at their playable path, for a failure report. */
    fun missingFileNames(context: Context, allUrls: List<String>): List<String> =
        allUrls.map { getFileNameFromUrl(it) }.filter { fileName ->
            val filePath = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
            !filePath.exists() || filePath.length() == 0L
        }

    sealed class DownloadStatus {
        object NOT_FOUND : DownloadStatus()
        object PENDING : DownloadStatus()
        data class DOWNLOADING(val progress: Int) : DownloadStatus()
        object COMPLETED : DownloadStatus()
        object FAILED : DownloadStatus()

        /**
         * SGX-055: the system DownloadManager has parked the download — waiting to retry,
         * waiting for network, or queued for Wi-Fi.
         *
         * This state used to fall through to [UNKNOWN], which nothing acted on: no progress,
         * no retry, and no stall detection (that lived only in the RUNNING branch). A player
         * whose downloads all parked therefore sat on the download screen showing 0/N until
         * the 5-minute global timeout rescued it, with only "Download status for X: UNKNOWN"
         * in logcat to explain a completely stalled sync.
         */
        data class PAUSED(val reason: Int) : DownloadStatus()

        object UNKNOWN : DownloadStatus()
    }
}
