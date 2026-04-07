package com.signagex.ai.info

import android.content.Context
import androidx.core.content.edit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class TimeInfoCollector(private val context: Context) {

    companion object {
        private const val PREF_NAME = "PlayerInfoPrefs"
        private const val KEY_LAST_SEEN = "last_seen"
    }

    fun getCurrentLocalTime(): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        formatter.timeZone = TimeZone.getDefault()
        return formatter.format(Date())
    }

    fun getTimeZone(): String = TimeZone.getDefault().id

    fun updateLastSeen() {
        try {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
                putLong(KEY_LAST_SEEN, System.currentTimeMillis())
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getLastSeen(): Date? {
        return try {
            val sharedPreferences = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val lastSeenTimeMillis = sharedPreferences.getLong(KEY_LAST_SEEN, -1L)
            if (lastSeenTimeMillis != -1L) Date(lastSeenTimeMillis) else null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
