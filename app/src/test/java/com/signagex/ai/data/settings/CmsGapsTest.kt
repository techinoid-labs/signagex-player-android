package com.signagex.ai.data.settings

import com.google.gson.JsonPrimitive
import com.signagex.ai.domain.Brightness
import com.signagex.ai.domain.ManualLocation
import com.signagex.ai.domain.OffHours
import com.signagex.ai.domain.OffHoursContent
import com.signagex.ai.domain.ScheduleSlot
import com.signagex.ai.domain.Setting
import com.signagex.ai.domain.WorkingSchedule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** settings_applied honesty (S29), the brightness timeout under display_off (S16). */
class CmsGapsTest {

    private val custom = listOf(ScheduleSlot(days = JsonPrimitive("1111111"), from = "08:00", to = "18:00"))

    private fun contentSchedule(url: String?) = WorkingSchedule(
        type = "custom", schedule = custom,
        off_hours = OffHours(mode = "content", content = OffHoursContent(id = "c1", kind = "image/png", url = url)),
    )

    private fun results(setting: Setting, facts: ConfigurationReport.Facts = ConfigurationReport.Facts(), rooted: Boolean = true): JSONObject =
        ConfigurationReport.applied(setting, fireTv = false, rooted = rooted, facts = facts)!!.getJSONObject("results")

    // ------------------------------------------------------------------ S29 working_schedule

    @Test
    fun `content mode is only reported for a custom schedule in content mode`() {
        assertTrue(ConfigurationReport.usesOffHoursContent(contentSchedule("https://x/a.png")))
        assertFalse(ConfigurationReport.usesOffHoursContent(contentSchedule("https://x/a.png").copy(type = "always")))
        assertFalse(ConfigurationReport.usesOffHoursContent(contentSchedule("https://x/a.png").copy(schedule = emptyList())))
        assertFalse(ConfigurationReport.usesOffHoursContent(WorkingSchedule(type = "custom", schedule = custom, off_hours = OffHours(mode = "black_screen"))))
        assertFalse(ConfigurationReport.usesOffHoursContent(null))
    }

    @Test
    fun `off-hours content result says what really happened`() {
        val schedule = contentSchedule("https://x/a.png")
        assertEquals("applied", ConfigurationReport.offHoursContentResult(schedule, fileOnDisk = true, downloadsAllowed = false).status)
        assertEquals("pending", ConfigurationReport.offHoursContentResult(schedule, fileOnDisk = false, downloadsAllowed = false).status)
        val failed = ConfigurationReport.offHoursContentResult(schedule, fileOnDisk = false, downloadsAllowed = true)
        assertEquals("failed", failed.status)
        assertTrue(failed.message.contains("black"))
        assertEquals("failed", ConfigurationReport.offHoursContentResult(contentSchedule(""), false, true).status)
    }

    @Test
    fun `report carries the off-hours content outcome instead of a blind applied`() {
        val setting = Setting(configuration_revision = 3, working_schedule = contentSchedule("https://x/a.png"))
        val outcome = ConfigurationReport.Outcome("failed", "could not download")
        val ws = results(setting, ConfigurationReport.Facts(offHoursContent = outcome)).getJSONObject("working_schedule")
        assertEquals("failed", ws.getString("status"))
        assertEquals("could not download", ws.getString("message"))
    }

    @Test
    fun `display_off with root says the display may ignore the sleep key`() {
        val setting = Setting(
            configuration_revision = 3,
            working_schedule = WorkingSchedule(type = "custom", schedule = custom, off_hours = OffHours(mode = "display_off")),
        )
        val ws = results(setting, rooted = true).getJSONObject("working_schedule")
        assertEquals("applied", ws.getString("status"))
        assertTrue(ws.getString("message").contains("ignores"))
    }

    // ------------------------------------------------------------------ S29 brightness

    @Test
    fun `brightness without system write access says only the window is dimmed`() {
        val setting = Setting(configuration_revision = 4, brightness = Brightness(value = 40, mode = "manual", timeout = 5))
        val limited = results(setting, ConfigurationReport.Facts(systemBrightness = false)).getJSONObject("brightness")
        assertEquals("applied", limited.getString("status"))
        assertTrue(limited.getString("message").contains("window"))
        assertTrue(limited.getString("message").contains("cannot run"))

        val full = results(setting, ConfigurationReport.Facts(systemBrightness = true)).getJSONObject("brightness")
        assertEquals("", full.getString("message"))
    }

    @Test
    fun `brightness on Fire TV stays unsupported`() {
        val setting = Setting(configuration_revision = 4, brightness = Brightness(value = 40))
        val r = ConfigurationReport.applied(setting, fireTv = true, rooted = false, facts = ConfigurationReport.Facts(systemBrightness = false))!!
        assertEquals("unsupported", r.getJSONObject("results").getJSONObject("brightness").getString("status"))
    }

    // ------------------------------------------------------------------ S29 / S01 manual_location

    @Test
    fun `manual_location is reported`() {
        val picked = results(Setting(configuration_revision = 5, manual_location = ManualLocation("Lobby", 51.5, -0.12)))
            .getJSONObject("manual_location")
        assertEquals("applied", picked.getString("status"))
        assertTrue(picked.getString("message").contains("picked place"))
        assertTrue(ConfigurationReport.capabilities(fireTv = false, rooted = false).getJSONObject("settings").has("manual_location"))
    }

    // ------------------------------------------------------------------ S16

    @Test
    fun `brightness timeout never relights a display_off screen`() {
        val setting = Setting(brightness = Brightness(value = 70, mode = "manual", timeout = 10))
        assertEquals(70, PlayerConfigRuntime.brightnessTimeoutTarget(setting, WorkingHours.State.Open))
        val off = WorkingHours.State.Closed(WorkingHours.Mode.DISPLAY_OFF, null, null, null)
        assertNull(PlayerConfigRuntime.brightnessTimeoutTarget(setting, off))
        // Other closed screens keep the configured level, so the timeout still applies.
        val black = WorkingHours.State.Closed(WorkingHours.Mode.BLACK_SCREEN, null, null, null)
        assertEquals(70, PlayerConfigRuntime.brightnessTimeoutTarget(setting, black))
        assertNull(PlayerConfigRuntime.brightnessTimeoutTarget(setting.copy(brightness = Brightness(value = 70, mode = "schedule", timeout = 10)), WorkingHours.State.Open))
        assertNull(PlayerConfigRuntime.brightnessTimeoutTarget(setting.copy(brightness = Brightness(value = 70, timeout = 0)), WorkingHours.State.Open))
    }
}
