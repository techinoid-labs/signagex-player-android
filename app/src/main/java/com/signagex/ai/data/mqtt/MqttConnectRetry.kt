package com.signagex.ai.data.mqtt

/**
 * Whether a failed connect starts the "initial connection" retry (SGX-039), which builds a new
 * client and closes the current one.
 *
 * MqttAndroidClient reports its own network-change reconnects to the first connect's listener.
 * When the automatic reconnect has already succeeded, that report is "Client is connected"
 * (32100), or "Connect already in progress" (32110) while one is under way. Retrying then
 * closed a healthy connection: on a live run (network dropped and restored) that connection's
 * Last Will marked the screen offline, and the replacement client received messages but never
 * reported itself connected, so beats, acknowledgements and logs stopped until the next drop.
 */
object MqttConnectRetry {

    /** MqttException.REASON_CODE_CLIENT_CONNECTED */
    const val REASON_CLIENT_CONNECTED = 32100

    /** MqttException.REASON_CODE_CONNECT_IN_PROGRESS */
    const val REASON_CONNECT_IN_PROGRESS = 32110

    /** Retry only a real failure while this client is not connected. */
    fun shouldRetry(reasonCode: Int?, connected: Boolean): Boolean =
        !connected && reasonCode != REASON_CLIENT_CONNECTED && reasonCode != REASON_CONNECT_IN_PROGRESS
}
