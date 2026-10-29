package com.signagex.ai.data.appsdk

import android.content.Context
import android.util.Log
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Publishes `app_event` messages from web apps (`signage.sendEvent`) on the player's MQTT
 * topic. Guide §8.
 *
 * Events are queued on disk first and published from there, so one sent while the screen is
 * offline still reaches the CMS once it reconnects, with its original `date_time`. The queue
 * is capped at [MAX_QUEUED]: the backend accepts 200 per hour anyway, so a longer outage keeps
 * the most recent events rather than the oldest.
 */
@Singleton
class AppEventPublisher @Inject constructor(
    context: Context,
    private val mqttClientHelper: MqttClientHelper,
    private val sharedPrefsHelper: SharedPrefsHelper,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val limiter = SlidingWindowLimiter(AppSdkRules.MAX_EVENTS_PER_HOUR, HOUR_MS)

    /**
     * Ids handed to MQTT but not yet acknowledged, with when they were sent, so overlapping
     * flushes don't double-send. publish() can fail without calling back at all (it swallows
     * MqttException), so a mark older than [IN_FLIGHT_TIMEOUT_MS] no longer blocks a retry.
     */
    private val inFlight = HashMap<String, Long>()

    init {
        scope.launch {
            while (true) {
                delay(FLUSH_INTERVAL_MS)
                flushSafely()
            }
        }
    }

    /** Queues [event] (an `app_event` message without `sender`) and tries to send it now. */
    fun enqueue(event: JSONObject) {
        synchronized(lock) {
            if (!limiter.tryAcquire()) {
                Log.w(TAG, "dropping app_event '${event.optString("code")}': over 200 per hour")
                return
            }
            val queue = readQueue()
            queue.put(JSONObject().put("id", UUID.randomUUID().toString()).put("event", event))
            while (queue.length() > MAX_QUEUED) queue.remove(0)
            writeQueue(queue)
        }
        scope.launch { flushSafely() }
    }

    /** An exception escaping a coroutine on this scope would take the whole player down. */
    private fun flushSafely() {
        try {
            flush()
        } catch (e: Exception) {
            Log.e(TAG, "app_event flush failed; retrying on the next tick", e)
        }
    }

    private fun flush() {
        val topic = sharedPrefsHelper.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
        if (topic.isNullOrBlank() || !mqttClientHelper.isConnected()) return

        val now = System.currentTimeMillis()
        val pending = synchronized(lock) {
            inFlight.values.removeAll { now - it > IN_FLIGHT_TIMEOUT_MS }
            val queue = readQueue()
            (0 until queue.length()).mapNotNull { queue.optJSONObject(it) }
                .filter { item ->
                    // Not putIfAbsent: that is API 24 and this player still runs on Android 5.1.
                    val id = item.optString("id")
                    if (id in inFlight) false else { inFlight[id] = now; true }
                }
        }

        for (item in pending) {
            val id = item.optString("id")
            val payload = JSONObject(item.getJSONObject("event").toString())
                .put("action", "app_event")
                .put("sender", "player")
            mqttClientHelper.publish(
                topic, payload.toString(),
                onSuccess = { remove(id) },
                onFailed = { synchronized(lock) { inFlight.remove(id) } },
                retained = false,
            )
        }
    }

    private fun remove(id: String) = synchronized(lock) {
        inFlight.remove(id)
        val queue = readQueue()
        val kept = JSONArray()
        for (i in 0 until queue.length()) {
            val item = queue.optJSONObject(i) ?: continue
            if (item.optString("id") != id) kept.put(item)
        }
        writeQueue(kept)
    }

    private fun readQueue(): JSONArray = try {
        JSONArray(prefs.getString(KEY_QUEUE, null) ?: "[]")
    } catch (e: Exception) {
        Log.e(TAG, "app_event queue unreadable — starting empty", e)
        JSONArray()
    }

    private fun writeQueue(queue: JSONArray) {
        prefs.edit().putString(KEY_QUEUE, queue.toString()).apply()
    }

    companion object {
        private const val TAG = "AppEventPublisher"
        private const val PREFS_NAME = "signagex.app.events"
        private const val KEY_QUEUE = "queue"
        private const val MAX_QUEUED = 200
        private const val HOUR_MS = 60 * 60 * 1000L
        private const val FLUSH_INTERVAL_MS = 30_000L
        private const val IN_FLIGHT_TIMEOUT_MS = 60_000L
    }
}
