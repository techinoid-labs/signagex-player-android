package com.signagex.ai.info

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.signagex.ai.data.model.MemoryInfo
import java.io.File

class MemoryInfoCollector(private val context: Context) {

    companion object {
        private const val TAG = "MemoryInfoCollector"
        private const val PATH_MEM_INFO = "/proc/meminfo"
    }

    fun getMemoryInfo(): MemoryInfo {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val totalMemory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            memoryInfo.totalMem
        } else {
            Runtime.getRuntime().totalMemory()
        }

        val availableMemory = memoryInfo.availMem
        val usedMemory = totalMemory - availableMemory

        return MemoryInfo(
            totalMemory = totalMemory,
            availableMemory = availableMemory,
            usedMemory = usedMemory
        )
    }

    fun getRAMInfo(): String {
        return try {
            File(PATH_MEM_INFO).bufferedReader().useLines { lines ->
                val parts = lines.first().trim().split(Regex("\\s+"))
                "${parts[1]} KB"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get RAM info", e)
            "Unknown"
        }
    }
}
