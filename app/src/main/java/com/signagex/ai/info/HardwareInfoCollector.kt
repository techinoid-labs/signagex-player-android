package com.signagex.ai.info

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.signagex.ai.data.model.StorageInfo
import org.json.JSONObject

class HardwareInfoCollector(private val context: Context) {

    fun getHardwareDetails(storageInfo: StorageInfo, ramInfo: String): JSONObject {
        val contentResolver = context.contentResolver

        return JSONObject().apply {
            put("brand", Build.BRAND)
            put("device_id", Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID))
            put("model", Build.MODEL)
            put("id", Build.ID)
            put("sdk", Build.VERSION.SDK_INT)
            put("manufacturer", Build.MANUFACTURER)
            put("user", Build.USER)
            put("type", Build.TYPE)
            put("base", Build.VERSION_CODES.BASE)
            put("incremental", Build.VERSION.INCREMENTAL)
            put("board", Build.BOARD)
            put("host", Build.HOST)
            put("fingerprint", Build.FINGERPRINT)
            put("version_code", Build.VERSION.RELEASE)
            put("hard_drive", JSONObject().apply {
                put("total", storageInfo.totalStorage)
                put("available", storageInfo.availableStorage)
            })
            put("ram", ramInfo)
        }
    }
}
