package com.signagex.ai.ui.kiosk

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.signagex.ai.data.kiosk.KioskApproval
import com.signagex.ai.data.kiosk.KioskCampaignManager
import com.signagex.ai.data.kiosk.KioskCoverage
import com.signagex.ai.data.kiosk.KioskPageState
import com.signagex.ai.data.kiosk.kioskWhere
import com.signagex.ai.data.tts.PlayerTtsEngine
import org.json.JSONObject

/**
 * Puts the running kiosk campaign over scheduled signage: a full-screen WebView on the CMS
 * /kiosk-play page, in its own layer above the signage zones (which keep playing, paused and
 * uncounted, underneath — see [KioskCoverage]).
 *
 * The page reports its state through the `SignageXKiosk` JS channel it already speaks
 * (`{"type":"kiosk-state","state":…}`), with the `sxk:<state>` title as a fallback. Android's
 * WebView has no speechSynthesis, so read-aloud is replaced in the page by a shim that hands the
 * text to the player's text-to-speech engine.
 *
 * [blocked] (set by the activity) hides the kiosk while the screen must show something else: the
 * pairing or stopped screen, off-hours, or a Local API trigger set to play on top.
 */
class KioskSurface(
    private val layer: FrameLayout,
    approvalLayer: FrameLayout,
    private val kiosk: KioskCampaignManager,
    private val tts: PlayerTtsEngine,
) : KioskCampaignManager.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val prompt = KioskApprovalPrompt(approvalLayer) { approval, approve, done ->
        kiosk.decideApproval(approval, approve, done)
    }

    private var webView: WebView? = null
    private var loadedUrl: String? = null
    private var released = false

    /** Why the kiosk may not cover the screen now (null: it may). */
    private val blocks = mutableSetOf<String>()

    fun setBlocked(reason: String, value: Boolean) {
        val changed = if (value) blocks.add(reason) else blocks.remove(reason)
        if (changed) {
            Log.i(TAG, if (value) "kiosk held back: $reason" else "kiosk no longer held back by $reason")
            render()
        }
    }

    init {
        kiosk.addListener(this)
        render()
        onApprovalChanged(kiosk.approvalPrompt)
    }

    override fun onKioskChanged() = render()

    override fun onReloadRequested() {
        val view = webView ?: return
        loadedUrl?.let {
            Log.i(TAG, "reloading ${kioskWhere(it)}")
            tts.stopIfOwner(TTS_OWNER)
            view.loadUrl(it)
        }
    }

    override fun onEndSessionRequested() {
        webView?.evaluateJavascript("window.__sxKioskEndSession && window.__sxKioskEndSession()", null)
    }

    override fun onBackRequested() {
        // One screen back inside the kiosk (the page has no browser history).
        webView?.evaluateJavascript("window.__sxKioskBack && window.__sxKioskBack()", null)
    }

    override fun onApprovalChanged(approval: KioskApproval?) {
        // The prompt is for the person at the screen: not over the pairing/stopped screen.
        prompt.show(if (blocks.contains(BLOCK_SCREEN)) null else approval)
    }

    /** Shows, swaps or removes the page to match the manager. */
    private fun render() {
        if (released) return
        val active = kiosk.active
        val show = kiosk.showing && active != null && blocks.isEmpty()
        if (!show) {
            if (webView != null) {
                Log.i(TAG, "kiosk page removed (${if (blocks.isEmpty()) "signage" else blocks.joinToString()})")
                destroyWebView()
            }
            kiosk.setPageVisible(false)
            layer.visibility = View.GONE
            KioskCoverage.set(false)
            onApprovalChanged(kiosk.approvalPrompt)
            return
        }
        val url = active!!.playerUrl
        val view = webView ?: createWebView().also { webView = it }
        if (loadedUrl != url) {
            tts.stopIfOwner(TTS_OWNER)
            loadedUrl = url
            Log.i(TAG, "loading ${active.label} at ${kioskWhere(url)}")
            view.loadUrl(url)
        }
        layer.visibility = View.VISIBLE
        kiosk.setPageVisible(true)
        view.requestFocus()
        KioskCoverage.set(true)
        onApprovalChanged(kiosk.approvalPrompt)
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(): WebView {
        // Local builds only: inspect the kiosk page with chrome://inspect. Never in production.
        if (com.signagex.ai.BuildConfig.FLAVOR == "local") WebView.setWebContentsDebuggingEnabled(true)
        val view = WebView(layer.context)
        view.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        with(view.settings) {
            javaScriptEnabled = true
            // Pages render at the size they were designed and previewed at. Android WebView
            // otherwise scales all text by the box's system font size (0.85 on "Small").
            textZoom = 100
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }
        view.addJavascriptInterface(StateBridge(), "SignageXKiosk")
        view.addJavascriptInterface(SpeechBridge(), SPEECH_BRIDGE)
        view.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                // Fallback for a page without the JS channel; the same states either way.
                val state = KioskPageState.fromTitle(title)
                if (state != KioskPageState.NONE) kiosk.onPageState(state)
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                // Every load replaces the page, so the read-aloud shim goes in again each time.
                view?.evaluateJavascript(SPEECH_SHIM, null)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame != true) return
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) "${error?.errorCode} ${error?.description}" else ""
                kiosk.onPageLoadFailed("code $code at ${kioskWhere(loadedUrl.orEmpty())}".trim())
            }

            @Deprecated("API < 23")
            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) return
                if (failingUrl != null && failingUrl != loadedUrl) return
                kiosk.onPageLoadFailed("code $errorCode $description at ${kioskWhere(loadedUrl.orEmpty())}")
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?) {
                if (request?.isForMainFrame != true) return
                val status = response?.statusCode ?: return
                if (status >= 400) kiosk.onPageLoadFailed("HTTP $status at ${kioskWhere(loadedUrl.orEmpty())}")
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                // The page's renderer died (out of memory): drop this WebView and start a new one,
                // rather than letting the whole player crash with it.
                Log.w(TAG, "kiosk page renderer gone (crash=${if (Build.VERSION.SDK_INT >= 26) detail?.didCrash() else null})")
                main.post {
                    destroyWebView()
                    kiosk.onPageLoadFailed("the page's renderer stopped")
                    render()
                }
                return true
            }
        }
        layer.removeAllViews()
        layer.addView(view)
        return view
    }

    private fun destroyWebView() {
        val view = webView ?: return
        webView = null
        loadedUrl = null
        tts.stopIfOwner(TTS_OWNER)
        try {
            layer.removeView(view)
            view.stopLoading()
            view.loadUrl("about:blank")
            view.removeJavascriptInterface("SignageXKiosk")
            view.removeJavascriptInterface(SPEECH_BRIDGE)
            view.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "kiosk WebView teardown: ${e.message}")
        }
    }

    fun release() {
        if (released) return
        kiosk.removeListener(this)
        destroyWebView()
        prompt.show(null)
        KioskCoverage.set(false)
        released = true
    }

    /** `window.SignageXKiosk.postMessage(json)` from /kiosk-play (any thread → main). */
    private inner class StateBridge {
        @JavascriptInterface
        fun postMessage(message: String?) {
            val json = try { JSONObject(message ?: return) } catch (_: Exception) { return }
            if (json.optString("type") != "kiosk-state") return
            val state = KioskPageState.of(json.optString("state"))
            if (state != KioskPageState.NONE) kiosk.onPageState(state)
        }
    }

    /** Read-aloud from the page's replaced speechSynthesis. Text is never logged. */
    private inner class SpeechBridge {
        @JavascriptInterface
        fun speak(text: String?, lang: String?) {
            val words = text?.trim().orEmpty()
            if (words.isEmpty()) return
            Log.i(TAG, "read-aloud: ${words.length} characters (${lang.orEmpty()})")
            tts.speak(TTS_OWNER, words.take(MAX_SPEECH_CHARS), lang?.takeIf { it.isNotBlank() })
        }

        @JavascriptInterface
        fun cancel() {
            tts.stopIfOwner(TTS_OWNER)
        }
    }

    companion object {
        private const val TAG = "Kiosk"
        private const val TTS_OWNER = "kiosk"
        private const val SPEECH_BRIDGE = "SignageXKioskSpeech"
        private const val MAX_SPEECH_CHARS = 4000

        /** The pairing / stopped / off-hours screen is up. */
        const val BLOCK_SCREEN = "screen"

        /** A Local API trigger set to play on top shows above the kiosk. */
        const val BLOCK_TRIGGER = "trigger on top"

        /** Replaces the page's (missing) speechSynthesis with one that speaks through the player. */
        private val SPEECH_SHIM = """
            (function () {
              if (window.__sxKioskSpeech || !window.$SPEECH_BRIDGE) return;
              window.__sxKioskSpeech = true;
              var bridge = window.$SPEECH_BRIDGE;
              function Utterance(text) {
                this.text = text == null ? '' : String(text);
                this.lang = ''; this.rate = 1; this.pitch = 1; this.volume = 1; this.voice = null;
                this.onstart = null; this.onend = null; this.onerror = null;
                this.onpause = null; this.onresume = null; this.onboundary = null; this.onmark = null;
              }
              Utterance.prototype.addEventListener = function () {};
              Utterance.prototype.removeEventListener = function () {};
              var synth = {
                speaking: false, pending: false, paused: false, onvoiceschanged: null,
                speak: function (u) {
                  if (!u) return;
                  try { bridge.speak(String(u.text || ''), String(u.lang || document.documentElement.lang || '')); } catch (e) {}
                },
                cancel: function () { try { bridge.cancel(); } catch (e) {} },
                pause: function () {}, resume: function () {},
                getVoices: function () { return []; },
                addEventListener: function () {}, removeEventListener: function () {}
              };
              try { Object.defineProperty(window, 'SpeechSynthesisUtterance', { value: Utterance, configurable: true, writable: true }); } catch (e) { window.SpeechSynthesisUtterance = Utterance; }
              try { Object.defineProperty(window, 'speechSynthesis', { value: synth, configurable: true }); } catch (e) { window.speechSynthesis = synth; }
            })();
        """.trimIndent()
    }
}
