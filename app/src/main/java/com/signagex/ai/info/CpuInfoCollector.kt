package com.signagex.ai.info

import android.os.Build
import android.os.Debug
import android.util.Log
import com.signagex.ai.data.model.CpuInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileReader

class CpuInfoCollector {

    companion object {
        private const val TAG = "CpuInfoCollector"
        private const val PATH_CPU_INFO = "/proc/cpuinfo"
    }

    fun getCpuInformation(): CpuInfo {
        val cpuArchitecture = Build.CPU_ABI
        val processor = Build.HARDWARE
        val coreCount = getCpuCoreCount()

        return CpuInfo(
            architecture = cpuArchitecture,
            processor = processor,
            coreCount = coreCount
        )
    }

    private fun getCpuCoreCount(): Int {
        return try {
            BufferedReader(FileReader(PATH_CPU_INFO)).use { reader ->
                reader.readLines().count { it.startsWith("processor") }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get CPU core count", e)
            0
        }
    }

    fun getDetailedCpuInfo(): JSONObject {
        val jsonObject = JSONObject()
        val cpuInfoArray = JSONArray()
        val cpuInfoFile = File(PATH_CPU_INFO)

        if (!cpuInfoFile.exists()) {
            jsonObject.put("error", "cpuinfo file does not exist")
            return jsonObject
        }

        try {
            val cpuInfoString = cpuInfoFile.readText()
            val processors = cpuInfoString.split("\n\n")

            for (processor in processors) {
                val processorJson = parseProcessorInfo(processor)
                if (processorJson.length() > 0) {
                    cpuInfoArray.put(processorJson)
                }
            }
            jsonObject.put("cpu_detailed_information", cpuInfoArray)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read or parse cpuinfo file", e)
            jsonObject.put("error", "Failed to read or parse cpuinfo file")
        }

        return jsonObject
    }

    private fun parseProcessorInfo(processor: String): JSONObject {
        val processorJson = JSONObject()
        val lines = processor.split("\n")

        for (line in lines) {
            if (line.isBlank()) break

            val parts = line.split(":", limit = 2)
            if (parts.size == 2) {
                val key = parts[0].trim().replace(" ", "_")
                val value = parts[1].trim()
                processorJson.put(key, value)
            }
        }

        return processorJson
    }

    fun getCpuUsage(): Double {
        val processCpuTimeMillis = Debug.threadCpuTimeNanos() / 1_000_000.0
        val appCpuTimeMillis = Debug.threadCpuTimeNanos() / 1_000_000.0
        return if (processCpuTimeMillis > 0) {
            (appCpuTimeMillis / processCpuTimeMillis) * 100
        } else {
            0.0
        }
    }
}
