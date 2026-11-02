package com.signagex.ai.data.settings

import com.signagex.ai.domain.OffHoursContent
import com.signagex.ai.domain.WorkingSchedule
import java.util.Calendar

/**
 * Whether the screen is inside its working schedule (Player Configuration → Schedule), and
 * what it shows when it is not.
 */
object WorkingHours {

    enum class Mode(val wire: String) {
        DISPLAY_OFF("display_off"),
        BLACK_SCREEN("black_screen"),
        MESSAGE("message"),
        CONTENT("content"),
        CONTINUE("continue");

        companion object {
            /** Unknown or missing modes fall back to a black screen: never keep playing by accident. */
            fun from(value: String?): Mode =
                entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) } ?: BLACK_SCREEN
        }
    }

    sealed class State {
        data object Open : State()

        data class Closed(
            val mode: Mode,
            val message: String?,
            val content: OffHoursContent?,
            /** Next opening, wall-clock millis; null when no range ever opens. */
            val opensAt: Long?,
        ) : State()
    }

    fun evaluate(schedule: WorkingSchedule?, now: Calendar = Calendar.getInstance()): State {
        if (schedule == null) return State.Open
        val ranges = ScheduleWindow.parse(schedule.schedule)
        // Documents saved before `type` existed: a schedule with ranges was a custom one.
        val custom = when (schedule.type?.trim()?.lowercase()) {
            "always" -> false
            "custom" -> true
            else -> ranges.isNotEmpty()
        }
        // A custom schedule with no usable range is refused by the backend; if one arrives
        // anyway, staying open is the safe reading — a blank fleet is worse than a lit one.
        if (!custom || ranges.isEmpty()) return State.Open
        if (ScheduleWindow.isInsideAny(ranges, now)) return State.Open

        val offHours = schedule.off_hours
        val mode = Mode.from(offHours?.mode)
        if (mode == Mode.CONTINUE) return State.Open
        // Without content (or a message) to show, those modes degrade to black, not to playback.
        val effective = when {
            mode == Mode.CONTENT && offHours?.content?.url.isNullOrBlank() -> Mode.BLACK_SCREEN
            mode == Mode.MESSAGE && offHours?.message.isNullOrBlank() -> Mode.BLACK_SCREEN
            else -> mode
        }
        return State.Closed(
            mode = effective,
            message = offHours?.message?.trim()?.takeIf { it.isNotEmpty() },
            content = offHours?.content,
            opensAt = ScheduleWindow.nextStart(ranges, now)?.timeInMillis,
        )
    }
}
