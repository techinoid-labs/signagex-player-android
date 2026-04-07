package com.signagex.ai.data.restriction

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class TimePlanner {
    private val TAG = "TimePlanner"
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFormatter = SimpleDateFormat("HH:mm", Locale.US)

    fun getCurrentDate(): Calendar {
        val cal = Calendar.getInstance()
        resetTimeToMidnight(cal)
        return cal
    }

    fun getCurrentTime(): Calendar {
        val cal = Calendar.getInstance()
        resetDateToEpoch(cal)
        return cal
    }

    fun isTimeInRange(
        startTime: Calendar,
        endTime: Calendar,
        currentTime: Calendar = getCurrentTime()
    ): Boolean {
        return try {
            val startCompare = compareTimes(startTime, endTime)
            when {
                startCompare <= 0 -> {
                    compareTimes(currentTime, startTime) >= 0 && compareTimes(currentTime, endTime) <= 0
                }
                else -> {
                    compareTimes(currentTime, startTime) >= 0 || compareTimes(currentTime, endTime) <= 0
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking time range: ${e.message}", e)
            false
        }
    }

    fun isDateInRange(
        startDate: Calendar,
        endDate: Calendar,
        currentDate: Calendar = getCurrentDate()
    ): Boolean {
        return try {
            compareDates(currentDate, startDate) >= 0 && compareDates(currentDate, endDate) <= 0
        } catch (e: Exception) {
            Log.e(TAG, "Error checking date range: ${e.message}", e)
            false
        }
    }

    fun isDateInList(
        dateList: List<String>,
        currentDate: Calendar = getCurrentDate()
    ): Boolean {
        return try {
            dateList.any { dateStr ->
                try {
                    val parsedDate = parseDate(dateStr.trim())
                    parsedDate != null && compareDates(currentDate, parsedDate) == 0
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse date in list: $dateStr", e)
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking date list: ${e.message}", e)
            false
        }
    }

    fun isTimeInList(
        timeList: List<String>,
        currentTime: Calendar = getCurrentTime()
    ): Boolean {
        return try {
            timeList.any { timeStr ->
                try {
                    val parsedTime = parseTime(timeStr.trim())
                    parsedTime != null && compareTimes(currentTime, parsedTime) == 0
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse time in list: $timeStr", e)
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking time list: ${e.message}", e)
            false
        }
    }

    private fun parseDate(dateStr: String): Calendar? {
        return try {
            val date = dateFormatter.parse(dateStr)
            if (date == null) return null
            val cal = Calendar.getInstance()
            cal.time = date
            resetTimeToMidnight(cal)
            cal
        } catch (e: Exception) {
            null
        }
    }

    private fun parseTime(timeStr: String): Calendar? {
        return try {
            val date = timeFormatter.parse(timeStr)
            if (date == null) return null
            val cal = Calendar.getInstance()
            cal.time = date
            resetDateToEpoch(cal)
            cal
        } catch (e: Exception) {
            null
        }
    }

    private fun resetTimeToMidnight(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    private fun resetDateToEpoch(cal: Calendar) {
        cal.set(Calendar.YEAR, 1970)
        cal.set(Calendar.MONTH, Calendar.JANUARY)
        cal.set(Calendar.DAY_OF_MONTH, 1)
    }

    private fun compareDates(date1: Calendar, date2: Calendar): Int {
        val year1 = date1.get(Calendar.YEAR)
        val year2 = date2.get(Calendar.YEAR)
        if (year1 != year2) return year1 - year2

        val day1 = date1.get(Calendar.DAY_OF_YEAR)
        val day2 = date2.get(Calendar.DAY_OF_YEAR)
        return day1 - day2
    }

    private fun compareTimes(time1: Calendar, time2: Calendar): Int {
        val hour1 = time1.get(Calendar.HOUR_OF_DAY)
        val hour2 = time2.get(Calendar.HOUR_OF_DAY)
        if (hour1 != hour2) return hour1 - hour2

        val min1 = time1.get(Calendar.MINUTE)
        val min2 = time2.get(Calendar.MINUTE)
        if (min1 != min2) return min1 - min2

        val sec1 = time1.get(Calendar.SECOND)
        val sec2 = time2.get(Calendar.SECOND)
        return sec1 - sec2
    }
}
