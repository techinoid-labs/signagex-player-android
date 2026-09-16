package com.signagex.ai

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.service.MqttClientService
import org.json.JSONObject
import java.io.BufferedReader
import java.io.FileReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ResourceUsageCollector(private val context: Context) {

    private var mqttClientService: MqttClientHelper? = null

    private var successRequests = 0

    private var connectedStartTime = 0L
    private var totalConnectedTime = 0L
    private var appStartTime = System.currentTimeMillis()

    private var isMqttConnected = false

    private var totalRequests = 0
    private var successfulRequests = 0
    private var failedRequests = 0
    private var connectedTime = 0L
    private var disconnectedTime = 0L
    private var isConnected = false
    private var lastUpdateTime = System.currentTimeMillis()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var connectivityManager: ConnectivityManager? = null

    init {
        // Start tracking network connectivity when the object is created
        connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                try {
                    isConnected = true
                    connectedTime += System.currentTimeMillis() - lastUpdateTime // Update connected time
                    lastUpdateTime = System.currentTimeMillis()  // Reset last update time when connection is available
                } catch (e: Exception) {
                    Log.e("ResourceUsageCollector", "Error in onAvailable callback: ${e.message}", e)
                }
            }

            override fun onLost(network: Network) {
                try {
                    isConnected = false
                    disconnectedTime += System.currentTimeMillis() - lastUpdateTime  // Track time when disconnected
                    lastUpdateTime = System.currentTimeMillis()  // Update last update time on disconnection
                } catch (e: Exception) {
                    Log.e("ResourceUsageCollector", "Error in onLost callback: ${e.message}", e)
                }
            }
        }

        // NOTE: registerDefaultNetworkCallback() only exists on API 24+ (Android 7.0).
        // On API 22 (Android 5.1) it throws NoSuchMethodError, which is an Error (not an
        // Exception) — so a `catch (Exception)` will NOT stop the crash. Guard by SDK
        // level, fall back to registerNetworkCallback() (API 21+), and catch Throwable.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connectivityManager?.registerDefaultNetworkCallback(networkCallback!!)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                connectivityManager?.registerNetworkCallback(request, networkCallback!!)
            }
            isConnected = checkNetworkState()
        } catch (t: Throwable) {
            Log.e("ResourceUsageCollector", "Failed to register network callback: ${t.message}", t)
            // Fallback: check network state without callback
            isConnected = checkNetworkState()
        }
    }

    @Suppress("DEPRECATION")
    private fun checkNetworkState(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                // getActiveNetwork() / getNetworkCapabilities() require API 23+.
                val network = connectivityManager?.activeNetwork
                val capabilities = connectivityManager?.getNetworkCapabilities(network)
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            } else {
                // API 21-22: use the legacy (deprecated) API which is available there.
                connectivityManager?.activeNetworkInfo?.isConnected == true
            }
        } catch (t: Throwable) {
            false
        }
    }

    fun cleanup() {
        networkCallback?.let { callback ->
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
                Log.d("ResourceUsageCollector", "Network callback unregistered")
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Failed to unregister network callback: ${e.message}", e)
            }
        }
        networkCallback = null
        connectivityManager = null
    }

    // Update on request success
    fun onRequestSuccess() {
        successfulRequests++
        totalRequests++
    }

    // Update on request failure
    fun onRequestFailure() {
        failedRequests++
        totalRequests++
    }

    fun collectUsageJson(context: Context, mqttClientHelper: MqttClientHelper): String {
        return try {
            val timestamp = try {
                getCurrentTimestamp()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting timestamp: ${e.message}", e)
                ""
            }

            val memoryUsage = try {
                getMemoryUsage()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting memory usage: ${e.message}", e)
                Pair(0, 0)
            }

            val networkTraffic = try {
                getNetworkTraffic()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting network traffic: ${e.message}", e)
                Pair(0L, 0L)
            }

            val diskUsage = try {
                getDiskUsage()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting disk usage: ${e.message}", e)
                Pair(0L, 0L)
            }

            val cpuStats = try {
                getCpuInformation()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting CPU stats: ${e.message}", e)
                Pair(0, 0)
            }

            val systemUptime = try {
                SystemClock.elapsedRealtime() / 1000
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting system uptime: ${e.message}", e)
                0L
            }

            val appUptime = try {
                (System.currentTimeMillis() - getAppStartTime()) / 1000
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting app uptime: ${e.message}", e)
                0L
            }

            val batteryInfo = try {
                getBatteryInfo(context)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting battery info: ${e.message}", e)
                Pair(null, 0)
            }

            val temperature = try {
                getDeviceTemperature()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting temperature: ${e.message}", e)
                null
            }

            val mqttStats = try {
                mqttClientHelper.getMqttStats()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting MQTT stats: ${e.message}", e)
                mapOf(
                    "success_requests" to 0,
                    "failed_requests" to 0,
                    "time_connected_percent" to 0
                )
            }

            // Create the connectivity JSON object properly
            val connectivityJson = try {
                JSONObject().apply {
                    put("successRequests", mqttStats["success_requests"] ?: 0)
                    put("failedRequests", mqttStats["failed_requests"] ?: 0)
                    put("timeConnectedPercent", mqttStats["time_connected_percent"] ?: 0)
                }
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error creating connectivity JSON: ${e.message}", e)
                JSONObject().apply {
                    put("successRequests", 0)
                    put("failedRequests", 0)
                    put("timeConnectedPercent", 0)
                }
            }

            val resourceUsageJson = try {
                JSONObject().apply {
                    put("memory", JSONObject().apply {
                        put("free", memoryUsage.first)
                        put("used", memoryUsage.second)
                    })
                    put("networkTraffic", JSONObject().apply {
                        put("inKB", networkTraffic.first)
                        put("outKB", networkTraffic.second)
                    })
                    put("connectivity", connectivityJson)
                    put("disk", JSONObject().apply {
                        put("free", diskUsage.first)
                        put("used", diskUsage.second)
                    })
                    put("cpu", JSONObject().apply {
                        put("idlePercent", cpuStats.first)
                        put("usedPercent", cpuStats.second)
                    })
                    put("uptime", JSONObject().apply {
                        put("system", systemUptime)
                        put("app", appUptime)
                    })
                    put("battery", JSONObject().apply {
                        put("time_charging", batteryInfo.first ?: 0)
                        put("level", batteryInfo.second)
                    })
                    put("temperature", JSONObject().apply {
                        if (temperature != null) put("value", temperature) else put("value", JSONObject.NULL)
                    })
                }
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error creating resource usage JSON: ${e.message}", e)
                JSONObject()
            }

            try {
                JSONObject().apply {
                    put("action", "resource_usage")
                    put("timestamp", timestamp)
                    put("resourceUsage", resourceUsageJson)
                }.toString()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error creating final JSON: ${e.message}", e)
                "{\"action\":\"resource_usage\",\"error\":\"Failed to collect data\"}"
            }
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Fatal error in collectUsageJson: ${e.message}", e)
            "{\"action\":\"resource_usage\",\"error\":\"Fatal error occurred\"}"
        }
    }





    // Get system uptime ( time since boot)
    fun getSystemUptime(): Long {
        return SystemClock.elapsedRealtime() / 1000  // In seconds
    }

    // Get app uptime (time since app started)
    fun getAppStartTime(): Long {
        // SGX-035: Previously this returned System.currentTimeMillis() every call,
        // making app uptime always 0. Return the stored start time instead.
        return appStartTime
    }

    // Get battery information (charging status and battery level)
    @SuppressLint("MissingPermission")
    fun getBatteryInfo(context: Context): Pair<Int?, Int> {
        return try {
            val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                ?: return Pair(null, 0)
            
            val batteryLevel = try {
                batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting battery level: ${e.message}", e)
                0
            }

            val chargeCounter = try {
                batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting charge counter: ${e.message}", e)
                Int.MIN_VALUE
            }

            val currentNow = try {
                batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting current: ${e.message}", e)
                Int.MIN_VALUE
            }

            if (chargeCounter != Int.MIN_VALUE && currentNow != Int.MIN_VALUE && currentNow != 0) {
                try {
                    val timeRemainingMinutes = (chargeCounter.toFloat() / currentNow.toFloat()) * 60
                    return Pair(timeRemainingMinutes.toInt(), batteryLevel)
                } catch (e: Exception) {
                    Log.e("ResourceUsageCollector", "Error calculating battery time: ${e.message}", e)
                }
            }

            Pair(chargeCounter.takeIf { it != Int.MIN_VALUE }, batteryLevel)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Error in getBatteryInfo: ${e.message}", e)
            Pair(null, 0)
        }
    }



    // SGX-028: One-time failure flag prevents repeated SELinux AVC denials (~36/hr on enforcing devices).
    // Returns null when temperature is unavailable instead of 0.0f (misleading).
    private var temperatureUnavailable = false

    fun getDeviceTemperature(): Float? {
        if (temperatureUnavailable) return null
        return try {
            val reader = BufferedReader(FileReader("/sys/class/thermal/thermal_zone0/temp"))
            val temp = reader.readLine().toFloat() / 1000
            reader.close()
            temp
        } catch (e: Exception) {
            temperatureUnavailable = true  // Stop retrying to avoid SELinux AVC log spam
            Log.w("Temperature", "Temperature reading unavailable (SELinux or hardware): ${e.message}")
            null
        }
    }




    // Function to calculate and return connectivity data as a map
    private fun getConnectivityData(): Map<String, Any> {
        val totalTime = System.currentTimeMillis() - lastUpdateTime + connectedTime + disconnectedTime
        val timeConnected = connectedTime

        val timeConnectedPercent = if (totalTime > 0) {
            ((timeConnected * 100) / totalTime).toInt()
        } else {
            0
        }

        return mapOf(
            "success_requests" to successfulRequests,
            "failed_requests" to failedRequests,
            "time_connected_percent" to getTimeConnectedPercent()
        )
    }

    // Function to get current timestamp in ISO 8601 format
    private fun getCurrentTimestamp(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.getDefault())
        return sdf.format(Date())
    }

    // Function to get memory usage (free and used)
    private fun getMemoryUsage(): Pair<Int, Int> {
        return try {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return Pair(0, 0)
            val memoryInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)

            val freeMB = (memoryInfo.availMem / 1024 / 1024).toInt()
            val totalMB = (memoryInfo.totalMem / 1024 / 1024).toInt()
            val usedMB = totalMB - freeMB

            Pair(freeMB, usedMB)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Error in getMemoryUsage: ${e.message}", e)
            Pair(0, 0)
        }
    }

    // Function to get network traffic (incoming and outgoing in KB)
    private fun getNetworkTraffic(): Pair<Long, Long> {
        return try {
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            // Check for invalid values (TrafficStats returns -1 if not supported)
            val rxKB = if (rx != TrafficStats.UNSUPPORTED.toLong()) rx / 1024 else 0L
            val txKB = if (tx != TrafficStats.UNSUPPORTED.toLong()) tx / 1024 else 0L
            Pair(rxKB, txKB)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Error in getNetworkTraffic: ${e.message}", e)
            Pair(0L, 0L)
        }
    }

    // Function to get disk usage (free and used in KB)
    private fun getDiskUsage(): Pair<Long, Long> {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val blockSize = stat.blockSizeLong
            val totalBlocks = stat.blockCountLong
            val availableBlocks = stat.availableBlocksLong

            val totalKB = (totalBlocks * blockSize) / 1024
            val freeKB = (availableBlocks * blockSize) / 1024
            val usedKB = totalKB - freeKB

            Pair(freeKB, usedKB)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Error in getDiskUsage: ${e.message}", e)
            Pair(0L, 0L)
        }
    }

    fun getCpuInformation(): Pair<Int, Int> {
        return try {
            var cpuUsage: Pair<Long, Long> = Pair(0L, 0L)

            try {
                // Get CPU usage from /proc/stat or other system APIs
                cpuUsage = getCpuUsage()
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error getting CPU usage: ${e.message}", e)
                cpuUsage = Pair(0L, 0L)
            }

            // Calculate the CPU usage percentage
            val (idleTime, usedTime) = cpuUsage
            val usedPercent = if (usedTime + idleTime > 0) {
                try {
                    ((usedTime * 100) / (usedTime + idleTime)).toInt()
                } catch (e: Exception) {
                    Log.e("ResourceUsageCollector", "Error calculating used percent: ${e.message}", e)
                    0
                }
            } else {
                0
            }

            // Calculate idle percentage
            val idlePercent = if (usedTime + idleTime > 0) {
                try {
                    ((idleTime * 100) / (usedTime + idleTime)).toInt()
                } catch (e: Exception) {
                    Log.e("ResourceUsageCollector", "Error calculating idle percent: ${e.message}", e)
                    0
                }
            } else {
                0
            }

            // Debugging logs to check what's being returned
            Log.d("CPU Info", "Idle Time: $idleTime, Used Time: $usedTime")
            Log.d("CPU Info", "Idle Percent: $idlePercent, Used Percent: $usedPercent")

            // Return CPU usage as Pair (idle percent, used percent)
            Pair(idlePercent, usedPercent)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Fatal error in getCpuInformation: ${e.message}", e)
            Pair(0, 0)
        }
    }


    private fun getCpuUsage(): Pair<Long, Long> {
        return try {
            // Read the initial CPU stats
            val initialStats = getCpuStats() ?: return Pair(0L, 0L)

            // Sleep for 1 second to capture changes in CPU usage
            try {
                Thread.sleep(1000)
            } catch (e: InterruptedException) {
                Log.e("ResourceUsageCollector", "Thread interrupted during CPU measurement: ${e.message}", e)
                Thread.currentThread().interrupt()
                return Pair(0L, 0L)
            }

            // Read the final CPU stats after the sleep
            val finalStats = getCpuStats() ?: return Pair(0L, 0L)

            // Calculate the difference in total time and idle time
            val totalTime = try {
                (finalStats["total"] ?: 0L) - (initialStats["total"] ?: 0L)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error calculating total time: ${e.message}", e)
                0L
            }

            val idleTime = try {
                (finalStats["idle"] ?: 0L) - (initialStats["idle"] ?: 0L)
            } catch (e: Exception) {
                Log.e("ResourceUsageCollector", "Error calculating idle time: ${e.message}", e)
                0L
            }

            // The used time is the difference between total time and idle time
            val usedCpuTime = totalTime - idleTime

            // Return the idle and used time as a Pair
            Pair(idleTime, usedCpuTime)
        } catch (e: Exception) {
            Log.e("ResourceUsageCollector", "Error in getCpuUsage: ${e.message}", e)
            Pair(0L, 0L)
        }
    }

    private fun getCpuStats(): Map<String, Long>? {
        val cpuStats = mutableMapOf<String, Long>()
        try {
            val reader = BufferedReader(FileReader("/proc/stat"))
            val line = reader.readLine()
            reader.close()

            // Log the raw data being read from /proc/stat
            Log.d("CPU Stats", "Raw CPU Stat Line: $line")

            // SGX-029: Use whitespace-split regex instead of single-space split.
            // /proc/stat uses double spaces after "cpu" (e.g. "cpu  4302170 66811 ..."),
            // so split(" ") produced ["cpu", "", "4302170", ...] shifting all values by one index.
            val parts = line.trim().split("\\s+".toRegex())

            // Ensure we are getting the expected number of parts (10 values)
            if (parts.size < 10) {
                Log.e("CPU Stats", "Insufficient data in /proc/stat")
                return null
            }

            val userTime = parts[1].toLongOrNull() ?: 0
            val niceTime = parts[2].toLongOrNull() ?: 0
            val systemTime = parts[3].toLongOrNull() ?: 0
            val idleTime = parts[4].toLongOrNull() ?: 0
            val iowaitTime = parts[5].toLongOrNull() ?: 0
            val irqTime = parts[6].toLongOrNull() ?: 0
            val softirqTime = parts[7].toLongOrNull() ?: 0
            val stealTime = parts[8].toLongOrNull() ?: 0
            val guestTime = parts[9].toLongOrNull() ?: 0
            val guestNiceTime = parts.getOrNull(10)?.toLongOrNull() ?: 0

            // SGX-036: Include idleTime in totalTime. Previously idleTime was excluded,
            // causing idle% + used% != 100% (e.g. idle=6550%, used=-6450%).
            val totalTime = userTime + niceTime + systemTime + idleTime + iowaitTime + irqTime + softirqTime + stealTime + guestTime + guestNiceTime

            // Log intermediate calculations
            Log.d("CPU Stats", "User Time: $userTime, Nice Time: $niceTime, System Time: $systemTime, Idle Time: $idleTime")
            Log.d("CPU Stats", "Total Time: $totalTime")

            // Calculate used time (non-idle time)
            val usedTime = totalTime - idleTime

            // Log final results
            Log.d("CPU Stats", "Final CPU Stats - Total: $totalTime, Idle: $idleTime, Used: $usedTime")

            cpuStats["total"] = totalTime
            cpuStats["idle"] = idleTime
            cpuStats["used"] = usedTime

        } catch (e: Exception) {
            e.printStackTrace()
            Log.e("CPU Stats", "Error reading CPU stats: ${e.message}")
            return null
        }
        return cpuStats
    }

    fun getTimeConnectedPercent(): Int {
        val now = System.currentTimeMillis()
        val currentConnected = if (isMqttConnected) now - connectedStartTime else 0L
        val totalTime = now - appStartTime
        return if (totalTime > 0)
            (((totalConnectedTime + currentConnected).toDouble() / totalTime) * 100).toInt()
        else 0
    }









}
