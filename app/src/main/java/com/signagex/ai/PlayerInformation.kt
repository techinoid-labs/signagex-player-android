package com.signagex.ai

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.signagex.ai.data.model.BatteryInfo
import com.signagex.ai.data.model.CpuInfo
import com.signagex.ai.data.model.DeviceResolution
import com.signagex.ai.data.model.MemoryInfo
import com.signagex.ai.data.model.StorageInfo
import com.signagex.ai.info.BatteryInfoCollector
import com.signagex.ai.info.CameraInfoCollector
import com.signagex.ai.info.CpuInfoCollector
import com.signagex.ai.info.DeviceInfoCollector
import com.signagex.ai.info.HardwareInfoCollector
import com.signagex.ai.info.LocationInfoCollector
import com.signagex.ai.info.MemoryInfoCollector
import com.signagex.ai.info.NetworkInfoCollector
import com.signagex.ai.info.StorageInfoCollector
import com.signagex.ai.info.TimeInfoCollector
import com.signagex.ai.info.VersionInfoCollector
import org.json.JSONObject
import java.util.Date

class PlayerInformation(private val context: Context) {

    private val versionCollector = VersionInfoCollector(context)
    private val timeCollector = TimeInfoCollector(context)
    private val deviceCollector = DeviceInfoCollector(context)
    private val networkCollector = NetworkInfoCollector(context)
    private val locationCollector = LocationInfoCollector(context)
    private val cpuCollector = CpuInfoCollector()
    private val memoryCollector = MemoryInfoCollector(context)
    private val storageCollector = StorageInfoCollector()
    private val batteryCollector = BatteryInfoCollector(context)
    private val hardwareCollector = HardwareInfoCollector(context)
    private val cameraCollector = CameraInfoCollector(context)

    fun getAndroidVersion(): String = versionCollector.getAndroidVersion()

    fun getWebViewVersion(): String = versionCollector.getWebViewVersion()

    fun getPlayerVersion(): String = versionCollector.getPlayerVersion()

    fun getSystemVersion(): String = versionCollector.getSystemVersion()

    fun getTimeZone(): String = timeCollector.getTimeZone()

    fun updateLastSeen() = timeCollector.updateLastSeen()

    fun getLastSeen(): Date? = timeCollector.getLastSeen()

    fun getDeviceModel(): String? = deviceCollector.getDeviceModel()

    fun getDeviceResolution(): DeviceResolution = deviceCollector.getDeviceResolution()

    fun getNetworkName(): String? = networkCollector.getNetworkName()

    fun getLastIPAddress(): String? = networkCollector.getLastIPAddress()

    fun getListOfMacAddresses() = networkCollector.getListOfMacAddresses()

    fun getMacAddress(interfaceName: String): String = networkCollector.getMacAddress(interfaceName)

    fun mac(): String = networkCollector.mac()

    fun getLocation(callback: (Double?, Double?) -> Unit) = locationCollector.getLocation(callback)

    fun getCpuInformation(): CpuInfo = cpuCollector.getCpuInformation()

    fun getDetailedCpuInfo() = cpuCollector.getDetailedCpuInfo()

    fun getCpuUsage(): Double = cpuCollector.getCpuUsage()

    fun getMemoryInfo(): MemoryInfo = memoryCollector.getMemoryInfo()

    fun getRAMInfo(): String = memoryCollector.getRAMInfo()

    fun getStorageInfo(): StorageInfo = storageCollector.getStorageInfo()

    fun getBatteryInfo(): BatteryInfo = batteryCollector.getBatteryInfo()

    fun getHardwareDetails(): JSONObject {
        val storageInfo = getStorageInfo()
        val ramInfo = getRAMInfo()
        return hardwareCollector.getHardwareDetails(storageInfo, ramInfo)
    }

    @SuppressLint("ObsoleteSdkInt")
    fun collectPlayerInformation(): JSONObject {
        val macAddressList = getListOfMacAddresses()
        val androidVersion = getAndroidVersion()
        val webViewVersion = getWebViewVersion()
        val deviceModel = getDeviceModel()
        val networkName = getNetworkName()
        val systemVersion = getSystemVersion()
        val playerVersion = getPlayerVersion()
        val timeZone = getTimeZone()
        val lastIpAddress = getLastIPAddress()

        // SGX-005: Properly await async location callback instead of using hardcoded coordinates.
        // Uses a CountDownLatch to block until the callback fires (or 5s timeout as safety net).
        var latitude: Double? = null
        var longitude: Double? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        getLocation { lat, long ->
            latitude = lat
            longitude = long
            latch.countDown()
        }
        // Wait up to 5 seconds for the location callback; if it doesn't fire, lat/lng stay null
        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)

        val cpuInfo = getCpuInformation()
        val memoryInfo = getMemoryInfo()
        val batteryInfo = getBatteryInfo()
        val cpuUsage = getCpuUsage()
        val cpuDetailedInfo = getDetailedCpuInfo()
        val hardwareDetails = getHardwareDetails()
        val storageInfo = getStorageInfo()
        val ramInfo = getRAMInfo()
        val deviceResolution = getDeviceResolution()

