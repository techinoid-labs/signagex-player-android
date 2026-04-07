package com.signagex.ai.data.restriction

import android.util.Log
import com.signagex.ai.domain.model.campaign.CampaignSchedule
import com.signagex.ai.domain.model.campaign.Restriction
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class RestrictionEngine {
    private val TAG = "RestrictionEngine"
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    
    private val timeFormatters = listOf(
        SimpleDateFormat("HH:mm", Locale.US),
        SimpleDateFormat("H:mm", Locale.US),
        SimpleDateFormat("h:mm a", Locale.US),
        SimpleDateFormat("h:mma", Locale.US),
        SimpleDateFormat("hh:mm a", Locale.US),
        SimpleDateFormat("hh:mma", Locale.US)
    )

    init {
        dateFormatter.timeZone = TimeZone.getDefault()
        timeFormatters.forEach { it.timeZone = TimeZone.getDefault() }
    }

    fun isCampaignScheduled(schedule: CampaignSchedule?): Boolean {
        if (schedule == null) {
            Log.w(TAG, "Campaign schedule is null, denying playback")
            return false
        }

        return try {
            if (schedule.always_play == true) {
                Log.d(TAG, "Campaign has always_play=true, allowing playback")
                return true
            }

            val restrictions = schedule.restrictions
            if (restrictions.isNullOrEmpty()) {
                Log.d(TAG, "No restrictions defined and always_play=false, denying playback")
                return false
            }

            val currentDate = getCurrentDate()
            val currentTime = getCurrentTime()
            Log.d(TAG, "Evaluating ${restrictions.size} restrictions at date=$currentDate, time=$currentTime")

            restrictions.all { restriction ->
                evaluateRestriction(restriction, currentDate, currentTime).also { result ->
                    if (!result) {
                        Log.d(TAG, "Restriction failed: type=${restriction.type}, operator=${restriction.operator}, values=${restriction.values}")
                    }
                }
            }.also { result ->
                if (result) Log.d(TAG, "All restrictions passed, campaign is scheduled")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error evaluating campaign schedule: ${e.message}", e)
            false
        }
    }

    private fun evaluateRestriction(
        restriction: Restriction,
        currentDate: Calendar,
        currentTime: Calendar
    ): Boolean {
        return try {
            when (restriction.type.lowercase()) {
                "date" -> evaluateDateRestriction(restriction, currentDate)
                "time" -> evaluateTimeRestriction(restriction, currentTime)
                else -> {
                    Log.w(TAG, "Unknown restriction type: ${restriction.type}")
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error evaluating restriction (type=${restriction.type}, operator=${restriction.operator}): ${e.message}", e)
            false
        }
    }

    private fun evaluateDateRestriction(restriction: Restriction, currentDate: Calendar): Boolean {
        val values = restriction.values
        if (values.isEmpty()) {
            Log.w(TAG, "Date restriction has no values")
            return false
        }

        return when (restriction.operator.lowercase()) {
            "is-between" -> {
                if (values.size < 2) {
                    Log.w(TAG, "is-between operator requires at least 2 values")
                    return false
                }
                val startDate = parseDate(values[0])
                val endDate = parseDate(values[1])
                if (startDate == null || endDate == null) {
                    Log.e(TAG, "Failed to parse dates for is-between: ${values[0]}, ${values[1]}")
                    return false
                }
                val result = compareDates(currentDate, startDate) >= 0 && compareDates(currentDate, endDate) <= 0
                Log.d(TAG, "Date is-between check: ${formatDate(currentDate)} between ${formatDate(startDate)} and ${formatDate(endDate)} = $result")
                result
            }
            "not-on" -> {
                val result = values.none { dateStr ->
                    parseDate(dateStr)?.let { compareDates(currentDate, it) == 0 } ?: false
                }
                Log.d(TAG, "Date not-on check: ${formatDate(currentDate)} not in ${values} = $result")
                result
            }
            "on" -> {
                val result = values.any { dateStr ->
                    parseDate(dateStr)?.let { compareDates(currentDate, it) == 0 } ?: false
                }
                Log.d(TAG, "Date on check: ${formatDate(currentDate)} in ${values} = $result")
                result
            }
            "is-before" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-before operator requires at least 1 value")
                    return false
                }
                val targetDate = parseDate(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse date for is-before: ${values[0]}")
                    return false
                }
                val result = compareDates(currentDate, targetDate) < 0
                Log.d(TAG, "Date is-before check: ${formatDate(currentDate)} before ${formatDate(targetDate)} = $result")
                result
            }
            "is-after" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-after operator requires at least 1 value")
                    return false
                }
                val targetDate = parseDate(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse date for is-after: ${values[0]}")
                    return false
                }
                val result = compareDates(currentDate, targetDate) > 0
                Log.d(TAG, "Date is-after check: ${formatDate(currentDate)} after ${formatDate(targetDate)} = $result")
                result
            }
            else -> {
                Log.w(TAG, "Unknown date operator: ${restriction.operator}")
                false
            }
        }
    }

    private fun evaluateTimeRestriction(restriction: Restriction, currentTime: Calendar): Boolean {
        val values = restriction.values
        if (values.isEmpty()) {
            Log.w(TAG, "Time restriction has no values")
            return false
        }

        return when (restriction.operator.lowercase()) {
            "is-between" -> {
                if (values.size < 2) {
                    Log.w(TAG, "is-between operator requires at least 2 values")
                    return false
                }
                val startTimeStr = values[0]
                val endTimeStr = values[1]
                val startTime = parseTime(startTimeStr)
                val endTime = parseTime(endTimeStr)
                
                if (startTime == null || endTime == null) {
                    Log.e(TAG, "Failed to parse times for is-between: start='$startTimeStr' parsed=$startTime, end='$endTimeStr' parsed=$endTime")
                    return false
                }
                
                val startCompare = compareTimes(startTime, endTime)
                val currentToStart = compareTimes(currentTime, startTime)
                val currentToEnd = compareTimes(currentTime, endTime)
                
                val result = when {
                    startCompare <= 0 -> {
                        val afterStart = currentToStart >= 0
                        val beforeEnd = currentToEnd <= 0
                        val inRange = afterStart && beforeEnd
                        Log.d(TAG, "Time is-between (normal): current=${formatTime(currentTime)}, start=${formatTime(startTime)}, end=${formatTime(endTime)}, afterStart=$afterStart, beforeEnd=$beforeEnd, result=$inRange")
                        inRange
                    }
                    else -> {
                        val afterStart = currentToStart >= 0
                        val beforeEnd = currentToEnd <= 0
                        val inRange = afterStart || beforeEnd
                        Log.d(TAG, "Time is-between (overnight): current=${formatTime(currentTime)}, start=${formatTime(startTime)}, end=${formatTime(endTime)}, afterStart=$afterStart, beforeEnd=$beforeEnd, result=$inRange")
                        inRange
                    }
                }
                result
            }
            "not-on" -> {
                val result = values.none { timeStr ->
                    parseTime(timeStr)?.let { compareTimes(currentTime, it) == 0 } ?: false
                }
                Log.d(TAG, "Time not-on check: ${formatTime(currentTime)} not in ${values} = $result")
                result
            }
            "on" -> {
                val result = values.any { timeStr ->
                    parseTime(timeStr)?.let { compareTimes(currentTime, it) == 0 } ?: false
                }
                Log.d(TAG, "Time on check: ${formatTime(currentTime)} in ${values} = $result")
                result
            }
            "is-before" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-before operator requires at least 1 value")
                    return false
                }
                val targetTime = parseTime(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse time for is-before: ${values[0]}")
                    return false
                }
                val result = compareTimes(currentTime, targetTime) < 0
                Log.d(TAG, "Time is-before check: ${formatTime(currentTime)} before ${formatTime(targetTime)} = $result")
                result
            }
            "is-after" -> {
                if (values.isEmpty()) {
                    Log.w(TAG, "is-after operator requires at least 1 value")
                    return false
                }
                val targetTime = parseTime(values[0]) ?: run {
                    Log.e(TAG, "Failed to parse time for is-after: ${values[0]}")
                    return false
                }
                val result = compareTimes(currentTime, targetTime) >= 0
                Log.d(TAG, "Time is-after check: ${formatTime(currentTime)} after ${formatTime(targetTime)} = $result")
                result
            }
            else -> {
                Log.w(TAG, "Unknown time operator: ${restriction.operator}")
                false
            }
        }
    }

    private fun parseDate(dateStr: String): Calendar? {
        return try {
            val date = dateFormatter.parse(dateStr.trim())
            if (date == null) {
                Log.e(TAG, "Failed to parse date: $dateStr")
                return null
            }
            val cal = Calendar.getInstance()
            cal.time = date
            resetTimeToMidnight(cal)
            cal
        } catch (e: ParseException) {
            Log.e(TAG, "Failed to parse date: $dateStr", e)
            null
        }
    }

    private fun parseTime(timeStr: String): Calendar? {
        val trimmed = timeStr.trim()
        if (trimmed.isEmpty()) {
            Log.w(TAG, "Time string is empty")
            return null
        }

        for (formatter in timeFormatters) {
            try {
                val date = formatter.parse(trimmed)
                if (date != null) {
                    val cal = Calendar.getInstance()
                    cal.time = date
                    resetDateToEpoch(cal)
                    return cal
                }
            } catch (e: ParseException) {
                continue
            }
        }

        try {
            val normalized = normalizeTimeString(trimmed)
            for (formatter in timeFormatters) {
                try {
                    val date = formatter.parse(normalized)
                    if (date != null) {
                        val cal = Calendar.getInstance()
                        cal.time = date
                        resetDateToEpoch(cal)
                        return cal
                    }
                } catch (e: ParseException) {
                    continue
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to normalize time string: $trimmed", e)
        }

        Log.e(TAG, "Failed to parse time with any format: $timeStr")
        return null
    }

    private fun normalizeTimeString(timeStr: String): String {
        var normalized = timeStr.trim()
        val upper = normalized.uppercase()

        if (upper.contains("AM") || upper.contains("PM")) {
            normalized = normalized.replace("am", "AM", ignoreCase = true)
                .replace("pm", "PM", ignoreCase = true)
            
            if (normalized.contains(" ")) {
                val parts = normalized.split(" ")
                if (parts.size == 2) {
                    val timePart = parts[0]
                    val ampmPart = parts[1]
                    normalized = "$timePart $ampmPart"
                }
            } else {
                val ampmIndex = if (upper.contains("AM")) upper.indexOf("AM") else upper.indexOf("PM")
                if (ampmIndex > 0) {
                    val timePart = normalized.substring(0, ampmIndex)
                    val ampmPart = normalized.substring(ampmIndex)
                    normalized = "$timePart $ampmPart"
                }
            }
        }

        return normalized
    }

    private fun getCurrentDate(): Calendar {
        val cal = Calendar.getInstance()
        resetTimeToMidnight(cal)
        return cal
    }

    private fun getCurrentTime(): Calendar {
        val cal = Calendar.getInstance()
        resetDateToEpoch(cal)
        return cal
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

    private fun formatDate(cal: Calendar): String {
        return dateFormatter.format(cal.time)
    }

    private fun formatTime(cal: Calendar): String {
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    fun getCampaignEndTime(schedule: CampaignSchedule?): Long? {
        if (schedule == null) return null

        return try {
            if (schedule.always_play == true) return null

            val restrictions = schedule.restrictions
            if (restrictions.isNullOrEmpty()) return null

            val currentDate = getCurrentDate()
            var latestEndDateTime: Calendar? = null

            restrictions.forEach { restriction ->
                when (restriction.type.lowercase()) {
                    "date" -> {
                        when (restriction.operator.lowercase()) {
                            "is-between" -> {
                                if (restriction.values.size >= 2) {
                                    parseDate(restriction.values[1])?.let { endDate ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = endDate.timeInMillis
                                        endDateTime.set(Calendar.HOUR_OF_DAY, 23)
                                        endDateTime.set(Calendar.MINUTE, 59)
                                        endDateTime.set(Calendar.SECOND, 59)
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                            "is-before" -> {
                                if (restriction.values.isNotEmpty()) {
                                    parseDate(restriction.values[0])?.let { beforeDate ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = beforeDate.timeInMillis
                                        endDateTime.add(Calendar.SECOND, -1)
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "time" -> {
                        when (restriction.operator.lowercase()) {
                            "is-between" -> {
                                if (restriction.values.size >= 2) {
                                    parseTime(restriction.values[1])?.let { endTime ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = currentDate.timeInMillis
                                        endDateTime.set(Calendar.HOUR_OF_DAY, endTime.get(Calendar.HOUR_OF_DAY))
                                        endDateTime.set(Calendar.MINUTE, endTime.get(Calendar.MINUTE))
                                        endDateTime.set(Calendar.SECOND, endTime.get(Calendar.SECOND))
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                            "is-before" -> {
                                if (restriction.values.isNotEmpty()) {
                                    parseTime(restriction.values[0])?.let { beforeTime ->
                                        val endDateTime = Calendar.getInstance()
                                        endDateTime.timeInMillis = currentDate.timeInMillis
                                        endDateTime.set(Calendar.HOUR_OF_DAY, beforeTime.get(Calendar.HOUR_OF_DAY))
                                        endDateTime.set(Calendar.MINUTE, beforeTime.get(Calendar.MINUTE))
                                        endDateTime.set(Calendar.SECOND, beforeTime.get(Calendar.SECOND))
                                        endDateTime.add(Calendar.SECOND, -1)
                                        if (latestEndDateTime == null || endDateTime.after(latestEndDateTime)) {
                                            latestEndDateTime = endDateTime
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            latestEndDateTime?.timeInMillis
        } catch (e: Exception) {
            Log.e(TAG, "Error calculating campaign end time: ${e.message}", e)
            null
        }
    }

    fun hasReachedEndTime(schedule: CampaignSchedule?): Boolean {
        val endTime = getCampaignEndTime(schedule) ?: return false
        val hasReached = System.currentTimeMillis() >= endTime
        if (hasReached) {
            Log.d(TAG, "Campaign has reached end time. Current: ${System.currentTimeMillis()}, End: $endTime")
        }
        return hasReached
    }
}
