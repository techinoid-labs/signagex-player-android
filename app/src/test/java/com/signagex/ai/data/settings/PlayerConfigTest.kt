package com.signagex.ai.data.settings

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonPrimitive
import com.signagex.ai.domain.Brightness
import com.signagex.ai.domain.BrightnessSlot
import com.signagex.ai.domain.OffHours
import com.signagex.ai.domain.OffHoursContent
import com.signagex.ai.domain.PlayerModel
import com.signagex.ai.domain.Reboot
import com.signagex.ai.domain.ScheduleSlot
import com.signagex.ai.domain.Setting
import com.signagex.ai.domain.WorkingSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PlayerConfigTest {

    /** 2026-11-02 is a Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Calendar = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.NOVEMBER, 2 + day, hour, minute, 0)
    }

    private val monday = 0
    private val friday = 4
    private val saturday = 5

    private fun slot(days: String, from: String, to: String) =
        ScheduleSlot(days = JsonPrimitive(days), from = from, to = to)

    // ------------------------------------------------------------------ ScheduleWindow

    @Test
    fun `days accept a bare string, a one-element list and junk`() {
        assertTrue(ScheduleWindow.parseDays(JsonPrimitive("0100000"))[1])
        assertTrue(ScheduleWindow.parseDays(JsonArray().apply { add("0000001") })[6])
        assertFalse(ScheduleWindow.parseDays(JsonPrimitive("mon")).any { it })
        assertFalse(ScheduleWindow.parseDays(null).any { it })
    }

    @Test
    fun `rows with no day or bad times never apply`() {
        val ranges = ScheduleWindow.parse(
            listOf(slot("0000000", "09:00", "17:00"), slot("0111110", "9am", "17:00"), slot("0111110", "09:00", "17:00")),
        )
        assertEquals(1, ranges.size)
    }

    @Test
    fun `a daytime range covers its own days only`() {
        val ranges = ScheduleWindow.parse(listOf(slot("0111110", "09:00", "17:00")))
        assertTrue(ScheduleWindow.isInsideAny(ranges, at(monday, 9)))
        assertTrue(ScheduleWindow.isInsideAny(ranges, at(friday, 16, 59)))
        assertFalse(ScheduleWindow.isInsideAny(ranges, at(friday, 17)))
        assertFalse(ScheduleWindow.isInsideAny(ranges, at(saturday, 12)))
    }

    @Test
    fun `an overnight range belongs to the day it starts on`() {
        val ranges = ScheduleWindow.parse(listOf(slot("0000010", "22:00", "06:00"))) // Friday night
        assertTrue(ScheduleWindow.isInsideAny(ranges, at(friday, 23)))
        assertTrue(ScheduleWindow.isInsideAny(ranges, at(saturday, 3)))
        assertFalse(ScheduleWindow.isInsideAny(ranges, at(saturday, 6)))
        assertFalse(ScheduleWindow.isInsideAny(ranges, at(friday, 3)))
    }

    @Test
    fun `next start skips to the next ticked day`() {
        val ranges = ScheduleWindow.parse(listOf(slot("0111110", "09:00", "17:00")))
        val next = ScheduleWindow.nextStart(ranges, at(friday, 18))!!
        assertEquals(Calendar.MONDAY, next.get(Calendar.DAY_OF_WEEK))
        assertEquals(9, next.get(Calendar.HOUR_OF_DAY))
        assertNull(ScheduleWindow.nextStart(emptyList(), at(monday, 9)))
    }

    // ------------------------------------------------------------------ WorkingHours

    private val weekdays = listOf(slot("0111110", "09:00", "17:00"))

    @Test
    fun `no schedule, always, or an unusable custom schedule keep the screen open`() {
        assertEquals(WorkingHours.State.Open, WorkingHours.evaluate(null, at(saturday, 3)))
        assertEquals(
            WorkingHours.State.Open,
            WorkingHours.evaluate(WorkingSchedule(type = "always", schedule = weekdays), at(saturday, 3)),
        )
        assertEquals(
            WorkingHours.State.Open,
            WorkingHours.evaluate(WorkingSchedule(type = "custom", schedule = emptyList()), at(saturday, 3)),
        )
    }

    @Test
    fun `a legacy schedule without a type is custom when it has ranges`() {
        val state = WorkingHours.evaluate(WorkingSchedule(schedule = weekdays), at(saturday, 3))
        assertTrue(state is WorkingHours.State.Closed)
    }

    @Test
    fun `outside hours shows the configured mode with the next opening`() {
        val schedule = WorkingSchedule(
            type = "custom",
            schedule = weekdays,
            off_hours = OffHours(mode = "message", message = " Closed "),
        )
        val state = WorkingHours.evaluate(schedule, at(monday, 20)) as WorkingHours.State.Closed
        assertEquals(WorkingHours.Mode.MESSAGE, state.mode)
        assertEquals("Closed", state.message)
        assertEquals(at(1, 9).timeInMillis, state.opensAt)
        assertEquals(WorkingHours.State.Open, WorkingHours.evaluate(schedule, at(monday, 10)))
    }

    @Test
    fun `continue keeps playing, and missing content or message degrade to black`() {
        fun closedWith(offHours: OffHours) =
            WorkingHours.evaluate(WorkingSchedule(type = "custom", schedule = weekdays, off_hours = offHours), at(saturday, 3))

        assertEquals(WorkingHours.State.Open, closedWith(OffHours(mode = "continue")))
        assertEquals(
            WorkingHours.Mode.BLACK_SCREEN,
            (closedWith(OffHours(mode = "content")) as WorkingHours.State.Closed).mode,
        )
        assertEquals(
            WorkingHours.Mode.BLACK_SCREEN,
            (closedWith(OffHours(mode = "message", message = "")) as WorkingHours.State.Closed).mode,
        )
        assertEquals(
            WorkingHours.Mode.CONTENT,
            (closedWith(OffHours(mode = "content", content = OffHoursContent(url = "https://x/a.mp4"))) as WorkingHours.State.Closed).mode,
        )
        assertEquals(
            WorkingHours.Mode.BLACK_SCREEN,
            (closedWith(OffHours(mode = "sleep")) as WorkingHours.State.Closed).mode,
        )
    }

    // ------------------------------------------------------------------ reboot, brightness, versions

    @Test
    fun `reboot is due only on its day and minute`() {
        assertTrue(RebootSchedule.isDue(Reboot("daily", "03:00"), at(saturday, 3)))
        assertFalse(RebootSchedule.isDue(Reboot("daily", "03:00"), at(saturday, 3, 1)))
        assertTrue(RebootSchedule.isDue(Reboot("Monday", "04:30"), at(monday, 4, 30)))
        assertFalse(RebootSchedule.isDue(Reboot("monday", "04:30"), at(friday, 4, 30)))
        assertFalse(RebootSchedule.isDue(Reboot("none", "03:00"), at(monday, 3)))
        assertFalse(RebootSchedule.isDue(Reboot("hard", null), at(monday, 3)))
    }

    @Test
    fun `scheduled brightness uses the matching range, else the default`() {
        val setting = Setting(
            brightness = Brightness(
                value = 80,
                mode = "schedule",
                schedule = listOf(BrightnessSlot("20:00", "06:00", 15)),
            ),
        )
        assertEquals(15, PlayerConfigRuntime.brightnessFor(setting, at(monday, 23)))
        assertEquals(15, PlayerConfigRuntime.brightnessFor(setting, at(monday, 5)))
        assertEquals(80, PlayerConfigRuntime.brightnessFor(setting, at(monday, 12)))
        assertNull(PlayerConfigRuntime.brightnessFor(Setting(), at(monday, 12)))
        assertEquals(
            80,
            PlayerConfigRuntime.brightnessFor(setting.copy(brightness = setting.brightness!!.copy(mode = "manual")), at(monday, 23)),
        )
    }

    @Test
    fun `versions compare numerically`() {
        assertTrue(AppUpdater.compareVersions("1.0.13", "1.0.9") > 0)
        assertTrue(AppUpdater.compareVersions("1.0.13", "1.0.13") == 0)
        assertTrue(AppUpdater.compareVersions("v1.1", "1.0.99") > 0)
        assertTrue(AppUpdater.compareVersions("1.0", "1.0.1") < 0)
    }

    // ------------------------------------------------------------------ wire format

    @Test
    fun `an absent setting is null, not zero`() {
        val model = Gson().fromJson(
            """{"player_code":"abc","platform":"android","mac_addresses":"","player_name":"","update_playlist":"","settings":{"mute_audio":false}}""",
            PlayerModel::class.java,
        )
        assertNull(model.settings.volume)
        assertNull(model.settings.brightness)
        assertEquals(false, model.settings.mute_audio)
    }

    @Test
    fun `the full CMS settings document parses`() {
        val json = """
            {"volume":40,"volume_timeout":5,"reboot":{"day":"daily","time":"03:00"},
             "brightness":{"mode":"schedule","value":70,"schedule":[{"from":"20:00","to":"06:00","value":20}]},
             "logo":{"url":"https://cdn/logo.png","remove":false},
             "working_schedule":{"type":"custom","schedule":[{"days":["0111110"],"from":"09:00","to":"17:00"}],
               "off_hours":{"mode":"content","content":{"id":"c1","kind":"video/mp4","url":"https://cdn/v.mp4"}}},
             "content_update_interval":{"interval":"30","download_restrictions":"wifi","data_saving_mode":true,"schedule":[]}}
        """.trimIndent()
        val setting = Gson().fromJson(json, Setting::class.java)
        assertEquals(5, setting.volume_timeout)
        assertEquals("video/mp4", setting.working_schedule?.off_hours?.content?.kind)
        assertEquals(1, ScheduleWindow.parse(setting.working_schedule?.schedule).size)
        assertEquals("30", setting.content_update_interval?.interval)
        assertEquals(20, setting.brightness?.schedule?.first()?.value)
    }
}

class AnimUtilsNormalizeTest {
    @org.junit.Test
    fun `CMS transition names map onto the player's animations`() {
        org.junit.Assert.assertEquals("fade_in", com.signagex.ai.data.AnimUtils.normalize("Fade"))
        org.junit.Assert.assertEquals("fade_in", com.signagex.ai.data.AnimUtils.normalize("fade-out"))
        org.junit.Assert.assertEquals("slide_over_right_to_left", com.signagex.ai.data.AnimUtils.normalize("slide"))
        org.junit.Assert.assertEquals("slide_in_left_to_right", com.signagex.ai.data.AnimUtils.normalize("slide_in_left_to_right"))
        org.junit.Assert.assertEquals("none", com.signagex.ai.data.AnimUtils.normalize("none"))
        org.junit.Assert.assertNull(com.signagex.ai.data.AnimUtils.normalize(null))
    }
}

class ConfigurationReportTest {
    @org.junit.Test
    fun `reports each configured setting for the revision`() {
        val setting = com.signagex.ai.domain.Setting(
            volume = 30, apply_app_updates = true, configuration_revision = 7,
            working_schedule = com.signagex.ai.domain.WorkingSchedule(
                type = "custom", off_hours = com.signagex.ai.domain.OffHours(mode = "display_off"),
            ),
        )
        val rooted = ConfigurationReport.applied(setting, fireTv = false, rooted = true)!!
        org.junit.Assert.assertEquals("settings_applied", rooted.getString("action"))
        org.junit.Assert.assertEquals(7, rooted.getInt("revision"))
        val results = rooted.getJSONObject("results")
        org.junit.Assert.assertEquals("applied", results.getJSONObject("volume").getString("status"))
        org.junit.Assert.assertFalse(results.has("brightness"))

        val plain = ConfigurationReport.applied(setting, fireTv = true, rooted = false)!!.getJSONObject("results")
        org.junit.Assert.assertEquals("unsupported", plain.getJSONObject("volume").getString("status"))
        org.junit.Assert.assertEquals("unsupported", plain.getJSONObject("apply_app_updates").getString("status"))
        org.junit.Assert.assertTrue(plain.getJSONObject("working_schedule").getString("message").contains("black screen"))

        org.junit.Assert.assertNull(ConfigurationReport.applied(com.signagex.ai.domain.Setting(volume = 1), false, true))
    }
}
