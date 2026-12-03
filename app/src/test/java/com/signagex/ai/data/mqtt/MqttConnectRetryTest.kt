package com.signagex.ai.data.mqtt

import org.eclipse.paho.client.mqttv3.MqttException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A connect failure only rebuilds the client when it is a real failure while disconnected. */
class MqttConnectRetryTest {

    @Test
    fun `reason codes match paho`() {
        assertEquals(MqttException.REASON_CODE_CLIENT_CONNECTED.toInt(), MqttConnectRetry.REASON_CLIENT_CONNECTED)
        assertEquals(MqttException.REASON_CODE_CONNECT_IN_PROGRESS.toInt(), MqttConnectRetry.REASON_CONNECT_IN_PROGRESS)
    }

    @Test
    fun `a real failure while disconnected is retried`() {
        assertTrue(MqttConnectRetry.shouldRetry(MqttException.REASON_CODE_SERVER_CONNECT_ERROR.toInt(), connected = false))
        assertTrue(MqttConnectRetry.shouldRetry(MqttException.REASON_CODE_CLIENT_TIMEOUT.toInt(), connected = false))
        assertTrue(MqttConnectRetry.shouldRetry(null, connected = false))
    }

    @Test
    fun `a network-change reconnect reported after the reconnect succeeded is not retried`() {
        // Live run: "Client is connected (32100)" arrived 0.2 s after connectComplete(reconnect=true).
        assertFalse(MqttConnectRetry.shouldRetry(MqttConnectRetry.REASON_CLIENT_CONNECTED, connected = true))
        assertFalse(MqttConnectRetry.shouldRetry(MqttConnectRetry.REASON_CLIENT_CONNECTED, connected = false))
        assertFalse(MqttConnectRetry.shouldRetry(MqttConnectRetry.REASON_CONNECT_IN_PROGRESS, connected = false))
    }

    @Test
    fun `nothing is retried while connected`() {
        assertFalse(MqttConnectRetry.shouldRetry(MqttException.REASON_CODE_SERVER_CONNECT_ERROR.toInt(), connected = true))
        assertFalse(MqttConnectRetry.shouldRetry(null, connected = true))
    }
}
