package com.signagex.ai.utils

import java.text.SimpleDateFormat
import java.util.*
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

    private val logQueue = ArrayDeque<LogEntry>()
    private val queueLock = Any()
    @Volatile private var onNewLogCallback: ((LogEntry) -> Unit)? = null

    // Add a log entry to the queue
    fun addLog(action: String, log: String, type: LogLevel, name: String) {
        val logEntry = LogEntry(
            action = action.take(128),
            log = log.take(2048),
            name = name.take(128),
            type = type,
            date_time = getCurrentDateTime(),
            sender = "android"
        )
        synchronized(queueLock) {
            if (logQueue.size >= 200) logQueue.removeFirst()
            logQueue.addLast(logEntry)
        }
        onNewLogCallback?.invoke(logEntry) // Notify observers
        // SGX-046: Removed retrieveLogs() call — it was draining the queue immediately,
        // causing sendPendingLogsToMqtt() to always find an empty queue.
    }


    fun retrieveLogs(): List<LogEntry> = synchronized(queueLock) {
        val logs = logQueue.toList()
        logQueue.clear()
        logs
    }

    fun setOnNewLogCallback(callback: (LogEntry) -> Unit) {
        onNewLogCallback = callback
    }

    // Get the current date and time formatted for logs
     fun getCurrentDateTime(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    }
}
