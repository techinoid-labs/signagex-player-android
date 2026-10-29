package com.signagex.ai.data.appsdk

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

/**
 * The native half of the web app JavaScript API (`window.signage`), bound into one web app
 * WebView as `window.SignageXHost`. The SDK half is already inside every web app page the
 * backend serves; the player injects no JavaScript of its own.
 *
 * One instance per WebView, because size, visibility and playbackInfo differ per app. All
 * shared behaviour (attributes, events, location) lives in [AppSdkController].
 *
 * The two @JavascriptInterface methods run on a WebView binder thread, so everything they read
 * is @Volatile and set from the main thread by the owning fragment.
 */
class SignageXHost(
    private val webView: WebView,
    val instanceId: String,
    private val controller: AppSdkController,
    val itemControl: ItemControl,
) {
    /** What the page may ask of the item it is playing as. Implemented by the zone. */
    interface ItemControl {
        fun stopThisItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean)
        fun stopCurrentCampaign()
    }

    private val main = Handler(Looper.getMainLooper())

    /**
     * True only while the WebView shows the web app page it was created for. The interface
     * object stays bound across navigations, so a link out of the app to an arbitrary page
     * must not be able to talk to the player.
     */
    @Volatile var pageAllowed = false

    /** No preloading in this player: a web app WebView is on screen from the moment it loads. */
    @Volatile var visible = true

    /** Zone size in CSS pixels, or null before the first layout. */
    @Volatile var size: Pair<Int, Int>? = null

    /** `playbackInfo()` as a JSON string; see [AppSdkController.playbackInfo]. */
    @Volatile var playbackInfo: String? = null

    /** Set once the page got its welcome; state pushes before that would arrive unheard. */
    @Volatile var welcomed = false
        private set

    @Volatile private var released = false

    @JavascriptInterface
    fun hello(json: String): String {
        if (!pageAllowed || released) return ""
        val hello = runCatching { JSONObject(json) }.getOrNull() ?: return ""
        if (hello.optInt(PROTOCOL_KEY) != PROTOCOL_VERSION) return ""
        return try {
            val welcome = controller.welcomeFor(this).toString()
            welcomed = true
            welcome
        } catch (e: Exception) {
            // An empty answer makes the SDK wait a second and then run standalone, which is
            // exactly how the app behaved before the bridge existed.
            Log.e(TAG, "could not build welcome for $instanceId", e)
            ""
        }
    }

    @JavascriptInterface
    fun postMessage(json: String) {
        if (!pageAllowed || released) return
        val msg = runCatching { JSONObject(json) }.getOrNull() ?: return
        if (msg.optInt(PROTOCOL_KEY) != PROTOCOL_VERSION) return
        if (msg.optString("type") == "hello") {
            // The SDK re-sends hello this way when the synchronous hello() answered "", and
            // then waits up to a second for a welcome through receive().
            main.post { if (!released) sendWelcome() }
            return
        }
        if (msg.optString("type") != "call") return
        val method = msg.optString("method")
        if (method.isEmpty()) return
        val id = if (msg.has("id")) msg.optInt("id", -1).takeIf { it >= 0 } else null
        val args = msg.optJSONArray("args") ?: JSONArray()
        main.post { if (!released) controller.onCall(this, method, args, id) }
    }

    private fun sendWelcome() {
        try {
            send(controller.welcomeFor(this))
            welcomed = true
        } catch (e: Exception) {
            Log.e(TAG, "could not build welcome for $instanceId", e)
        }
    }

    /** Sends a state / event / result message to the page. Safe from any thread. */
    fun send(message: JSONObject) {
        if (released) return
        message.put(PROTOCOL_KEY, PROTOCOL_VERSION)
        // JSONObject.quote produces a fully escaped JS string literal, so nothing inside the
        // message can terminate it and run as script.
        val js = "window.__signagexSdk && window.__signagexSdk.receive(" +
            JSONObject.quote(message.toString()) + ")"
        main.post {
            if (released) return@post
            runCatching { webView.evaluateJavascript(js, null) }
                .onFailure { Log.w(TAG, "could not deliver message to $instanceId", it) }
        }
    }

    fun sendState(state: JSONObject) = send(JSONObject().put("type", "state").put("state", state))

    fun sendEvent(name: String, detail: JSONObject? = null) = send(
        JSONObject().put("type", "event").put("name", name).apply { detail?.let { put("detail", it) } }
    )

    fun sendResult(id: Int, value: Any?) =
        send(JSONObject().put("type", "result").put("id", id).put("value", value ?: JSONObject.NULL))

    fun sendError(id: Int, error: String) =
        send(JSONObject().put("type", "result").put("id", id).put("error", error))

    /** Called before the WebView is destroyed; nothing is delivered or accepted afterwards. */
    fun release() {
        released = true
        pageAllowed = false
    }

    companion object {
        private const val TAG = "SignageXHost"

        /** Name the SDK looks for on `window`. */
        const val JS_NAME = "SignageXHost"

        private const val PROTOCOL_KEY = "__signagex"
        const val PROTOCOL_VERSION = 1

        /** Path segment that marks a SignageX web app page; the instance id follows it. */
        private const val WEB_APP_PATH = "/web-app-instance-offline/"

        /**
         * The app instance id from a web app page URL
         * (`.../v1/web-app-instance-offline/<instanceId>?v=...`), or null when [url] is not
         * one. Only such pages get a host.
         */
        fun instanceIdFrom(url: String?): String? {
            val path = url?.substringBefore('?')?.substringBefore('#') ?: return null
            val index = path.indexOf(WEB_APP_PATH)
            if (index < 0) return null
            return path.substring(index + WEB_APP_PATH.length).trim('/').takeIf { it.isNotEmpty() }
        }
    }
}
