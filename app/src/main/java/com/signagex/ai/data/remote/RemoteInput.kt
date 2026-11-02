package com.signagex.ai.data.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.signagex.ai.data.service.GestureDispatchService
import com.signagex.ai.data.screencapture.CaptureProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.coroutines.resume

/** Never interpolate untrusted text inside shell double quotes. */
object RemoteInput {
    fun quote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"
    fun rootText(text: String): String {
        require(text.length <= 512 && text.all { it.code in 32..126 } && !text.contains("%s")) { "unsupported_text" }
        return "input text " + quote(text.replace(" ", "%s"))
    }
    suspend fun execute(context: android.content.Context, input: JSONObject, width: Int, height: Int): String {
        val action = input.getString("action")
        val service = GestureDispatchService.getInstance()
        val text = input.optString("message")
        if (action == "send_text" && text.length == 1) {
            val prefs = com.signagex.ai.data.repository.SharedPrefsHelper(context)
            val bindings = com.signagex.ai.data.interactivity.InteractivityMatcher.parse(prefs.getString(com.signagex.ai.data.repository.SharedPrefsHelper.PREF_DEVICE_INTERACTIVITY).orEmpty())
            if (bindings.any { item -> item.keyPress.orEmpty().any { it.trim().equals(text, ignoreCase = true) } }) {
                androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(context).sendBroadcast(
                    android.content.Intent(com.signagex.ai.data.mqtt.MqttMessageManager.REMOTE_KEY_PRESS).putExtra(com.signagex.ai.data.mqtt.MqttMessageManager.EXTRA_KEY, text.lowercase()))
                return "executed"
            }
        }
        if (action == "send_text") {
            require(text.length <= 512 && !text.contains('\u0000')) { "invalid_text" }
            // Replace the focused field literally. Older Android exposes hints as node.text.
            if (service != null) {
                val inserted = withContext(Dispatchers.Main) {
                    val root = service.rootInActiveWindow
                    val node = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    try {
                        if (node == null || !node.isEditable) false else {
                            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                            })
                        }
                    } finally { node?.recycle(); root?.recycle() }
                }
                return if (inserted) "executed" else "no_focused_text_field"
            }
        }
        fun point(p: JSONObject): Pair<Int, Int> {
            val x = p.getDouble("x"); val y = p.getDouble("y")
            require(x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0) { "invalid_coordinates" }
            return Pair((x * width).toInt().coerceIn(0, width - 1), (y * height).toInt().coerceIn(0, height - 1))
        }
        val a = if (action == "scroll") point(input.getJSONObject("hold")) else if (action in listOf("click", "long_press")) point(input) else Pair(0, 0)
        val b = if (action == "scroll") point(input.getJSONObject("release")) else a
        val command = when (action) {
            "press_back" -> "input keyevent 4"
            "press_home" -> "input keyevent 3"
            "send_text" -> rootText(text)
            "click" -> "input tap ${a.first} ${a.second}"
            "scroll", "long_press" -> "input swipe ${a.first} ${a.second} ${b.first} ${b.second} ${if (action == "long_press") 700 else 300}"
            else -> error("unsupported")
        }
        val exit = try { CaptureProcess.run(ProcessBuilder("su", "-c", command).start(), 2500) }
            catch (e: kotlinx.coroutines.TimeoutCancellationException) { return "timeout" }
            catch (_: java.io.IOException) { -1 }
        if (exit == 0) return "executed"
        if (service == null) return "permission_required"
        return withContext(Dispatchers.Main) {
            when (action) {
                "press_back", "press_home" -> if (service.performGlobalAction(if (action == "press_back") AccessibilityService.GLOBAL_ACTION_BACK else AccessibilityService.GLOBAL_ACTION_HOME)) "executed" else "failed"
                "click", "scroll", "long_press" -> {
                    if (Build.VERSION.SDK_INT < 24) "unsupported" else withTimeout(2000) {
                        suspendCancellableCoroutine { continuation ->
                            val path = Path().apply { moveTo(a.first.toFloat(), a.second.toFloat()); if (action == "scroll") lineTo(b.first.toFloat(), b.second.toFloat()) }
                            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, if (action == "long_press") 700 else 300)).build()
                            val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                                override fun onCompleted(g: GestureDescription?) { if (continuation.isActive) continuation.resume("executed") }
                                override fun onCancelled(g: GestureDescription?) { if (continuation.isActive) continuation.resume("cancelled") }
                            }, null)
                            if (!accepted && continuation.isActive) continuation.resume("failed")
                        }
                    }
                }
                else -> "no_focused_field_or_unsupported_text"
            }
        }
    }
}
