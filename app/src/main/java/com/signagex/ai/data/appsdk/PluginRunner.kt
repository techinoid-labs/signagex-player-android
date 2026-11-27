package com.signagex.ai.data.appsdk

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Player plugins (OnSign "plugin apps", backend docs/PLAYER_PLUGIN_CONTRACT.md §1a, §2).
 *
 * The CMS sends the complete list of plugins this screen runs on `<player_code>/plugins`
 * (retained, so it arrives on every reconnect). Each one is a web page that runs hidden in the
 * background, all of them at once and independently of what is on screen, and talks to the
 * rest of the player only through player attributes, via the same `window.signage` SDK bridge
 * as visible web apps ([SignageXHost] + [AppSdkController]).
 *
 * - New plugin: start it. Gone from the list: stop it. `version` changed: reload it.
 * - The list is kept on disk, so plugins start again after a reboot before MQTT is back.
 * - A crashed renderer only takes that plugin down; it is restarted after a short delay.
 *
 * Everything here runs on the main thread (WebView requires it).
 */
@Singleton
class PluginRunner @Inject constructor(
    private val context: Context,
    private val controller: AppSdkController,
    private val logManager: com.signagex.ai.utils.LogQueueManager,
) {
    data class Spec(val instanceId: String, val name: String, val url: String, val version: String)

    private class Running(val spec: Spec, val webView: WebView, val host: SignageXHost, val bridge: PluginBridge)

    private val main = Handler(Looper.getMainLooper())
    private val running = LinkedHashMap<String, Running>()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** What is running now, for logs and diagnostics. */
    fun runningIds(): Set<String> = running.keys.toSet()

    /** Starts whatever the last list said (after a reboot), before MQTT delivers it again. */
    fun restore() {
        val saved = prefs.getString(KEY_LIST, null) ?: return
        runCatching { apply(parse(JSONArray(saved)), persist = false) }
            .onFailure { Log.e(TAG, "saved plugin list is unreadable; waiting for the CMS", it) }
    }

    /** `publish_player_plugins` → `data.plugins`. */
    fun onPublish(message: JSONObject) {
        val list = message.optJSONObject("data")?.optJSONArray("plugins") ?: JSONArray()
        apply(parse(list), persist = true)
    }

    fun stopAll() = main.post { running.keys.toList().forEach { stop(it) } }

    /**
     * Stops every plugin and forgets the saved list, so nothing is restored after a restart.
     * Used when the screen is unpaired or transferred to another organisation.
     */
    fun clearAll() {
        prefs.edit().remove(KEY_LIST).apply()
        stopAll()
    }

    private fun apply(specs: List<Spec>, persist: Boolean) {
        main.post {
            val wanted = specs.associateBy { it.instanceId }
            // Stop what is gone, or changed (it is started again below with its new page).
            for (id in running.keys.toList()) {
                val now = running[id]?.spec
                val next = wanted[id]
                if (next == null || next.version != now?.version || next.url != now.url) stop(id)
            }
            for (spec in specs) if (spec.instanceId !in running) start(spec)
            Log.i(TAG, "Plugins running: ${running.values.joinToString { "${it.spec.name} (${it.spec.instanceId})" }.ifEmpty { "none" }}")
            if (persist) {
                val json = JSONArray()
                specs.forEach {
                    json.put(
                        JSONObject().put("instance_id", it.instanceId).put("name", it.name)
                            .put("url", it.url).put("version", it.version)
                    )
                }
                prefs.edit().putString(KEY_LIST, json.toString()).apply()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun start(spec: Spec) {
        try {
            val webView = WebView(context)
            val host = SignageXHost(webView, spec.instanceId, controller, NoItemControl)
            // A plugin is never on screen, but it runs as if it were: OnSign plugins start
            // their timers on `signageVisible` like any app.
            host.visible = true
            webView.settings.apply {
                javaScriptEnabled = true
                // Pages render at the size they were designed and previewed at. Android WebView
                // otherwise scales all text by the box's system font size (0.85 on "Small").
                textZoom = 100
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            webView.addJavascriptInterface(host, SignageXHost.JS_NAME)
            // Catalogue plugins (Weather, ...) talk through `SignageXPlugin`, not the SDK.
            val bridge = PluginBridge(spec.instanceId, spec.name, controller, logManager)
            webView.addJavascriptInterface(bridge, PluginBridge.JS_NAME)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    // Only the plugin's own page may talk to the player (not a page it links to).
                    host.pageAllowed = SignageXHost.instanceIdFrom(url) != null || url == spec.url
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                    false

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    Log.e(TAG, "Plugin ${spec.name} (${spec.instanceId}) crashed; restarting in ${RESTART_DELAY_MS / 1000}s")
                    val current = running[spec.instanceId]
                    if (current?.webView === view) {
                        stop(spec.instanceId)
                        main.postDelayed({ if (spec.instanceId !in running) start(spec) }, RESTART_DELAY_MS)
                    }
                    return true
                }
            }
            // Never attached to a window: give it a size so layout-dependent code works.
            webView.layout(0, 0, PLUGIN_SIZE_PX, PLUGIN_SIZE_PX)
            webView.visibility = View.INVISIBLE
            webView.onResume()
            webView.resumeTimers()
            controller.register(host)
            host.size = PLUGIN_SIZE_PX to PLUGIN_SIZE_PX
            running[spec.instanceId] = Running(spec, webView, host, bridge)
            // Allowed before loading: onPageStarted arrives asynchronously, and a refused
            // hello() makes the SDK give up, so the plugin could never write its values.
            host.pageAllowed = true
            webView.loadUrl(spec.url)
            Log.i(TAG, "Started plugin ${spec.name} (${spec.instanceId}) from ${spec.url}")
        } catch (e: Exception) {
            Log.e(TAG, "Could not start plugin ${spec.name} (${spec.instanceId})", e)
        }
    }

    private fun stop(instanceId: String) {
        val r = running.remove(instanceId) ?: return
        controller.unregister(r.host)
        r.host.release()
        r.bridge.released = true
        runCatching {
            r.webView.stopLoading()
            r.webView.loadUrl("about:blank")
            r.webView.removeJavascriptInterface(SignageXHost.JS_NAME)
            r.webView.removeJavascriptInterface(PluginBridge.JS_NAME)
            r.webView.destroy()
        }
        Log.i(TAG, "Stopped plugin ${r.spec.name} ($instanceId)")
    }

    private fun parse(list: JSONArray): List<Spec> = (0 until list.length()).mapNotNull { i ->
        val o = list.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("instance_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val url = o.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
        Spec(id, o.optString("name", id), url, o.optString("version", url))
    }

    /** A plugin plays no item, so there is nothing to stop. */
    private object NoItemControl : SignageXHost.ItemControl {
        override fun stopThisItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean) {}
        override fun stopCurrentCampaign() {}
    }

    companion object {
        private const val TAG = "PluginRunner"
        private const val PREFS_NAME = "signagex.player.plugins"
        private const val KEY_LIST = "plugins"
        private const val RESTART_DELAY_MS = 10_000L
        private const val PLUGIN_SIZE_PX = 320
        const val ACTION_PUBLISH = "publish_player_plugins"
    }
}
