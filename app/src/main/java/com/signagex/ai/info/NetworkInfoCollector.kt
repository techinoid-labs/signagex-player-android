package com.signagex.ai.info

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.IOException
import java.net.NetworkInterface
import com.signagex.ai.utils.Utils
import java.security.MessageDigest
import java.util.Locale

class NetworkInfoCollector(private val context: Context) {

    companion object {
        private const val TAG = "NetworkInfoCollector"
        private const val DEFAULT_MAC_ADDRESS = "2B:3B:4B:6B:7B:8B"
        private const val DEFAULT_MAC_ADDRESS_PLACEHOLDER = "00:00:00:00:00:00"
        private const val INVALID_MAC_ANDROID_10 = "02:00:00:00:00:00"
        private const val PATH_NETWORK_INTERFACES = "/sys/class/net"
        private const val PATH_MAC_ADDRESS = "/sys/class/net/%s/address"
        private val NETWORK_INTERFACE_PREFIXES = listOf("wlan", "eth0")

        private val ROOT_PATHS = arrayOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su",
            "/su/bin/su"
        )
    }

    fun getNetworkName(): String? {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            getNetworkNameModern(connectivityManager)
        } else {
            getNetworkNameLegacy(connectivityManager)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun getNetworkNameModern(connectivityManager: ConnectivityManager): String? {
        val network = connectivityManager.activeNetwork ?: return null
        val networkCapabilities = connectivityManager.getNetworkCapabilities(network) ?: return null

        return when {
            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun getNetworkNameLegacy(connectivityManager: ConnectivityManager): String? {
        val activeNetwork: NetworkInfo? = connectivityManager.activeNetworkInfo
        return activeNetwork?.typeName
    }

    fun getLastIPAddress(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .filter { !it.isLoopbackAddress && it.hostAddress?.indexOf(':') ?: -1 < 0 }
                .mapNotNull { it.hostAddress }.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get IP address", e)
            null
        }
    }

    fun getListOfMacAddresses(): JSONObject {
        val macAddresses = JSONArray()
        val isRooted = isDeviceRooted()

        if (isRooted) {
            addMacAddressesFromFiles(macAddresses)
        } else {
            addMacAddressesForNonRooted(macAddresses)
        }

        // If no valid MAC address (e.g. Fire TV Stick), add device UUID for device identification
        if (!hasValidMacAddress(macAddresses)) {
            val uuidEntry = JSONObject().apply {
                put("interface", "uuid")
                put("mac", Utils.getOrCreateDeviceUuid(context))
            }
            macAddresses.put(uuidEntry)
            Log.d(TAG, "No valid MAC address; using device UUID for device details")
        }

        return JSONObject().apply {
            put("macAddress", macAddresses)
            put("platform", "android")
        }
    }

    /**
     * Returns true if the array contains at least one valid MAC (not placeholder, not Android 10+ invalid, not default fallback).
     */
    private fun hasValidMacAddress(macAddresses: JSONArray): Boolean {
        for (i in 0 until macAddresses.length()) {
            val obj = macAddresses.optJSONObject(i) ?: continue
            val mac = obj.optString("mac", "").trim()
            if (mac.isNotEmpty() &&
                mac != DEFAULT_MAC_ADDRESS_PLACEHOLDER &&
                mac != INVALID_MAC_ANDROID_10 &&
                mac != DEFAULT_MAC_ADDRESS
            ) {
                return true
            }
        }
        return false
    }

    private fun addMacAddressesFromFiles(macAddresses: JSONArray) {
        val netDir = File(PATH_NETWORK_INTERFACES)
        val interfaceFiles = netDir.listFiles()

        if (interfaceFiles != null) {
            for (interfaceFile in interfaceFiles) {
                val interfaceName = interfaceFile.name
                if (shouldIncludeNetworkInterface(interfaceName)) {
                    val macAddress = readMacAddress(interfaceName)
                    if (macAddress != DEFAULT_MAC_ADDRESS_PLACEHOLDER && macAddress != INVALID_MAC_ANDROID_10) {
                        val macObject = JSONObject().apply {
                            put("interface", interfaceName)
                            put("mac", macAddress)
                        }
                        macAddresses.put(macObject)
                    }
                }
            }
        }
    }

    private fun addMacAddressesForNonRooted(macAddresses: JSONArray) {
        val deviceId = getDeviceUniqueId()
        val deviceMacObject = JSONObject().apply {
            put("interface", "device_id")
            put("mac", deviceId)
        }
        macAddresses.put(deviceMacObject)

        val wifiMac = getWifiMacAddress()
        if (wifiMac != null && wifiMac != INVALID_MAC_ANDROID_10 && wifiMac != DEFAULT_MAC_ADDRESS_PLACEHOLDER) {
            val wifiMacObject = JSONObject().apply {
                put("interface", "wifi")
                put("mac", wifiMac)
            }
            macAddresses.put(wifiMacObject)
        }

        val networkInterfaceMac = getMacFromNetworkInterface()
        if (networkInterfaceMac != null && networkInterfaceMac != INVALID_MAC_ANDROID_10 && networkInterfaceMac != DEFAULT_MAC_ADDRESS_PLACEHOLDER) {
            val netMacObject = JSONObject().apply {
                put("interface", "network_interface")
                put("mac", networkInterfaceMac)
            }
            macAddresses.put(netMacObject)
        }
    }

    private fun shouldIncludeNetworkInterface(interfaceName: String): Boolean {
        return NETWORK_INTERFACE_PREFIXES.any { interfaceName.startsWith(it) }
    }

    private fun readMacAddress(interfaceName: String): String {
        val macFile = File(String.format(Locale.US, PATH_MAC_ADDRESS, interfaceName))
        if (!macFile.exists()) {
            return DEFAULT_MAC_ADDRESS_PLACEHOLDER
        }

        return try {
            BufferedReader(FileReader(macFile)).use { reader ->
                reader.readLine()?.uppercase(Locale.getDefault()) ?: DEFAULT_MAC_ADDRESS_PLACEHOLDER
            }
        } catch (e: IOException) {
            Log.e(TAG, "Failed to read MAC address for $interfaceName", e)
            DEFAULT_MAC_ADDRESS_PLACEHOLDER
        }
    }

    fun getMacAddress(interfaceName: String): String {
        if (isDeviceRooted()) {
            val macAddress = readMacAddress(interfaceName)
            return macAddress.ifEmpty { DEFAULT_MAC_ADDRESS }
        } else {
            val wifiMac = getWifiMacAddress()
            if (wifiMac != null && wifiMac != INVALID_MAC_ANDROID_10 && wifiMac != DEFAULT_MAC_ADDRESS_PLACEHOLDER) {
                return wifiMac
            }
            return getDeviceUniqueId()
        }
    }

    fun mac(): String {
        if (isDeviceRooted()) {
            return getMacAddress("wlan0")
        } else {
            val wifiMac = getWifiMacAddress()
            if (wifiMac != null && wifiMac != INVALID_MAC_ANDROID_10 && wifiMac != DEFAULT_MAC_ADDRESS_PLACEHOLDER) {
                return wifiMac
            }
            return getDeviceUniqueId()
        }
    }

    private fun isDeviceRooted(): Boolean {
        return checkRootMethod1() || checkRootMethod2() || checkRootMethod3()
    }

    private fun checkRootMethod1(): Boolean {
        return ROOT_PATHS.any { File(it).exists() }
    }

    private fun checkRootMethod2(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec("su")
            val outputStream = process.outputStream
            val inputStream = process.inputStream
            outputStream.write("id\n".toByteArray())
            outputStream.flush()
            outputStream.close()
            val reader = BufferedReader(inputStream.reader())
            val line = reader.readLine()
            reader.close()
            process.destroy()
            line != null && line.contains("uid=0")
        } catch (e: Exception) {
            false
        }
    }

    private fun checkRootMethod3(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val reader = BufferedReader(process.inputStream.reader())
            val result = reader.readLine()
            reader.close()
            process.destroy()
            result != null && result.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    private fun getWifiMacAddress(): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val wifiManager =
                    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val wifiInfo: WifiInfo? = wifiManager?.connectionInfo
                val macAddress = wifiInfo?.macAddress

                if (macAddress != null && macAddress != INVALID_MAC_ANDROID_10 && macAddress.isNotEmpty()) {
                    macAddress.uppercase(Locale.getDefault())
                } else {
                    null
                }
            } else {
                @Suppress("DEPRECATION") val wifiManager =
                    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

                @Suppress("DEPRECATION") val wifiInfo: WifiInfo? = wifiManager?.connectionInfo

                @Suppress("DEPRECATION") val macAddress = wifiInfo?.macAddress

                if (macAddress != null && macAddress.isNotEmpty()) {
                    macAddress.uppercase(Locale.getDefault())
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get WiFi MAC address", e)
            null
        }
    }

    private fun getMacFromNetworkInterface(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.name.startsWith("wlan") || it.name.startsWith("eth") }
                .mapNotNull { networkInterface ->
                    try {
                        val hardwareAddress = networkInterface.hardwareAddress
                        if (hardwareAddress != null && hardwareAddress.size == 6) {
                            hardwareAddress.joinToString(":") { "%02X".format(it) }
                        } else {
                            null
                        }
                    } catch (e: Exception) {
                        null
                    }
                }.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get MAC from NetworkInterface", e)
            null
        }
    }

    private fun getDeviceUniqueId(): String {
        val androidId =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        val deviceModel = Build.MODEL
        val manufacturer = Build.MANUFACTURER


        val combinedString = "${androidId}_${manufacturer}_${deviceModel}"
        return generateMacLikeId(combinedString)
    }

    private fun generateMacLikeId(input: String): String {
        return try {
            val digest = MessageDigest.getInstance("MD5")
            val hashBytes = digest.digest(input.toByteArray())
            val macParts = mutableListOf<String>()
            for (i in 0 until 6) {
                macParts.add("%02X".format(hashBytes[i].toInt() and 0xFF))
            }
            macParts.joinToString(":")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to generate MAC-like ID", e)
            DEFAULT_MAC_ADDRESS
        }
    }
}
