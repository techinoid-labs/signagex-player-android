package com.signagex.ai

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.signagex.ai.data.model.BatteryInfo
import com.signagex.ai.data.model.CpuInfo
import com.signagex.ai.data.model.DeviceResolution
import com.signagex.ai.data.model.LocationFix
import com.signagex.ai.data.model.MemoryInfo
import com.signagex.ai.data.model.StorageInfo
import com.signagex.ai.data.state.PlayerStateKeys
import com.signagex.ai.data.state.PlayerStateStore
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
import com.signagex.ai.utils.TimeFormats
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
    private val playerStateStore = PlayerStateStore(context)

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

    /** The resolved position, with source and accuracy. Null when nothing is available. */
    fun getLocationFix(): LocationFix? = locationCollector.resolve()

    fun getLocation(callback: (Double?, Double?) -> Unit) {
        val fix = locationCollector.resolve()
        callback(fix?.latitude, fix?.longitude)
    }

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

        // SGX-050: Location is now resolved synchronously from last-known fixes, so the
        // CountDownLatch that used to guard the async Play Services callback is gone. That
        // latch always timed out in production anyway — the callback fired immediately with
        // (null, null) because the collector rejected the Service context.
        val locationFix = locationCollector.resolve()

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

        val now = System.currentTimeMillis()

        return JSONObject().apply {
            put("action", PlayerStateKeys.ACTION_PLAYER_DETAILS)
            put("mac_address", macAddressList)
            put("sender", "android")
            put("android_version", androidVersion)
            put("webview_version", webViewVersion)
            // Legacy key, left exactly as it was: org.json stringifies the Date via
            // toString(), so this carries a locale-dependent "Thu Aug 27 16:19:46 GMT+05:00
            // 2026". Changing it could break a backend that already parses that shape, so
            // last_seen_at below carries the same instant in ISO-8601 UTC instead.
            put("last_seen", Date(now))
            put(PlayerStateKeys.LAST_SEEN_AT, TimeFormats.iso(now))
            put("device_model", deviceModel)
            put("network_name", networkName)
            put("system_version", systemVersion)
            put("player_version", playerVersion)
            put("time_zone", timeZone)
            put("last_ip_address", lastIpAddress)
            // Flat coordinates kept for the existing CMS consumer. Null when no fix is
            // resolvable — which, before SGX-050, was every device.
            putLocation(this, locationFix)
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
            // SGX-050: content lifecycle timestamps. Merged into the connect-time snapshot
            // (not only pushed on change) so a backend restart or a dropped retained message
            // cannot leave the CMS columns blank until the next content change.
            mergeContentState(this)
        }
    }

    /**
     * Copies the persisted content-state fields into [target].
     *
     * Shared by the `player_details` snapshot and the `player_state` change event so the
     * two can never disagree about the shape of these fields.
     */
    fun mergeContentState(target: JSONObject): JSONObject {
        // Left out while a publish is held (see HeldPlaylist.reportableContentState).
        val held = !com.signagex.ai.data.repository.SharedPrefsHelper(context)
            .getString(com.signagex.ai.data.state.HeldPlaylist.PREF_HELD_PLAYLIST).isNullOrEmpty()
        val state = com.signagex.ai.data.state.HeldPlaylist
            .reportableContentState(playerStateStore.toJson(), held)
        for (key in state.keys()) target.put(key, state.get(key))
        return target
    }

    /**
     * Writes the position as two flat numbers, under the keys the CMS already reads.
     *
     * Explicit JSON nulls rather than omitted keys: the CMS needs to tell "this player cannot
     * locate itself" apart from "this build does not report location".
     */
    private fun putLocation(target: JSONObject, fix: LocationFix?): JSONObject = target.apply {
        put(PlayerStateKeys.LATITUDE, fix?.latitude ?: JSONObject.NULL)
        put(PlayerStateKeys.LONGITUDE, fix?.longitude ?: JSONObject.NULL)
    }

    /**
     * The lightweight change event: just enough for the CMS to update the content columns.
     *
     * Location is included because it is resolved from cache here — no network, no blocking —
     * and it is the field most likely to arrive late on a GPS-less box.
     */
    fun collectPlayerState(): JSONObject = JSONObject().apply {
        put("action", PlayerStateKeys.ACTION_PLAYER_STATE)
        put("sender", "android")
        put(PlayerStateKeys.LAST_SEEN_AT, TimeFormats.nowIso())
        putLocation(this, locationCollector.resolve())
        mergeContentState(this)
    }

    /** Blocking IP-geolocation refresh. IO dispatcher only — see [LocationInfoCollector]. */
    fun refreshIpGeolocation() = locationCollector.refreshIpGeolocation()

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
