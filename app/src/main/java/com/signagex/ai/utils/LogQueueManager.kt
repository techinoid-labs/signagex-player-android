package com.signagex.ai.utils

import android.util.Log
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Singleton


// Enum for log levels
enum class LogLevel {
    INFO,
    WARNING,
    ERROR
}

data class LogEntry(
    val action: String,
    val log: String,
    val name: String,
    val type: LogLevel,
    val date_time: String,
    val sender: String
)

@Singleton
class LogQueueManager {

    private val logQueue: ConcurrentLinkedQueue<LogEntry> = ConcurrentLinkedQueue()
    private var onNewLogCallback: ((LogEntry) -> Unit)? = null

    // Add a log entry to the queue
    fun addLog(action: String, log: String, type: LogLevel, name: String) {
        val logEntry = LogEntry(
            action = action,
            log = log,
            name = name,
            type = type,
            date_time = getCurrentDateTime(),
            sender = "android"
        )
        logQueue.add(logEntry)
        onNewLogCallback?.invoke(logEntry) // Notify observers
        Log.d("LogQueueManager", "Log added: $logEntry")
        // SGX-046: Removed retrieveLogs() call — it was draining the queue immediately,
        // causing sendPendingLogsToMqtt() to always find an empty queue.
    }


    fun retrieveLogs(): List<LogEntry> {
        val logs = mutableListOf<LogEntry>()
        while (logQueue.isNotEmpty()) {
            logQueue.poll()?.let { logs.add(it) }
            Log.d("LogQueueManager", "Log retrieved: $logs")
        }
        return logs
    }

    fun setOnNewLogCallback(callback: (LogEntry) -> Unit) {
        onNewLogCallback = callback
    }

    // Get the current date and time formatted for logs
     fun getCurrentDateTime(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    }
}
