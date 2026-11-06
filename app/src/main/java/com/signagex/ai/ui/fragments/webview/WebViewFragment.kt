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

    /** Scopes speech to this page, so one zone's teardown cannot silence another's. */
    private val ttsOwner: String = "webview-${hashCode()}"

    private val transitListener = TransitDataSource.Listener { json -> publishTransitObject(json) }

    // SGX-049: Retry loading if page renders blank (contentHeight == 0)
    private var loadRetryCount = 0
    private val maxLoadRetries = 3
    private val retryDelayMs = 1000L
    private var currentUrl: String? = null

    companion object {
        private const val TAG = "WebViewFragment"
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_webview, container, false)
        webView = view.findViewById(R.id.web_view)
        setupWebView()
        startTransitListening()
        loadUrl()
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
                    // Only the web app page this zone loaded may use the bridge (it is served
                    // from the cache as file://, so it is matched by URL, not by path).
                    sdkHost?.pageAllowed = url != null &&
                        (url == currentUrl || com.signagex.ai.data.appsdk.SignageXHost.instanceIdFrom(url) != null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view == null || view !== this@WebViewFragment.webView) return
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