        val cameraDetails = StringBuilder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cameraCollector.getCameraDetails { logMessage ->
                cameraDetails.append(logMessage).append("\n")
            }
        }

        return JSONObject().apply {
            put("action", "player_details")
            put("mac_address", macAddressList)
            put("sender", "android")
            put("android_version", androidVersion)
            put("webview_version", webViewVersion)
            put("last_seen", Date(System.currentTimeMillis()))
            put("device_model", deviceModel)
            put("network_name", networkName)
            put("system_version", systemVersion)
            put("player_version", playerVersion)
            put("time_zone", timeZone)
            put("last_ip_address", lastIpAddress)
            // Null when location is unavailable or permission is denied
            if (latitude != null) put("latitude", latitude) else put("latitude", JSONObject.NULL)
            if (longitude != null) put("longitude", longitude) else put("longitude", JSONObject.NULL)
            put("cpu_information", JSONObject().apply {
                put("cpu_architecture", cpuInfo.architecture)
                put("processor", cpuInfo.processor)
                put("count_cores", cpuInfo.coreCount)
            })
            put("memory_information", JSONObject().apply {
                put("total_memory", memoryInfo.totalMemory)
                put("available_memory", memoryInfo.availableMemory)
                put("used_memory", memoryInfo.usedMemory)
            })
            put("battery_information", JSONObject().apply {
                put("battery_percentage", batteryInfo.percentage)
                put("formatted_voltage", batteryInfo.voltage)
                put("formatted_temperature", batteryInfo.temperature)
            })
            put("cpu_usage", cpuUsage)
            put("cpu_detailed_information", cpuDetailedInfo)
            put("hardware_details", hardwareDetails)
            put("storage_info", JSONObject().apply {
                put("total_storage", storageInfo.totalStorage)
                put("available_storage", storageInfo.availableStorage)
            })
            put("ram_info", ramInfo)
            put("device_resolution", JSONObject().apply {
                put("resolution", "(${deviceResolution.width},${deviceResolution.height})")
                put("density", deviceResolution.densityDpi)
            })
            put("camera_details", cameraDetails.toString())
        }
    }

    @Deprecated("Use getAndroidVersion() instead", ReplaceWith("getAndroidVersion()"))
    fun getPlayerVersionInfo(): String = getAndroidVersion()

    @Deprecated("Use getWebViewVersion() instead", ReplaceWith("getWebViewVersion()"))
    fun getWebViewVersion(context: Context): String = getWebViewVersion()

    @Deprecated("Use getPlayerVersion() instead", ReplaceWith("getPlayerVersion()"))
    fun getPlayerVersion(context: Context): String = getPlayerVersion()

    @Deprecated("Use updateLastSeen() instead", ReplaceWith("updateLastSeen()"))
    fun updateLastSeen(context: Context) = updateLastSeen()

    @Deprecated("Use getLastSeen() instead", ReplaceWith("getLastSeen()"))
    fun getLastSeen(context: Context): Date? = getLastSeen()

    @Deprecated("Use getNetworkName() instead", ReplaceWith("getNetworkName()"))
    fun getNetworkName(context: Context): String? = getNetworkName()

    @Deprecated("Use getMemoryInfo() instead", ReplaceWith("getMemoryInfo()"))
    fun getMemoryInfo(context: Context): Triple<Long, Long, Long> {
        val info = getMemoryInfo()
        return Triple(info.totalMemory, info.availableMemory, info.usedMemory)
    }

    @Deprecated("Use getBatteryInfo() instead", ReplaceWith("getBatteryInfo()"))
    fun getBatteryInfo(context: Context): Triple<Float, Float, Float> {
        val info = getBatteryInfo()
        return Triple(info.percentage, info.voltage, info.temperature)
    }

    @Deprecated("Use getCpuInformation() instead", ReplaceWith("getCpuInformation()"))
    fun getCpuInformationLegacy(): Triple<String, String, Int> {
        val info = getCpuInformation()
        return Triple(info.architecture, info.processor, info.coreCount)
    }

    @Deprecated("Use getStorageInfo() instead", ReplaceWith("getStorageInfo()"))
    fun getStorageInfoLegacy(): Pair<String, String> {
        val info = getStorageInfo()
        return Pair(info.totalStorage, info.availableStorage)
    }

    @Deprecated("Use getDeviceResolution() instead", ReplaceWith("getDeviceResolution()"))
    fun getDeviceResolution(context: Context): Triple<Int, Int, Int> {
        val resolution = getDeviceResolution()
        return Triple(resolution.width, resolution.height, resolution.densityDpi)
    }

    @Deprecated("Use getHardwareDetails() instead", ReplaceWith("getHardwareDetails()"))
    fun getHardwareDetail(context: Context): JSONObject = getHardwareDetails()

    @Deprecated("Use getDetailedCpuInfo() instead", ReplaceWith("getDetailedCpuInfo()"))
    fun getReadCpu(): JSONObject = getDetailedCpuInfo()

    @Deprecated("Use collectPlayerInformation() instead", ReplaceWith("collectPlayerInformation()"))
    fun collectPlayerInformation(context: Context): JSONObject = collectPlayerInformation()
}
