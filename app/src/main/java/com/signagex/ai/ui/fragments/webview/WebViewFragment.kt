package com.signagex.ai.ui.fragments.webview

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.signagex.ai.FragmentFactory
import com.signagex.ai.R
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.transit.TransitDataSource
import com.signagex.ai.data.transit.TransitJsBridge
import com.signagex.ai.data.tts.PlayerTtsEngine
import com.signagex.ai.data.webapp.SignageJsBridge
import com.signagex.ai.ui.fragments.BaseFragment
import dagger.hilt.android.AndroidEntryPoint
import com.signagex.ai.utils.FileUtils.getFilePath
import org.json.JSONObject
import javax.inject.Inject

@AndroidEntryPoint
class WebViewFragment : BaseFragment() {

    private var webView: WebView? = null
    private val pageHandler = Handler(Looper.getMainLooper())

    // SGX-060: Transit data published by demoTDM, surfaced to web apps in this WebView.
    @Inject
    lateinit var transitDataSource: TransitDataSource

    // Web apps cannot speak on their own: Android WebView has no Web Speech API. The MPMedia
    // widgets call window.signage.ttsSpeak instead, which SignageJsBridge serves from here.
    @Inject
    lateinit var ttsEngine: PlayerTtsEngine

    @Inject
    lateinit var sharedPrefsHelper: SharedPrefsHelper

    // The web app JavaScript API (window.signage, backend APP_SDK_CONTRACT): player
    // attributes, attrchanged, events. Same bridge the hidden plugin pages use.
    @Inject
    lateinit var appSdkController: com.signagex.ai.data.appsdk.AppSdkController

    private var sdkHost: com.signagex.ai.data.appsdk.SignageXHost? = null

    /** Set while a publish holds the last picture until this page has painted (ScreenHandover). */
    private var handoverToken: Int? = null

    /** Scopes speech to this page, so one zone's teardown cannot silence another's. */
    private val ttsOwner: String = "webview-${hashCode()}"

    private val transitListener = TransitDataSource.Listener { json -> publishTransitObject(json) }

    // SGX-049: Retry loading if page renders blank (contentHeight == 0)
    private var loadRetryCount = 0
    private val maxLoadRetries = 3
    private val retryDelayMs = 1000L
    private var currentUrl: String? = null

    // Frozen-page watchdog (same steps as the Linux player, see WebStallPolicy).
    private val stallPolicy = com.signagex.ai.data.webapp.WebStallPolicy()
    private var stallProbeWorks = false
    private var stallProbing = false
    private var stallEscalating = false
    private val stallProbe = object : Runnable {
        override fun run() {
            probeFrozen()
            pageHandler.postDelayed(this, STALL_PROBE_INTERVAL_MS)
        }
    }

