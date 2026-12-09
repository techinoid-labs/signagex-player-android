package com.signagex.ai.data.mqtt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C1 recovery watchdog: same rules as Linux af48df6 (test/linux_mqtt_presence_test.dart). */
class MqttRecoveryPolicyTest {

    private val min = 60_000L

    @Test
    fun `restarts only after 5 minutes down while the server answers`() {
        assertFalse(MqttRecoveryPolicy.shouldRestart(downForMs = null, msSinceLastRestart = null, serverReachable = true))
        assertFalse(MqttRecoveryPolicy.shouldRestart(4 * min, null, true))
        assertTrue(MqttRecoveryPolicy.shouldRestart(5 * min, null, true))
        assertFalse("a real outage is not a stuck player", MqttRecoveryPolicy.shouldRestart(60 * min, null, false))
    }

    @Test
    fun `at most one restart per 30 minutes`() {
        assertFalse(MqttRecoveryPolicy.shouldRestart(10 * min, 29 * min, true))
        assertTrue(MqttRecoveryPolicy.shouldRestart(10 * min, 30 * min, true))
        // The clock went back after the restart was saved: judged by the size of the gap.
        assertFalse(MqttRecoveryPolicy.shouldRestart(10 * min, -5 * min, true))
        assertTrue(MqttRecoveryPolicy.shouldRestart(10 * min, -365L * 24 * 60 * min, true))
    }

    @Test
    fun `restartDue skips the server check until the time rules allow it`() {
        assertFalse(MqttRecoveryPolicy.restartDue(2 * min, null))
        assertFalse(MqttRecoveryPolicy.restartDue(10 * min, 10 * min))
        assertTrue(MqttRecoveryPolicy.restartDue(10 * min, null))
    }

    @Test
    fun `a connect attempt running 3 minutes is stuck`() {
        assertFalse(MqttRecoveryPolicy.connectIsStuck(10 * min, null))
        assertFalse(MqttRecoveryPolicy.connectIsStuck(10 * min, 8 * min))
        assertTrue(MqttRecoveryPolicy.connectIsStuck(10 * min, 7 * min))
    }

    @Test
    fun `presence payloads carry the session and the beat is under 30 s`() {
        val online = PresenceStatus.online("abc", 42L)
        val will = PresenceStatus.offlineWill("abc", 7L)
        assertTrue(online.getString("status") == "online" && online.getString("session") == "abc" && online.getLong("ts") == 42L)
        assertTrue(will.getString("status") == "offline" && will.getString("session") == "abc" && will.getLong("connected_at") == 7L)
        assertTrue(PresenceStatus.BEAT_MS in 25_000L..30_000L)
    }
}
