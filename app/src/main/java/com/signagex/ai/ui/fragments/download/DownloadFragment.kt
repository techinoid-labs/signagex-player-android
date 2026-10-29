package com.signagex.ai.ui.fragments.download

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.signagex.ai.R
import com.signagex.ai.data.downloader.DownloadManagerHelper
import com.signagex.ai.data.downloader.DownloadManagerHelper.DownloadStatus
import com.signagex.ai.data.state.ContentSyncAck
import com.signagex.ai.data.state.PlayerStateStore
import java.util.concurrent.Executors

/**
 * SGX-037: Improved download fragment with:
 * - Network-aware download management (register/unregister network listener)
 * - Global timeout (5 min) to prevent infinite stuck state
 * - Proper onStop/onResume lifecycle for monitoring
 * - Unrecoverable failure detection
 */
class DownloadFragment : Fragment() {

    private lateinit var progressTextView: TextView
    private lateinit var totalFilesTextView: TextView

    private var listener: OnDownloadsCompleteListener? = null

    private var totalFileCount = 0
    private var allUrls = mutableListOf<String>()
    private val progressHandler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null
    private var isMonitoring = false
    private var downloadCompleteReceiver: BroadcastReceiver? = null
    private val backgroundExecutor = Executors.newSingleThreadExecutor()

    // SGX-050: guards against double-stamping the content sync timestamp
    private var syncRecorded = false

