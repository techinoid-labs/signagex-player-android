package com.signagex.ai.data.repository

import android.content.Context
import javax.inject.Inject

class SharedPrefsHelper @Inject constructor(private val context: Context) {
    companion object {
        const val PREF_DEVICE_PLAYLIST= "device.details.playlist"
        private const val PREF_NAME = "norwin.sole.local.memory"
        const val PREF_DEVICE_DETAILS = "device.details"
        const val PREF_DEVICE_CODE = "device.details.code"
        const val PREF_HIDE_CONTENT ="device.details.settings.hide_no_campaign_message"
        const val PREF_DEVICE_INTERACTIVITY = "device.details.interactivity"
    }

    private val sharedPrefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun putString(key: String, value: String) {
        sharedPrefs.edit().putString(key, value).apply()
    }

    fun getString(key: String): String? {
        return sharedPrefs.getString(key, "")
    }
    // Boolean methods
    fun putBoolean(key: String, value: Boolean) {
        sharedPrefs.edit().putBoolean(key, value).apply()
    }

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return sharedPrefs.getBoolean(key, defaultValue)
    }

    fun clear() {
        sharedPrefs.edit().clear().apply()
    }


}