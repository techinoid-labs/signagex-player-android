package com.signagex.ai.adslot.schedule

import java.util.Calendar

object DaypartResolver {

    const val MORNING = "morning"
    const val AFTERNOON = "afternoon"
    const val EVENING = "evening"
    const val NIGHT = "night"

    fun currentDaypart(now: Calendar = Calendar.getInstance()): String {
        val minutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return when {
            minutes in 360 until 720 -> MORNING      // 06:00 - 11:59
            minutes in 720 until 1080 -> AFTERNOON   // 12:00 - 17:59
            minutes in 1080 until 1320 -> EVENING    // 18:00 - 21:59
            else -> NIGHT                             // 22:00 - 05:59
        }
    }
}
