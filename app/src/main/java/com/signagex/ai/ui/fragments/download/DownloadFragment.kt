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
import java.util.concurrent.Executors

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
                                isMonitoring = false
                                listener?.onDownloadsComplete()
                            }
                        }
                    }
                }
            }
        }
        
        requireContext().registerReceiver(
            downloadCompleteReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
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
                        
                        Log.d(TAG, "Checking progress for ${allUrls.size} URLs")
                        val (completed, total) = DownloadManagerHelper.getTotalProgress(requireContext(), allUrls)
                        Log.d(TAG, "Progress check result: $completed/$total")
                        
                        // Update UI on main thread
                        progressHandler.post {
                            if (isAdded && view != null && isMonitoring) {
                                updateProgressBar(completed, total)
                                
                                if (completed >= total && total > 0) {
                                    Log.d(TAG, "All downloads completed: $completed/$total")
                                    isMonitoring = false
                                    listener?.onDownloadsComplete()
                                } else {
                                    // Schedule next check - use progressRunnable property
                                    progressRunnable?.let {
                                        progressHandler.postDelayed(it, 1000)
                                    }
                                }
                            } else {
                                Log.w(TAG, "Skipping progress update - fragment not attached or monitoring stopped")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error checking download progress", e)
                        // Schedule next check even on error - use progressRunnable property
                        if (isMonitoring && isAdded) {
                            progressRunnable?.let {
                                progressHandler.postDelayed(it, 1000)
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
        
        val progress = if (total > 0) {
            (completed * 100) / total
        } else {
            0
        }
        
        try {
            progressTextView.text = "$progress%"
            totalFilesTextView.text = "$completed/$total"
            Log.d(TAG, "Download progress: $completed/$total ($progress%)")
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

    override fun onDestroyView() {
        super.onDestroyView()
        stopProgressMonitoring()
        unregisterDownloadReceiver()
        backgroundExecutor.shutdown()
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
        }
    }

    companion object {
        private const val ARG_MESSAGE = "download.list"
        private const val TAG = "DownloadFragment"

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
