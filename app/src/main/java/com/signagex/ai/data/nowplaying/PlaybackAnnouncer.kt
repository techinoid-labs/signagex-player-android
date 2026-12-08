package com.signagex.ai.data.nowplaying

import android.util.Log
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The playback line `Playing campaign: <name> (<id>)` (`player_logs`, December contract C2).
 *
 * The backend reads it (PLAYBACK_LOG) for the "playing" status, the assistant, and the 45 s check
 * after a screen comes online: a screen that sends no such line has its content re-sent. So it is:
 * - sent only when what is playing changes (one campaign looping is one line, not one per loop);
 * - sent once more after every MQTT (re)connect, the line the 45 s check waits for;
 * - forgotten when nothing plays, so the same campaign is news again afterwards;
 * - published straight to MQTT, never through the log queue that data saving batches.
 */
class PlaybackLine {
    private var announced: String? = null

    /** The line to send now for [name] / [id], or null when it is what was last announced. */
    @Synchronized
    fun announce(name: String?, id: String?): String? {
        val line = format(name, id)
        if (line == announced) return null
        announced = line
        return line
    }

    /** The last line again (after a reconnect), or null when nothing is playing. */
    @Synchronized
    fun reannounce(): String? = announced

    /** Nothing on screen now: the next campaign is news again, even the same one. */
    @Synchronized
    fun forget() {
        announced = null
    }

    companion object {
        fun format(name: String?, id: String?): String {
            val label = name.orEmpty().trim()
            val ref = id.orEmpty().trim()
            return if (ref.isEmpty()) "Playing campaign: $label" else "Playing campaign: $label ($ref)"
        }

        /** The `player_logs` message; [dateTime] in the format of the player's other log lines. */
        fun message(line: String, dateTime: String): JSONObject = JSONObject()
            .put("action", "player_logs")
            .put("log", line)
            .put("name", "")
            .put("type", "INFO")
            .put("date_time", dateTime)
            .put("sender", "android")
    }
}

@Singleton
class PlaybackAnnouncer @Inject constructor(
    private val mqtt: MqttClientHelper,
    private val prefs: SharedPrefsHelper,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val state = PlaybackLine()

    /** A campaign or playlist started on screen. */
    fun playing(name: String?, id: String?) {
        state.announce(name, id)?.let(::send)
    }

    /** Called after every MQTT (re)connect. */
    fun reannounce() {
        state.reannounce()?.let(::send)
    }

    fun nothingPlaying() = state.forget()

    private fun send(line: String) {
        val topic = prefs.getString(PREF_DEVICE_CODE)
        if (topic.isNullOrEmpty()) return
        // Main thread, like NowPlayingReporter: the Paho Android client's service binding is not
        // safe to call from IO threads. Not connected: dropped; the reconnect sends it again.
        scope.launch {
            try {
                val dateTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                mqtt.publish(topic, PlaybackLine.message(line, dateTime).toString(), retained = false)
                Log.i(TAG, line)
            } catch (e: Exception) {
                Log.w(TAG, "playback line not sent: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "PlaybackAnnouncer"
    }
}
