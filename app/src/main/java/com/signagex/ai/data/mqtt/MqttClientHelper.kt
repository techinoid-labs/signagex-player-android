package com.signagex.ai.data.mqtt

import com.signagex.ai.BuildConfig

import android.content.Context
import android.util.Log
import com.signagex.ai.utils.TlsCompat
import com.somsakelect.android.mqtt.MqttAndroidClient
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MqttClientHelper @Inject constructor(private val context: Context) {
    private var client: MqttAndroidClient? = null
    private var isConnected = false

    // SGX-009: Track actively subscribed topics to fix isSubscribed() always returning true
    private val subscribedTopics = mutableSetOf<String>()

    private var totalConnectedTime = 0L
    private var successRequests = 0
    private var failedRequests = 0
    private val appStartTime = System.currentTimeMillis()

    // To keep track of connection events
    private var timeConnectedStart = 0L


    /**
     * The current connection's presence session (see PresenceStatus): in the Last Will of the
     * connect options and in every `online`. Rotated when the connection is lost, before the
     * automatic reconnect reads the options again, so each connection's Last Will names it.
     */
    @Volatile private var session: String = PresenceStatus.newSession()
    private var connectOptions: MqttConnectOptions? = null

    /** The `online` status for the current connection. */
    fun onlineStatus(): String = PresenceStatus.online(session, System.currentTimeMillis()).toString()

    /** A new session and its Last Will on [options] (read by the next connect or reconnect). */
    private fun armWill(options: MqttConnectOptions, topic: String) {
        session = PresenceStatus.newSession()
        options.setWill(
            topic.plus("/player_status"),
            PresenceStatus.offlineWill(session, System.currentTimeMillis()).toString().toByteArray(),
            1,
            true,
        )
    }

    // SGX-039: Track retry state for initial connection
    private var initialRetryCount = 0
    private val maxInitialRetries = 5
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * When our own connect attempt started (elapsedRealtime), null when none is in flight. The
     * recovery watchdog stops waiting for one that never finishes (MqttRecoveryPolicy).
     */
    @Volatile private var connectingSince: Long? = null

    fun connectingSince(): Long? = connectingSince

    /** Numbers our connect attempts; see the connect listener. */
    @Volatile private var connectAttempt = 0

    /** The last [connect] call, so a stuck attempt can be started again. */
    @Volatile private var lastConnect: (() -> Unit)? = null

    /**
     * A connect attempt that never finished (no success, no failure): build a new client and try
     * again, instead of waiting for it for good. Does nothing while connected.
     */
    fun restartStuckConnect() {
        val again = lastConnect ?: return
        retryHandler.post {
            if (isConnected) return@post
            Log.w(TAG, "MQTT connect attempt stuck; starting a new one")
            initialRetryCount = 0
            retryHandler.removeCallbacksAndMessages(null)
            again()
        }
    }

    fun connect(
        onConnected: () -> Unit,
        onConnectionLost: (Any?) -> Unit,
        onMessageReceived: (String, String) -> Unit,
        topic: String,
    ) {
        lastConnect = { connectInternal(onConnected, onConnectionLost, onMessageReceived, topic) }
        initialRetryCount = 0
        // A retry still pending from an earlier connect would run alongside this one.
        retryHandler.removeCallbacksAndMessages(null)
        connectInternal(onConnected, onConnectionLost, onMessageReceived, topic)
    }

    private fun connectInternal(
        onConnected: () -> Unit,
        onConnectionLost: (Any?) -> Unit,
        onMessageReceived: (String, String) -> Unit,
        topic: String,
    ) {
        try {
            // One client per device. Every connect used to build a new client with a
            // random id and never close the old one, so a recreated service (or a
            // retry) left several live connections for the same screen - seen as
            // doubled "connection lost / connected" events. Close the old client,
            // and connect with the same id every time so the broker replaces any
            // leftover session instead of keeping both.
            closeClient()
            client = MqttAndroidClient(context, BROKER_URL, stableClientId(), MemoryPersistence())

            val connectOptions = MqttConnectOptions().apply {
                // SGX-030: Bulletproof MQTT connection settings
                isCleanSession = false        // Persist subscriptions across reconnects — no re-subscribe needed
                isAutomaticReconnect = true    // Auto-reconnect on any connection loss
                keepAliveInterval = 30         // Send PINGREQ every 30s (prevents server idle-timeout)
                connectionTimeout = 30         // 30s timeout for initial connection
                maxReconnectDelay = 16000      // Cap exponential backoff at 16s (default 128s is too slow)

                // Trust system CAs + bundled ISRG roots so the wss:// TLS handshake works
                // on old Android (5.x/6.x). No-op for cleartext brokers. See TlsCompat.
                if (BROKER_URL.startsWith("wss://") || BROKER_URL.startsWith("ssl://")) {
                    socketFactory = TlsCompat.mqttSocketFactory(java.net.URI(BROKER_URL).host)
                }

                // Last Will for when the device goes offline unexpectedly, naming this session.
                armWill(this, topic)
            }
            this.connectOptions = connectOptions

            client?.setCallback(object : MqttCallbackExtended {
                override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                    Log.d(TAG, "Connection complete. Reconnected: $reconnect")

                    // Update connection status
                    isConnected = true
                    connectingSince = null
                    com.signagex.ai.data.diagnostics.ConnectivityHistory.connected(reconnect)
                    initialRetryCount = 0  // Reset retry counter on successful connect

                    publish(topic.plus("/player_status"), onlineStatus())

                    // Callback when connected
                    onConnected()

                    // Update the connection start time
                    timeConnectedStart = System.currentTimeMillis()
                }

                override fun connectionLost(cause: Throwable?) {
                    Log.d(TAG, "Connection lost", cause)

                    // Calculate total connection time
                    totalConnectedTime += System.currentTimeMillis() - timeConnectedStart
                    isConnected = false
                    frameInFlight.set(false)
                    com.signagex.ai.data.diagnostics.ConnectivityHistory.disconnected(cause)
                    // The automatic reconnect reuses these options: give it a new session, so
                    // this dead connection's Last Will (published by the broker later, maybe
                    // after the reconnect's `online`) cannot mark the screen offline.
                    connectOptions?.let { armWill(it, topic) }
                    onConnectionLost(cause)
                }

                override fun messageArrived(topic: String?, message: MqttMessage?) {
                    val msgStr = message.toString()
                    Log.d(TAG, "MQTT received topic=$topic bytes=${message?.payload?.size} retained=${message?.isRetained}")
                    if (topic?.endsWith("/remote/v2/command") == true && message?.isRetained == true) return

                    // SGX-031: Filter self-published messages to avoid echo loop.
                    // The app publishes to its own subscribed topic — the broker echoes it back.
                    // Parsing our own messages wastes CPU and can trigger redundant playlist reloads.
                    try {
                        val json = JSONObject(msgStr)
                        if (json.optString("action") == "android_ota_v1" && message?.isRetained == true) return
                        // The CMS publishes action_reboot retained, so the broker hands it over
                        // again after the reboot it caused. Mark it; the service decides.
                        // The same for publish_campaign, replayed on every reconnect: an unchanged
                        // replay must not restart playback (PlaylistReplay).
                        if (json.optString("action") in RETAINED_TAGGED_ACTIONS && message?.isRetained == true) {
                            onMessageReceived(topic!!, json.put(com.signagex.ai.data.mqtt.MqttMessageManager.RETAINED_FLAG, true).toString())
                            return
                        }
                        if (json.optString("sender") == "android") {
                            Log.d(TAG, "Ignoring self-published message on topic: $topic")
                            return
                        }
                    } catch (_: Exception) {
                        // Not JSON or no 'sender' field — pass through to handler
                    }

                    onMessageReceived(topic!!, msgStr)
                }

                override fun deliveryComplete(token: IMqttDeliveryToken?) {
                    Log.d(TAG, "Message delivered to topic: ${token?.topics?.joinToString()}")
                    successRequests++ // Increment success requests on successful delivery
                }
            })


            connectingSince = android.os.SystemClock.elapsedRealtime()
            // A late answer to an attempt that restartStuckConnect gave up on must not touch the
            // attempt that replaced it (a retry from it would close the new client).
            val attempt = ++connectAttempt
            client?.connect(connectOptions, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken) {
                    if (attempt != connectAttempt) return
                    connectingSince = null
                    Log.d(TAG, "Connected to broker: ${asyncActionToken.client.clientId}")
                }

                override fun onFailure(asyncActionToken: IMqttToken, exception: Throwable?) {
                    if (attempt != connectAttempt) {
                        Log.i(TAG, "Ignoring the answer to an abandoned connect attempt: ${exception?.message}")
                        return
                    }
                    connectingSince = null
                    // A network-change reconnect reported here after the automatic reconnect
                    // already succeeded: keep the live connection (see MqttConnectRetry).
                    if (!MqttConnectRetry.shouldRetry((exception as? MqttException)?.reasonCode, isConnected)) {
                        Log.i(TAG, "Connect attempt reported '${exception?.message}' while connected or connecting; keeping the current connection")
                        return
                    }
                    com.signagex.ai.data.diagnostics.ConnectivityHistory.connectFailed(exception, initialRetryCount + 1)
                    Log.e(
                        TAG,
                        "Failed to connect to broker: ${asyncActionToken.client.clientId}",
                        exception
                    )

                    // SGX-039: Retry initial connection with exponential backoff.
                    // isAutomaticReconnect ONLY works after a successful first connect.
                    // Without this, a WebSocket handshake timeout kills MQTT permanently.
                    if (initialRetryCount < maxInitialRetries) {
                        initialRetryCount++
                        val delayMs = (minOf(5000L * (1L shl (initialRetryCount - 1)), 60000L))
                        Log.i(TAG, "Scheduling initial connection retry $initialRetryCount/$maxInitialRetries in ${delayMs / 1000}s")
                        retryHandler.postDelayed({
                            if (isConnected) {
                                Log.i(TAG, "Connected meanwhile; initial connection retry dropped")
                            } else {
                                Log.i(TAG, "Retrying initial connection (attempt $initialRetryCount/$maxInitialRetries)...")
                                connectInternal(onConnected, onConnectionLost, onMessageReceived, topic)
                            }
                        }, delayMs)
                    } else {
                        // Never give up: a screen that boots before its network (or broker) is up
                        // would otherwise stay without MQTT — no CMS commands, no kiosk schedule —
                        // until someone restarts the app. Keep trying once a minute.
                        Log.e(TAG, "Exhausted all $maxInitialRetries initial connection retries; retrying every 60s")
                        retryHandler.postDelayed({
                            if (isConnected) {
                                Log.i(TAG, "Connected meanwhile; initial connection retry dropped")
                            } else {
                                Log.i(TAG, "Retrying initial connection (every 60s after $maxInitialRetries attempts)...")
                                connectInternal(onConnected, onConnectionLost, onMessageReceived, topic)
                            }
                        }, 60_000L)
                    }
                }
            })
        } catch (e: MqttException) {
            connectingSince = null
            Log.e(TAG, "MQTT exception", e)
        }
    }

    /** Stops the current client, if any, without waiting (its callbacks are detached first). */
    private fun closeClient() {
        val old = client ?: return
        client = null
        isConnected = false
        try { old.setCallback(null) } catch (_: Exception) {}
        try { if (old.isConnected) old.disconnect(0) } catch (_: Exception) {}
        try { old.unregisterResources() } catch (_: Exception) {}
        try { old.close() } catch (_: Exception) {}
    }

    /** The same MQTT client id for this install, so a reconnect replaces the old session. */
    private fun stableClientId(): String {
        val prefs = context.getSharedPreferences("mqtt_client", Context.MODE_PRIVATE)
        prefs.getString("client_id", null)?.let { return it }
        val id = "sgx-android-" + java.util.UUID.randomUUID().toString().replace("-", "").take(20)
        prefs.edit().putString("client_id", id).apply()
        return id
    }

    fun disconnect(onDisconnected: () -> Unit, onFailed: () -> Unit) {
        try {
            client?.disconnect(null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken) {
                    isConnected = false
                    Log.d(TAG, "Disconnected from broker")
                    onDisconnected()
                }

                override fun onFailure(asyncActionToken: IMqttToken, exception: Throwable?) {
                    Log.e(TAG, "Failed to disconnect from broker", exception)
                    onFailed()
                }
            })
        } catch (e: MqttException) {
            Log.e(TAG, "MQTT exception", e)
        }
    }

    fun isConnected(): Boolean {
        return isConnected
    }

    /**
     * @param retained null (default): retained only on `{code}/player_status` (MqttRetainPolicy).
     *        Everything else on `{code}` is NOT retained: a retained copy replaced the CMS's
     *        retained publish_campaign / action_delete there. Pass true only where a retained copy
     *        is the point (the remote view v2 hello).
     */
    fun publish(
        topic: String,
        message: String,
        onSuccess: () -> Unit,
        onFailed: () -> Unit,
        retained: Boolean? = null,
    ) {
        try {
            if (isConnected && client != null) {
                val mqttMessage = MqttMessage(message.toByteArray())
                client?.publish(topic,
                    mqttMessage.payload,
                    1,
                    MqttRetainPolicy.retain(topic, retained),
                    null,
                    object : IMqttActionListener {
                        override fun onSuccess(asyncActionToken: IMqttToken) {
                            Log.d(TAG, "Message published to topic: $topic")
                            onSuccess()
                        }

                        override fun onFailure(
                            asyncActionToken: IMqttToken,
                            exception: Throwable?,
                        ) {
                            Log.e(TAG, "Failed to publish message to topic: $topic", exception)
                            onFailed()
                        }
                    })
            } else {
                Log.d(TAG, "Client is not connected")
            }
        } catch (e: MqttException) {
            Log.e(TAG, "MQTT exception", e)
        }
    }

    /** @param retained see the overload above: null = retained only on `{code}/player_status`. */
    fun publish(topic: String, message: String, retained: Boolean? = null) {
        try {
            if (isConnected && client != null) {
                val mqttMessage = MqttMessage(message.toByteArray())
                client?.publish(topic,
                    mqttMessage.payload,
                    1,
                    MqttRetainPolicy.retain(topic, retained),
                    null,
                    object : IMqttActionListener {
                        override fun onSuccess(asyncActionToken: IMqttToken) {
                            Log.d(TAG, "Message published to topic: $topic")
                            successRequests++
                        }

                        override fun onFailure(
                            asyncActionToken: IMqttToken,
                            exception: Throwable?,
                        ) {
                            Log.e(TAG, "Failed to publish message to topic: $topic", exception)
                        }
                    })
            } else {
                Log.d(TAG, "Client is not connected")
            }
        } catch (e: MqttException) {
            Log.e(TAG, "MQTT exception", e)
            failedRequests++
        }
    }

    fun publishRemoteEvent(topic: String, payload: String): Boolean {
        if (!isConnected || client == null) return false
        return try {
            client!!.publish(topic, MqttMessage(payload.toByteArray(Charsets.UTF_8)).apply { qos = 1; isRetained = false })
            true
        } catch (_: Exception) { false }
    }

    private val frameInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    fun publishRemoteFrame(topic: String, bytes: ByteArray): Boolean {
        if (!isConnected || client == null || !frameInFlight.compareAndSet(false, true)) return false
        return try {
            client!!.publish(topic, MqttMessage(bytes).apply { qos = 0; isRetained = false }, null,
                object : IMqttActionListener {
                    override fun onSuccess(token: IMqttToken?) { frameInFlight.set(false) }
                    override fun onFailure(token: IMqttToken?, error: Throwable?) { frameInFlight.set(false) }
                })
            true
        } catch (_: Exception) { frameInFlight.set(false); false }
    }


    fun subscribe(
        topic: String,
        onSuccess: () -> Unit,
        onFailed: () -> Unit,
        qos: Int = 1, // Default QoS is set to 1
    ) {
        try {
            if (isConnected && client != null) {
                // Subscribe with the topic and QoS level
                // Player plugins (<code>/plugins) and CMS-set attributes (<code>/attrs) are retained,
                // so subscribing delivers the latest of each (backend PLAYER_PLUGIN_CONTRACT §1).
                // The kiosk schedule (<code>/kiosk) is retained too (KIOSK_CAMPAIGN_CONTRACT).
                client?.subscribe(
                    arrayOf(topic, "$topic/remote/v2/command", "$topic/plugins", "$topic/attrs", "$topic/kiosk"),
                    intArrayOf(qos, qos, qos, qos, qos), null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken) {
                        Log.d(TAG, "Successfully subscribed to topic: $topic")
                        subscribedTopics.add(topic)  // SGX-009: track subscription
                        onSuccess()
                        successRequests++
                    }

                    override fun onFailure(asyncActionToken: IMqttToken, exception: Throwable?) {
                        Log.e(TAG, "Failed to subscribe to topic: $topic", exception)
                        onFailed()
                        failedRequests++
                    }
                })
            } else {
                Log.d(TAG, "Client is not connected. Cannot subscribe to topic: $topic")
            }
        } catch (e: MqttException) {
            Log.e(TAG, "Error during MQTT subscription", e)
            failedRequests++  // Increment failed requests
            onFailed()  // Trigger failure callback in case of exception
        }
    }


    // SGX-009: Returns true only if the topic was previously successfully subscribed
    fun isSubscribed(topic: String): Boolean = subscribedTopics.contains(topic)

    fun unsubscribe(topic: String, onSuccess: () -> Unit, onFailed: () -> Unit) {
        try {
            if (isConnected && client != null) {
                client?.unsubscribe(arrayOf(topic, "$topic/remote/v2/command", "$topic/#"), null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken) {
                        Log.d(TAG, "Unsubscribed from topic: $topic")
                        subscribedTopics.remove(topic)  // SGX-009: remove from tracking
                        onSuccess()
                    }

                    override fun onFailure(asyncActionToken: IMqttToken, exception: Throwable?) {
                        Log.e(TAG, "Failed to unsubscribe from topic: $topic", exception)
                        onFailed()
                        failedRequests++
                    }
                })
            } else {
                Log.d(TAG, "Client is not connected")
            }
        } catch (e: MqttException) {
            Log.e(TAG, "MQTT exception", e)
            failedRequests++
        }
    }

    fun getMqttStats(): Map<String, Any> {
        val now = System.currentTimeMillis()
        val totalRunTime = now - appStartTime  // Total app runtime
        val connectedDuration =
            totalConnectedTime + if (isConnected) (now - timeConnectedStart) else 0
        val timeConnectedPercent = if (totalRunTime > 0) {
            (connectedDuration * 100 / totalRunTime).toInt()
        } else 0

        // Log the stats for debugging
        Log.d(
            TAG,
            "Mqtt stats: success_requests=${getSuccessRequests()}, failed_requests=${getFailedRequests()} time_connected_percent=${getTimeConnectedPercent()}"
        )

        // Return only the three desired stats
        return mapOf(
            "success_requests" to getSuccessRequests(),
            "failed_requests" to failedRequests,
            "time_connected_percent" to getTimeConnectedPercent()
        )
    }

    // Function to get the success requests count
    fun getSuccessRequests(): Int {
        return successRequests
    }

    // Function to get the failed requests count
    fun getFailedRequests(): Int {
        return failedRequests
    }

    // Function to get the time connected percentage
    fun getTimeConnectedPercent(): Int {
        val now = System.currentTimeMillis()
        val totalRunTime = now - appStartTime  // Total app runtime
        val connectedDuration =
            totalConnectedTime + if (isConnected) (now - timeConnectedStart) else 0
        return if (totalRunTime > 0) {
            (connectedDuration * 100 / totalRunTime).toInt()
        } else {
            0
        }
    }


    companion object {
        private const val TAG = "MqttClientHelper"

        // SGX: Flavor-aware broker URL — production vs staging resolved at build time
        private val BROKER_URL = BuildConfig.MQTT_BROKER_URL

        /** CMS messages handed on with MqttMessageManager.RETAINED_FLAG when the broker replays them. */
        private val RETAINED_TAGGED_ACTIONS = setOf("action_reboot", "publish_campaign", "action_delete")
    }
}