    companion object {
        private const val TAG = "WebViewFragment"
        private const val STALL_PROBE_INTERVAL_MS = 10_000L
        private const val STALL_PROBE_TIMEOUT_MS = 5_000L
        private const val STALL_PREFS = "signagex.web.stall"
        private const val KEY_RESTART_AT = "restart_at"
        private const val KEY_REBOOT_AT = "reboot_at"
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_webview, container, false)
        webView = view.findViewById(R.id.web_view)
        // A publish is holding the last picture on screen: it waits for this page's first paint.
        handoverToken = com.signagex.ai.ui.player.ScreenHandoverOverlay.waitFor()
        setupWebView()
        startTransitListening()
        loadUrl()
        stallPolicy.reset(System.currentTimeMillis())
        pageHandler.postDelayed(stallProbe, STALL_PROBE_INTERVAL_MS)
        return view
    }

    override fun onStop() {
        super.onStop()
        // SGX-050: Don't destroy WebView here — it's still attached to the window.
        // releaseWebViewResources() is called in onDestroyView() instead.
    }

    override fun onDestroyView() {
        super.onDestroyView()
        pageHandler.removeCallbacksAndMessages(null)
        handoverDone()
        stopTransitListening()
        // Without this an announcement keeps playing over whatever content replaced this card.
        ttsEngine.stopIfOwner(ttsOwner)
        releaseWebViewResources()
    }

    private fun setupWebView() {
        webView?.apply {
            applyRenderingMode()
            settings.apply {
                javaScriptEnabled = true
                // Pages render at the size they were designed and previewed at. Android WebView
                // otherwise scales all text by the box's system font size (0.85 on "Small").
                textZoom = 100
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }

            // SGX-062: Chromium paints an opaque white base behind every page unless it is told
            // otherwise, and it ignores the android:background drawable set in the layout. That
            // white is what covered the zone underneath when one web app was layered over
            // another. Setting it here routes through to the renderer, so wherever the page
            // itself paints nothing, the zone below shows through.
            setBackgroundColor(Color.TRANSPARENT)

            // SGX-060: Bound before any load so the interface exists on first page evaluation.
            addJavascriptInterface(TransitJsBridge(transitDataSource), TransitJsBridge.JS_NAME)

            // Likewise bound before loading: the widgets test for window.signage while their
            // script is first evaluated, and fall back to running silent if it is not there yet.
            addJavascriptInterface(
                SignageJsBridge(
                    tts = ttsEngine,
                    prefs = sharedPrefsHelper,
                    viewportWidth = { webView?.width ?: 0 },
                    viewportHeight = { webView?.height ?: 0 },
                    onStopCampaign = { requestStopCampaign() },
                    owner = ttsOwner,
                ),
                SignageJsBridge.JS_NAME,
            )
            // A SignageX web app page gets the SDK bridge, bound before the first load.
            if (media?.mediaType == FragmentFactory.WEB_APP_INSTANCE) {
                val instanceId = com.signagex.ai.data.appsdk.SignageXHost.instanceIdFrom(media?.mediaUrl)
                    ?: media?.id?.toString()
                if (!instanceId.isNullOrBlank()) {
                    val host = com.signagex.ai.data.appsdk.SignageXHost(
                        this, instanceId, appSdkController,
                        object : com.signagex.ai.data.appsdk.SignageXHost.ItemControl {
                            override fun stopThisItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean) {
                                pageHandler.postDelayed({ requestStopCampaign() }, delayMs.coerceAtLeast(0))
                            }
                            override fun stopCurrentCampaign() = requestStopCampaign()
                        },
                    )
                    addJavascriptInterface(host, com.signagex.ai.data.appsdk.SignageXHost.JS_NAME)
                    appSdkController.register(host)
                    sdkHost = host
                }
            }

            // Binding takes a second or two; start it now rather than on the first phrase, which
            // a widget asks for about half a second after its first card renders.
            ttsEngine.init()

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    Log.d(TAG, "Navigating to URL: $url")
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    stallPolicy.reset(System.currentTimeMillis())
                    // Only the web app page this zone loaded may use the bridge (it is served
                    // from the cache as file://, so it is matched by URL, not by path).
                    sdkHost?.pageAllowed = url != null &&
                        (url == currentUrl || com.signagex.ai.data.appsdk.SignageXHost.instanceIdFrom(url) != null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view == null || view !== this@WebViewFragment.webView) return
                    if (url != null && url != "about:blank") handoverAfterPaint(view)
                    // SGX-060: Deliver what we already hold so the page need not wait for
                    // demoTDM's next write to render its first frame.
                    publishTransitObject(transitDataSource.latestTransitObject)
                    // SGX-049: Check if page rendered content or is blank.
                    // After DownloadManager completes, the file may not be fully flushed.
                    // WebView loads an empty/partial file → blank white page.
                    pageHandler.postDelayed({
                        val wv = webView ?: return@postDelayed
                        if (wv.contentHeight == 0 && loadRetryCount < maxLoadRetries) {
                            loadRetryCount++
                            Log.w(TAG, "Page loaded blank (contentHeight=0), retrying ($loadRetryCount/$maxLoadRetries) in ${retryDelayMs}ms")
                            pageHandler.postDelayed({
                                currentUrl?.let { urlToLoad ->
                                    Log.d(TAG, "Retrying load: $urlToLoad")
                                    webView?.loadUrl(urlToLoad)
                                }
                            }, retryDelayMs)
                        } else if (wv.contentHeight > 0) {
                            Log.d(TAG, "Page loaded successfully (contentHeight=${wv.contentHeight})")
                        }
                    }, 300) // small delay to let WebView measure content
                }

                @Deprecated("Deprecated in Java")
                override fun onReceivedError(
                    view: WebView?, errorCode: Int, description: String?, failingUrl: String?,
                ) {
                    Log.e(TAG, "Error loading page: $description")
                    // The page failed: no point holding the old picture for it.
                    handoverDone()
                }
            }
        }
    }

    /**
     * Relays a page's `signage.stopCurrentCampaign()` to the player.
     *
     * Goes through a broadcast rather than a direct call: this fragment is one zone among several
     * and has no handle on the view model that owns playback, and the call arrives on the
     * WebView's JS thread. PlayerViewModel decides what to advance and rate-limits repeats.
     */
    /**
     * One watchdog probe: is the page still answering, and still drawing frames? Skipped (and
     * the deadline restarted) while the page is not on screen, the screen is off or a kiosk
     * covers it, since a hidden page is allowed to stop drawing.
     */
    private fun probeFrozen() {
        val wv = webView ?: return
        if (stallProbing || stallEscalating) return
        // Keep this watchdog entirely local to the UI. PowerManager.isInteractive performs
        // synchronous Binder IPC: on Qbic firmware a stalled system_server blocked this
        // very watchdog for >10 seconds. Lifecycle/window visibility and the JS visibility
        // result below already gate probing without waiting for an Android system service.
        if (!isResumed || !wv.isShown || wv.windowVisibility != View.VISIBLE ||
            com.signagex.ai.data.kiosk.KioskCoverage.covering) {
            stallPolicy.reset(System.currentTimeMillis())
            return
        }
        stallProbing = true
        var settled = false
        val timeout = Runnable {
            if (!settled) {
                settled = true
                onStallProbe(null, true)
            }
        }
        pageHandler.postDelayed(timeout, STALL_PROBE_TIMEOUT_MS)
        try {
            wv.evaluateJavascript(com.signagex.ai.data.webapp.WebStallPolicy.FRAME_PROBE) { raw ->
                if (settled) return@evaluateJavascript
                settled = true
                pageHandler.removeCallbacks(timeout)
                val answer = raw?.trim()?.removeSurrounding("\"")
                if (answer != null && answer.contains('|')) {
                    onStallProbe(answer.substringBefore('|'), answer.substringAfterLast('|') != "hidden")
                } else {
                    onStallProbe(null, true)
                }
            }
        } catch (e: Exception) {
            settled = true
            pageHandler.removeCallbacks(timeout)
            stallProbing = false
            Log.w(TAG, "freeze probe failed: ${e.message}")
        }
    }

    private fun onStallProbe(frames: String?, visible: Boolean) {
        stallProbing = false
        if (webView == null) return
        if (frames != null) stallProbeWorks = true
        // A page this probe never got an answer from at all (navigating, blocked script)
        // is not judged: only a page that answered once and then stopped.
        if (!stallProbeWorks) return
        val prefs = context?.getSharedPreferences(STALL_PREFS, android.content.Context.MODE_PRIVATE) ?: return
        val wasRecovering = stallPolicy.recovering
        val action = stallPolicy.sample(
            now = System.currentTimeMillis(),
            frames = frames,
            visible = visible,
            lastRestart = prefs.getLong(KEY_RESTART_AT, 0L).takeIf { it > 0 },
            lastReboot = prefs.getLong(KEY_REBOOT_AT, 0L).takeIf { it > 0 },
        )
        if (wasRecovering && !stallPolicy.recovering) {
            Log.i(TAG, "frozen page moving again")
            reportStall("Screen content is moving again after an automatic reload", com.signagex.ai.utils.LogLevel.INFO)
        }
        when (action) {
            com.signagex.ai.data.webapp.WebStallPolicy.Action.NONE -> Unit
            com.signagex.ai.data.webapp.WebStallPolicy.Action.RELOAD -> {
                Log.w(TAG, "page froze, reloading")
                reportStall("Screen content froze; reloading the page automatically", com.signagex.ai.utils.LogLevel.WARNING)
                currentUrl?.let { webView?.loadUrl(it) } ?: webView?.reload()
            }
            com.signagex.ai.data.webapp.WebStallPolicy.Action.RESTART_PLAYER,
            com.signagex.ai.data.webapp.WebStallPolicy.Action.REBOOT -> {
                stallEscalating = true
                val reboot = action == com.signagex.ai.data.webapp.WebStallPolicy.Action.REBOOT
                prefs.edit().putLong(if (reboot) KEY_REBOOT_AT else KEY_RESTART_AT, System.currentTimeMillis()).commit()
                reportStall(
                    if (reboot) "Screen content froze again after a restart; rebooting the screen"
                    else "Screen content froze again after a reload; restarting the player",
                    com.signagex.ai.utils.LogLevel.ERROR,
                )
                val appContext = ctxOrNull() ?: return
                // Give the log a moment to go out first (the log queue is sent every 10 s).
                pageHandler.postDelayed({
                    Thread {
                        if (reboot && com.signagex.ai.data.PlayerSettings.rebootPlayer()) return@Thread
                        com.signagex.ai.data.settings.PlayerConfigRuntime.restartApp(appContext)
                    }.start()
                }, 12_000L)
            }
        }
    }

    /**
     * The page has loaded: report it to the held picture once its content is actually on screen.
     * API 23+ asks the renderer (visual state callback: the DOM as of now will be drawn in the
     * next frame); older WebViews have no such callback. Either way a short settle follows, as
     * on Linux, for script that paints right after load.
     */
    private fun handoverAfterPaint(view: WebView) {
        if (handoverToken == null) return
        val settle = Runnable { handoverDone() }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            try {
                view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        pageHandler.postDelayed(settle, com.signagex.ai.ui.player.ScreenHandover.PAGE_PAINT_MS)
                    }
                })
                return
            } catch (e: Exception) {
                Log.w(TAG, "visual state callback unavailable: ${e.message}")
            }
        }
        pageHandler.postDelayed(settle, com.signagex.ai.ui.player.ScreenHandover.PAGE_PAINT_MS)
    }

    /** This page no longer keeps the held picture (painted, failed, or gone). Once per page. */
    private fun handoverDone() {
        val token = handoverToken ?: return
        handoverToken = null
        com.signagex.ai.ui.player.ScreenHandoverOverlay.done(token)
    }

    private fun ctxOrNull(): android.content.Context? = context?.applicationContext

    /** Health signal for the CMS: the backend matches these exact openings (screen health). */
    private fun reportStall(message: String, level: com.signagex.ai.utils.LogLevel) {
        runCatching { logManager.addLog("player_logs", message, level, "") }
    }

    private fun requestStopCampaign() {
        val ctx = context ?: return
        LocalBroadcastManager.getInstance(ctx)
            .sendBroadcast(Intent(SignageJsBridge.ACTION_STOP_CAMPAIGN))
    }

    private fun loadUrl() {
        media?.let { mediaData ->
            val urlToLoad = if (mediaData.mediaType == FragmentFactory.WEB_APP_INSTANCE) {
                val filePath = getFilePath(mediaData.mediaUrl ?: "", requireActivity())
                val file = java.io.File(filePath)

                if (file.exists()) {
                    // SGX-049: Wait for file to have content (DownloadManager may not have flushed yet)
                    if (file.length() == 0L) {
                        Log.w(TAG, "Web-app-instance file exists but is empty (0 bytes), waiting for flush...")
                        pageHandler.postDelayed({ loadUrl() }, 500)
                        return
                    }
                    Log.d(TAG, "Loading web-app-instance from cache: $filePath (${file.length()} bytes)")
                    "file://$filePath"
                } else {
                    Log.w(TAG, "Web-app-instance file not found in cache, loading from URL: ${mediaData.mediaUrl}")
                    mediaData.mediaUrl
                }
            } else {
                val mediaUrl = mediaData.mediaUrl ?: ""
                if (mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) {
                    val filePath = getFilePath(mediaUrl, requireActivity())
                    val file = java.io.File(filePath)
                    if (file.exists()) {
                        "file://$filePath"
                    } else {
                        mediaUrl
                    }
                } else {
                    val filePath = getFilePath(mediaUrl, requireActivity())
                    "file://$filePath"
                }
            }

            if (urlToLoad != null) {
                currentUrl = urlToLoad
                loadRetryCount = 0
                // Allow the bridge for the page we are about to load *before* loading it.
                // onPageStarted reaches the UI thread asynchronously, and a page served from
                // the local cache can run its script (the SDK's synchronous hello()) first; the
                // bridge then refused the handshake, the SDK gave up, and the app showed no
                // attribute values for that whole slot. onPageStarted still revokes access if
                // the page navigates anywhere else.
                sdkHost?.pageAllowed = true
                Log.d(TAG, "Loading URL: $urlToLoad")
                webView?.loadUrl(urlToLoad)
            } else {
                Log.e(TAG, "URL is null for media: ${mediaData.id}")
            }
        }
    }

    /**
     * SGX-060: Starts listening to demoTDM while this WebView is on screen.
     *
     * Registration is scoped to the fragment view rather than the process, so the player only
     * talks to the transit provider while a web app is actually being played. TransitDataSource
     * reference counts, so several zones each hosting a WebView share one observer.
     */
    private fun startTransitListening() {
        transitDataSource.start()
        transitDataSource.addListener(transitListener)
    }

    private fun stopTransitListening() {
        transitDataSource.removeListener(transitListener)
        transitDataSource.stop()
    }

    /**
     * SGX-060: Pushes a transit object into the page as a `signagex-transit` window event.
     *
     * Web apps that poll SignageXTransit.getTransitObject() on a timer ignore this; it is here
     * so an event-driven page can update the moment demoTDM publishes instead of up to a second
     * later. Arrives on the observer thread, so it hops to the main thread to touch the WebView.
     */
    private fun publishTransitObject(json: String?) {
        val payload = json ?: return
        pageHandler.post {
            val wv = webView ?: return@post
            // JSONObject.quote emits a fully escaped JS string literal, so provider content
            // cannot terminate the literal and execute as script.
            val script = "window.dispatchEvent(new CustomEvent(" +
                "'${TransitJsBridge.JS_EVENT}',{detail:${JSONObject.quote(payload)}}));"
            runCatching { wv.evaluateJavascript(script, null) }
                .onFailure { Log.w(TAG, "Failed to deliver transit object to WebView", it) }
        }
    }

    private fun releaseWebViewResources() {
        sdkHost?.let {
            appSdkController.unregister(it)
            it.release()
        }
        sdkHost = null
        val wv = webView ?: return
        webView = null // Late page callbacks must not target a detached or replacement view.
        wv.apply {
            webViewClient = WebViewClient()
            stopLoading()
            loadUrl("about:blank")
            webChromeClient = null
            removeAllViews()
            destroy()
        }
        webView = null
    }

    private fun handleBackPress(): Boolean {
        return if (webView?.canGoBack() == true) {
            webView?.goBack()
            true
        } else {
            false
        }
    }
}

