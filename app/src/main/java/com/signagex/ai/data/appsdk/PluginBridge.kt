package com.signagex.ai.data.appsdk

import android.util.Log
import android.webkit.JavascriptInterface
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager
import org.json.JSONObject

/**
 * The `SignageXPlugin` JavaScript interface (backend docs/PLAYER_PLUGIN_CONTRACT.md §2) for the
 * CMS's built-in catalogue plugins (Weather and the like). Their runtime script calls
 * `window.SignageXPlugin.setAttributes / getLocation / log`; uploaded plugin apps use the
 * `window.signage` SDK through [SignageXHost] instead. Both are injected into every plugin page,
 * so either kind of plugin can write its values.
 *
 * Calls arrive on a WebView background thread; each one only stores and hands work on.
 */
class PluginBridge(
    private val instanceId: String,
    private val pluginName: String,
    private val controller: AppSdkController,
    private val logManager: LogQueueManager?,
) {
    @Volatile var released = false

    /** `{"instance_id": "...", "attrs": {"temperature": 21.5}}`. The instance id is always ours. */
    @JavascriptInterface
    fun setAttributes(json: String?) {
        if (released || json.isNullOrBlank()) return
        try {
            val attrs = JSONObject(json).optJSONObject("attrs") ?: return
            controller.setPluginAttributes(instanceId, attrs)
        } catch (e: Exception) {
            Log.w(TAG, "plugin $pluginName ($instanceId) sent unreadable attributes: ${e.message}")
        }
    }

    /** `{"lat": .., "lng": ..}` from the device or the CMS, or "" when unknown. */
    @JavascriptInterface
    fun getLocation(): String {
        if (released) return ""
        val here = controller.currentCoordinates() ?: return ""
        return JSONObject().put("lat", here.first).put("lng", here.second).toString()
    }

    /** Player log; `error` lines also go to the CMS Events tab. */
    @JavascriptInterface
    fun log(level: String?, message: String?) {
        if (released) return
        val text = message.orEmpty().take(1000)
        if (level.equals("error", ignoreCase = true)) {
            Log.e(TAG, "[plugin $pluginName] $text")
            runCatching { logManager?.addLog("player_logs", "Plugin $pluginName: $text", LogLevel.ERROR, "") }
        } else {
            Log.i(TAG, "[plugin $pluginName] $text")
        }
    }

    companion object {
        private const val TAG = "PluginBridge"
        const val JS_NAME = "SignageXPlugin"
    }
}