    // SGX-037: Global timeout to prevent infinite stuck state
    private var globalTimeoutRunnable: Runnable? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_download, container, false)

        progressTextView = view.findViewById(R.id.progressTextView)
        totalFilesTextView = view.findViewById(R.id.total_files)

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Ensure view is visible
        view.visibility = View.VISIBLE

        // SGX-037: Register network listener for auto-resume on reconnect
        DownloadManagerHelper.registerNetworkListener(requireContext())

        val fileList = arguments?.getStringArrayList(ARG_MESSAGE)

        fileList?.let {
            allUrls = it.toMutableList()
            totalFileCount = it.size
            Log.d(TAG, "Starting downloads for ${it.size} files: $it")

            // Initialize progress display now that view is created
            updateProgressBar(0, totalFileCount)

            // Enqueue downloads
            Log.d(TAG, "Enqueuing downloads...")
            DownloadManagerHelper.enqueueDownloads(requireContext(), it) { completed, total ->
                Log.d(TAG, "Progress callback: $completed/$total")
                // Ensure UI updates happen on main thread
                progressHandler.post {
                    if (isAdded && view != null) {
                        updateProgressBar(completed, total)
                    }
                }
            }

            registerDownloadReceiver()
            startProgressMonitoring()
            startGlobalTimeout()
        }
    }

    private fun registerDownloadReceiver() {
        downloadCompleteReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
                    val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                    Log.d(TAG, "Download completed, ID: $downloadId")
                    
                    // Update progress on main thread
                    progressHandler.post {
                        if (isAdded && view != null) {
                            val (completed, total) = DownloadManagerHelper.getTotalProgress(requireContext(), allUrls)
                            updateProgressBar(completed, total)
                            
                            if (completed >= total) {
                                Log.d(TAG, "All downloads completed via broadcast")
                                completeDownloads()
                            }
                        }
                    }
                }
            }
        }
        
        androidx.core.content.ContextCompat.registerReceiver(
            requireContext(), downloadCompleteReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun startProgressMonitoring() {
        if (isMonitoring) return
        
        isMonitoring = true
        progressRunnable = object : Runnable {
            override fun run() {
                if (!isMonitoring || !isAdded) {
                    return
                }
                
                // Check progress on background thread to avoid blocking UI
                backgroundExecutor.execute {
                    if (!isMonitoring || !isAdded) return@execute
                    
                    try {
                        if (!isMonitoring || !isAdded) return@execute
                        
                        val (completed, total) = DownloadManagerHelper.getTotalProgress(requireContext(), allUrls)
                        
                        // Update UI on main thread
                        progressHandler.post {
                            if (isAdded && view != null && isMonitoring) {
                                updateProgressBar(completed, total)
                                
                                if (completed >= total && total > 0) {
                                    Log.d(TAG, "All downloads completed: $completed/$total")
                                    completeDownloads()
                                } else if (DownloadManagerHelper.hasUnrecoverableFailures(allUrls, requireContext())) {
                                    // SGX-037: Some downloads permanently failed — proceed with what we have
                                    Log.w(TAG, "Unrecoverable download failures detected — proceeding with available content")
                                    completeDownloads()
                                } else {
                                    // Schedule next check
                                    progressRunnable?.let {
                                        progressHandler.postDelayed(it, PROGRESS_CHECK_INTERVAL_MS)
                                    }
                                }
                            } else {
                                Log.w(TAG, "Skipping progress update - fragment not attached or monitoring stopped")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error checking download progress", e)
                        // Schedule next check even on error
                        if (isMonitoring && isAdded) {
                            progressRunnable?.let {
                                progressHandler.postDelayed(it, PROGRESS_CHECK_INTERVAL_MS)
                            }
                        }
                    }
                }
            }
        }
        // Start immediately
        progressRunnable?.let {
            progressHandler.post(it)
        }
    }

    /**
     * SGX-037: Global timeout to prevent infinite stuck state.
     * After 5 minutes, if downloads haven't completed, proceed with whatever is available.
     */
    private fun startGlobalTimeout() {
        cancelGlobalTimeout()
        globalTimeoutRunnable = Runnable {
            if (isAdded && isMonitoring) {
                val (completed, total) = DownloadManagerHelper.getTotalProgress(requireContext(), allUrls)
                Log.w(TAG, "Global timeout reached (${ GLOBAL_TIMEOUT_MS / 1000}s) — proceeding with $completed/$total downloads")
                completeDownloads()
            }
        }
        progressHandler.postDelayed(globalTimeoutRunnable!!, GLOBAL_TIMEOUT_MS)
        Log.d(TAG, "Global timeout set for ${GLOBAL_TIMEOUT_MS / 1000}s")
    }

    private fun cancelGlobalTimeout() {
        globalTimeoutRunnable?.let {
            progressHandler.removeCallbacks(it)
        }
        globalTimeoutRunnable = null
    }

    /**
     * Finalize downloads and transition to playback.
     */
    private fun completeDownloads() {
        isMonitoring = false
        cancelGlobalTimeout()
        stopProgressMonitoring()
        recordContentSync()
        listener?.onDownloadsComplete()
    }

    /**
     * SGX-050: stamps "Content sync at" for the CMS.
     *
     * This is the one point every finish path converges on — the ACTION_DOWNLOAD_COMPLETE
     * broadcast, the progress poller, the unrecoverable-failure bail-out and the global
     * timeout all end up here, and all four are genuine ends of a sync pass. The counts go
     * with the timestamp so a partial sync is not presented as a clean one.
     */
    private fun recordContentSync() {
        // completeDownloads() is reachable from four independent triggers, so this can be
        // entered more than once for a single pass.
        if (syncRecorded) return
        syncRecorded = true

        // applicationContext, not the fragment's: the write outlives this fragment, which
        // is being torn down as playback starts.
        val appContext = context?.applicationContext ?: run {
            Log.w(TAG, "Fragment detached — cannot record content sync timestamp")
            return
        }

        try {
            val (completed, total) = DownloadManagerHelper.getTotalProgress(appContext, allUrls)
            PlayerStateStore(appContext).onContentSynced(completed, total)
            // A complete pass is acknowledged by startSignage() once playback starts; only a
            // failure is reported from here, since only this pass knows which files are missing.
            if (completed < total) {
                val missing = DownloadManagerHelper.missingFileNames(appContext, allUrls)
                ContentSyncAck.failed(
                    appContext,
                    "download failed: ${missing.firstOrNull() ?: "unknown file"} " +
                            "(${total - completed} of $total file(s) missing)",
                )
            }
        } catch (e: Exception) {
            // Never let reporting break the transition to playback.
            Log.e(TAG, "Failed to record content sync timestamp", e)
        }
    }

    private fun stopProgressMonitoring() {
        isMonitoring = false
        progressRunnable?.let {
            progressHandler.removeCallbacks(it)
        }
        progressRunnable = null
    }

    @SuppressLint("SetTextI18n")
    private fun updateProgressBar(completed: Int, total: Int) {
        // Ensure we're on the main thread and view is available
        if (!isAdded || view == null) {
            Log.w(TAG, "Cannot update progress - fragment not attached or view is null")
            return
        }
        
        // SGX-057: prefer bytes over files. Counting finished files leaves a single-file
        // campaign pinned at 0% for the whole download, which on a slow link reads as a hung
        // player rather than a slow one. Falls back to the file count only while no size is
        // known yet (downloads still queuing).
        val bytes = try {
            DownloadManagerHelper.getByteProgress(requireContext(), allUrls)
        } catch (e: Exception) {
            Log.w(TAG, "Byte progress unavailable: ${e.message}")
            null
        }

        val progress = when {
            bytes != null -> ((bytes.first * 100) / bytes.second).toInt().coerceIn(0, 100)
            total > 0 -> (completed * 100) / total
            else -> 0
        }

        try {
            progressTextView.text = "$progress%"
            totalFilesTextView.text = "$completed/$total"
            val detail = bytes?.let { " [${it.first / 1024}KB/${it.second / 1024}KB]" } ?: ""
            Log.d(TAG, "Download progress: $completed/$total ($progress%)$detail")
        } catch (e: Exception) {
            Log.e(TAG, "Error updating progress bar", e)
        }
    }

    fun setListener(listener: OnDownloadsCompleteListener) {
        this.listener = listener
    }

    override fun onStop() {
        super.onStop()
        stopProgressMonitoring()
    }

    // SGX-037: Resume monitoring when fragment comes back to foreground
    override fun onResume() {
        super.onResume()
        if (allUrls.isNotEmpty() && !isMonitoring) {
            Log.d(TAG, "Resuming download monitoring")
            startProgressMonitoring()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopProgressMonitoring()
        cancelGlobalTimeout()
        unregisterDownloadReceiver()
        DownloadManagerHelper.unregisterNetworkListener()

        if (!backgroundExecutor.isShutdown) {
            backgroundExecutor.shutdown()
        }
        Log.d(TAG, "DownloadFragment view destroyed")
    }

    private fun unregisterDownloadReceiver() {
        downloadCompleteReceiver?.let {
            try {
                requireContext().unregisterReceiver(it)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering download receiver", e)
            }
        }
        downloadCompleteReceiver = null
    }

    fun addNewDownloads(newUrls: List<String>) {
        val newUrlsToAdd = newUrls.filter { url ->
            !allUrls.contains(url)
        }
        
        if (newUrlsToAdd.isNotEmpty()) {
            Log.d(TAG, "Adding ${newUrlsToAdd.size} new downloads")
            allUrls.addAll(newUrlsToAdd)
            totalFileCount = allUrls.size
            
            // Update progress display with new total
            progressHandler.post {
                if (isAdded && view != null) {
                    val (completed, total) = DownloadManagerHelper.getTotalProgress(requireContext(), allUrls)
                    updateProgressBar(completed, total)
                }
            }
            
            DownloadManagerHelper.enqueueDownloads(requireContext(), newUrlsToAdd) { completed, total ->
                // Ensure UI updates happen on main thread
                progressHandler.post {
                    if (isAdded && view != null) {
                        updateProgressBar(completed, total)
                    }
                }
            }
            
            if (!isMonitoring) {
                startProgressMonitoring()
            }

            // SGX-037: Reset global timeout when new downloads are added
            startGlobalTimeout()
        }
    }

    companion object {
        private const val ARG_MESSAGE = "download.list"
        private const val TAG = "DownloadFragment"
        private const val GLOBAL_TIMEOUT_MS = 5 * 60 * 1000L  // 5 minutes
        private const val PROGRESS_CHECK_INTERVAL_MS = 1000L   // 1 second

        fun newInstance(message: List<String>): DownloadFragment {
            return DownloadFragment().apply {
                arguments = Bundle().apply {
                    putStringArrayList(ARG_MESSAGE, ArrayList(message))
                }
            }
        }
    }

    interface OnDownloadsCompleteListener {
        fun onDownloadsComplete()
    }
}
