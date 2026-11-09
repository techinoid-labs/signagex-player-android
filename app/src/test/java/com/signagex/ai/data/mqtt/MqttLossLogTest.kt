package com.signagex.ai.data.mqtt

import com.signagex.ai.utils.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException

class MqttLossLogTest {
    @Test
    fun `a loss with no cause is a warning, not an error`() {
        assertEquals(LogLevel.WARNING, MqttLossLog.level(null, msSinceOwnConnect = null))
        assertEquals("MQTT connection lost: connection closed", MqttLossLog.message(null))
    }

    @Test
    fun `a loss right after we reconnected ourselves is a warning`() {
        assertEquals(LogLevel.WARNING, MqttLossLog.level(EOFException(), msSinceOwnConnect = 2_000))
    }

    @Test
    fun `an unexpected loss with a real cause stays an error`() {
        assertEquals(LogLevel.ERROR, MqttLossLog.level(EOFException(), msSinceOwnConnect = 600_000))
        assertEquals(LogLevel.ERROR, MqttLossLog.level(EOFException(), msSinceOwnConnect = null))
        assertEquals("MQTT connection lost: EOFException", MqttLossLog.message(EOFException()))
        assertEquals("MQTT connection lost: Connection lost", MqttLossLog.message(RuntimeException("Connection lost")))
    }

    @Test
    fun `the same loss reported twice is logged once`() {
        val d = MqttLossLog.Deduper()
        assertTrue(d.shouldLog("MQTT connection lost: connection closed", 1_000))
        assertFalse(d.shouldLog("MQTT connection lost: connection closed", 1_400))
        assertTrue(d.shouldLog("MQTT connection lost: connection closed", 1_000 + MqttLossLog.DUPLICATE_WINDOW_MS + 1))
        assertTrue(d.shouldLog("MQTT connection lost: EOFException", 9_000))
    }
}
