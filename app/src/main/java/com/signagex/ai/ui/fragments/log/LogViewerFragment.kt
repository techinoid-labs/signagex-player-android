package com.signagex.ai.ui.fragments.log

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.signagex.ai.R
import com.signagex.ai.utils.LogEntry
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class LogViewerFragment : Fragment() {

    @Inject
    lateinit var logManager: LogQueueManager

    private lateinit var logTextView: TextView
    private lateinit var btnClear: Button
    private lateinit var btnRefresh: Button
    private lateinit var btnFilterInfo: Button
    private lateinit var btnFilterWarning: Button
    private lateinit var btnFilterError: Button
    private lateinit var btnFilterAll: Button

    private var currentFilter: LogLevel? = null
    private val allLogs = mutableListOf<LogEntry>()

    companion object {
        const val TAG = "LogViewerFragment"
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_log_viewer, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        logTextView = view.findViewById(R.id.logTextView)
        btnClear = view.findViewById(R.id.btnClear)
        btnRefresh = view.findViewById(R.id.btnRefresh)
        btnFilterInfo = view.findViewById(R.id.btnFilterInfo)
        btnFilterWarning = view.findViewById(R.id.btnFilterWarning)
        btnFilterError = view.findViewById(R.id.btnFilterError)
        btnFilterAll = view.findViewById(R.id.btnFilterAll)

        setupButtons()
        setupLogCallback()
        refreshLogs()
    }

    private fun setupButtons() {
        btnClear.setOnClickListener {
            allLogs.clear()
            logTextView.text = ""
        }

        btnRefresh.setOnClickListener {
            refreshLogs()
        }

        btnFilterInfo.setOnClickListener {
            currentFilter = LogLevel.INFO
            updateFilterButtons()
            displayLogs()
        }

        btnFilterWarning.setOnClickListener {
            currentFilter = LogLevel.WARNING
            updateFilterButtons()
            displayLogs()
        }

        btnFilterError.setOnClickListener {
            currentFilter = LogLevel.ERROR
            updateFilterButtons()
            displayLogs()
        }

        btnFilterAll.setOnClickListener {
            currentFilter = null
            updateFilterButtons()
            displayLogs()
        }

        updateFilterButtons()
    }

    private fun updateFilterButtons() {
        // Reset all button backgrounds
        btnFilterInfo.alpha = 0.6f
        btnFilterWarning.alpha = 0.6f
        btnFilterError.alpha = 0.6f
        btnFilterAll.alpha = 0.6f

        // Highlight active filter
        when (currentFilter) {
            LogLevel.INFO -> btnFilterInfo.alpha = 1.0f
            LogLevel.WARNING -> btnFilterWarning.alpha = 1.0f
            LogLevel.ERROR -> btnFilterError.alpha = 1.0f
            null -> btnFilterAll.alpha = 1.0f
        }
    }

    private fun setupLogCallback() {
        logManager.setOnNewLogCallback { logEntry ->
            allLogs.add(logEntry)
            // Keep only last 1000 logs to prevent memory issues
            if (allLogs.size > 1000) {
                allLogs.removeAt(0)
            }
            displayLogs()
        }
    }

    private fun refreshLogs() {
        val retrievedLogs = logManager.retrieveLogs()
        allLogs.addAll(retrievedLogs)
        // Keep only last 1000 logs
        if (allLogs.size > 1000) {
            allLogs.removeAll(allLogs.take(allLogs.size - 1000))
        }
        displayLogs()
    }

    private fun displayLogs() {
        val filteredLogs = if (currentFilter != null) {
            allLogs.filter { it.type == currentFilter }
        } else {
            allLogs
        }

        val logText = StringBuilder()
        filteredLogs.forEach { logEntry ->
            val levelColor = when (logEntry.type) {
                LogLevel.INFO -> "[INFO]"
                LogLevel.WARNING -> "[WARN]"
                LogLevel.ERROR -> "[ERROR]"
            }
            logText.append("${logEntry.date_time} $levelColor ${logEntry.name}: ${logEntry.log}\n")
        }

        logTextView.text = logText.toString()

        // Auto-scroll to bottom
        logTextView.post {
            val scrollView = view?.findViewById<ScrollView>(R.id.scrollView)
            scrollView?.fullScroll(View.FOCUS_DOWN)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
//        logManager.setOnNewLogCallback(null)
    }
}
