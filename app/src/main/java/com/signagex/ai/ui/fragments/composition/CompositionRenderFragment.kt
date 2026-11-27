package com.signagex.ai.ui.fragments.composition

import com.signagex.ai.ui.fragments.webview.applyRenderingMode
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.lifecycle.lifecycleScope
import com.google.gson.Gson
import com.signagex.ai.BuildConfig
import com.signagex.ai.R
import com.signagex.ai.domain.model.common.CompositionData
import com.signagex.ai.domain.model.common.CompositionObject
import com.signagex.ai.ui.fragments.BaseFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class CompositionRenderFragment : BaseFragment() {

    private var webView: WebView? = null
    private var pageReady = false
    private var feedJob: Job? = null
    /** Feeds bound in this composition, and the last data loaded for each. */
    private val feedIds = linkedSetOf<String>()
    private val feedData = mutableMapOf<String, String>()

    companion object {
        private const val TAG = "CompositionRenderFrag"
        /** How often bound feeds are re-loaded, so changes to their data show. */
        private const val FEED_REFRESH_MS = 60_000L
        private val gson = Gson()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_webview, container, false)
        webView = view.findViewById(R.id.web_view)
        setupWebView()
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val composition = media?.settings?.composition
        if (composition == null) {
            Log.e(TAG, "No composition data found in media settings, skipping")
            playNextMedia()
            return
        }
        loadComposition(composition)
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
                useWideViewPort = true
                loadWithOverviewMode = true
                mediaPlaybackRequiresUserGesture = false
            }
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    Log.d(TAG, "Composition HTML loaded")
                    pageReady = true
                    // Feeds that arrived before the page was ready.
                    feedData.forEach { (id, json) -> pushFeed(id, json) }
                }

                @Deprecated("Deprecated in Java")
                override fun onReceivedError(
                    view: WebView?, errorCode: Int, description: String?, failingUrl: String?,
                ) {
                    Log.e(TAG, "Error rendering composition: $description")
                }
            }
        }
    }

    private fun loadComposition(composition: CompositionData) {
        val canvasWidth = composition.width.toIntOrNull() ?: 625
        val canvasHeight = composition.height.toIntOrNull() ?: 625
        Log.d(TAG, "Rendering composition '${composition.name}' (${canvasWidth}x${canvasHeight}), objects: ${composition.objects.size}")
        feedIds.clear()
        val html = buildCompositionHtml(composition.objects, canvasWidth, canvasHeight)
        webView?.loadDataWithBaseURL("https://signagexai.com", html, "text/html", "UTF-8", null)
        if (feedIds.isNotEmpty()) startFeedLoop()
    }

    /**
     * Loads every bound feed now and again every [FEED_REFRESH_MS], handing each
     * to the page, which picks and cycles the rows. Fetched here rather than by
     * the page itself: the page is a data: document, so its own request to the
     * API would be cross-origin.
     */
    private fun startFeedLoop() {
        feedJob?.cancel()
        feedJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                for (id in feedIds.toList()) {
                    val json = withContext(Dispatchers.IO) { fetchFeed(id) }
                    if (json != null && feedData[id] != json) {
                        feedData[id] = json
                        pushFeed(id, json)
                    }
                }
                delay(FEED_REFRESH_MS)
            }
        }
    }

    private fun fetchFeed(id: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("${BuildConfig.BASE_URL}data-feed/$id").openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
            }
            if (connection.responseCode !in 200..299) {
                Log.w(TAG, "Data feed $id: HTTP ${connection.responseCode}")
                null
            } else {
                connection.inputStream.bufferedReader().use { it.readText() }
            }
        } catch (e: Exception) {
            // Offline: keep showing the last data (or the saved text).
            Log.w(TAG, "Data feed $id not loaded: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun pushFeed(id: String, json: String) {
        if (!pageReady) return
        // The response is JSON, so it is already a valid JS expression.
        webView?.evaluateJavascript("window.sgxFeed && window.sgxFeed(${gson.toJson(id)}, $json);", null)
    }

    private fun buildCompositionHtml(
        objects: List<CompositionObject>,
        canvasWidth: Int,
        canvasHeight: Int,
    ): String {
        val objectsHtml = objects.joinToString("\n") { buildObjectHtml(it) }
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset='utf-8'>
                <meta name='viewport' content='width=device-width, initial-scale=1'>
                <style>
                    * { margin: 0; padding: 0; box-sizing: border-box; }
                    html, body { width: 100%; height: 100%; overflow: hidden; background: white; }
                    #composition-canvas { position: absolute; left: 0; top: 0; width: ${canvasWidth}px; height: ${canvasHeight}px; overflow: hidden; transform-origin: 0 0; }
                </style>
            </head>
            <body>
                <div id="composition-canvas">
                    $objectsHtml
                </div>
                <script>
                    // Stretch the design canvas over the whole zone, each axis on its own,
                    // like images, videos and layouts: a zone of another shape is filled,
                    // never banded. (The page used to fit the width only, which left a blank
                    // band, or cut the bottom off, whenever the shapes differed.)
                    (function () {
                        function fit() {
                            var c = document.getElementById('composition-canvas');
                            if (!c || !window.innerWidth || !window.innerHeight) return;
                            c.style.transform = 'scale(' + (window.innerWidth / $canvasWidth) + ',' + (window.innerHeight / $canvasHeight) + ')';
                        }
                        window.addEventListener('resize', fit);
                        fit();
                    })();
                </script>
                <script>$DATA_FEED_RUNTIME</script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun esc(text: String?): String = (text ?: "")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("'", "&#39;").replace("\"", "&quot;")

    /** The binding, for the page's runtime; empty when the element isn't bound. */
    private fun feedAttr(obj: CompositionObject): String {
        val binding = obj.properties?.dataFeed ?: return ""
        val feedId = binding.feedId?.takeIf { it.isNotBlank() } ?: return ""
        if (binding.columnId.isNullOrBlank()) return ""
        feedIds += feedId
        return " data-sgx-feed='${esc(gson.toJson(binding))}' data-sgx-id='${esc(obj.id)}'"
    }

    private fun buildObjectHtml(obj: CompositionObject): String {
        val x = obj.x.toDoubleOrNull() ?: 0.0
        val y = obj.y.toDoubleOrNull() ?: 0.0
        val w = obj.width.toDoubleOrNull() ?: 0.0
        val h = obj.height.toDoubleOrNull() ?: 0.0
        val props = obj.properties
        if (props?.hidden == true) return ""
        val rotate = props?.rotation?.takeIf { it != 0.0 }?.let { "transform:rotate(${it}deg);transform-origin:top left;" } ?: ""
        val wrapStyle = "position:absolute;left:${x}px;top:${y}px;width:${w}px;height:${h}px;overflow:hidden;$rotate"
        val feed = feedAttr(obj)

        return when (obj.type) {
            "content" -> when {
                props?.kind == "web-app-iframe" && props.iframeSrc != null ->
                    "<iframe src='${esc(props.iframeSrc)}'$feed style='${wrapStyle}border:none;' scrolling='no'></iframe>"
                // A feed-bound image may have no saved file: the feed supplies it.
                props?.download_url != null || props?.remoteSrc != null || feed.isNotEmpty() ->
                    "<img src='${esc(props?.download_url ?: props?.remoteSrc ?: "")}'$feed style='${wrapStyle}object-fit:cover;' loading='eager'>"
                else -> ""
            }
            "text" -> {
                val text = props?.text
                // Built from the element's own settings. The saved `html` uses
                // React-style property names (fontSize:, textAlign:) that are not
                // CSS, so it rendered at the default size, font and alignment.
                if (text != null || feed.isNotEmpty()) {
                    val fontSize = props?.fontSize ?: 16.0
                    val fontFamily = props?.fontFamily ?: "Arial, sans-serif"
                    val fill = props?.fill ?: "black"
                    val stroke = props?.strokeWidth?.takeIf { it > 0 }?.let { "-webkit-text-stroke-width:${it}px;" } ?: ""
                    val shadow = props?.shadowBlur?.takeIf { it > 0 }?.let { "text-shadow:0 0 ${it}px rgba(0,0,0,0.5);" } ?: ""
                    "<div$feed style='${wrapStyle}font-size:${fontSize}px;font-family:${esc(fontFamily)};color:${esc(fill)};$stroke${shadow}display:flex;align-items:center;justify-content:center;text-align:center;white-space:pre-wrap;word-break:break-word;'>${esc(text)}</div>"
                } else {
                    val htmlContent = props?.html
                    if (!htmlContent.isNullOrEmpty()) "<div style='$wrapStyle'>$htmlContent</div>" else ""
                }
            }
            "shape" -> {
                val svgContent = props?.download_url ?: ""
                "<div style='$wrapStyle'>$svgContent</div>"
            }
            "sticker" -> {
                val src = props?.remoteSrc ?: props?.download_url ?: ""
                "<img src='${esc(src)}' style='${wrapStyle}object-fit:contain;' loading='eager'>"
            }
            else -> {
                Log.w(TAG, "Unknown composition object type: ${obj.type}")
                ""
            }
        }
    }

    override fun onDestroyView() {
        feedJob?.cancel()
        feedJob = null
        pageReady = false
        super.onDestroyView()
        webView?.apply {
            stopLoading()
            webChromeClient = null
            removeAllViews()
            destroy()
        }
        webView = null
    }
}

/**
 * The page side of data feed elements, the same rules as the composition
 * editor's preview (Canvas.tsx): pick the active rows ("all", or "match" on a
 * column), start at the initial row (or the remembered position when cycle
 * reset is off), advance by `step` every `cycleDuration` seconds and wrap; a
 * numeric rowMode always shows that row. Text elements get the value as text,
 * images and iframes as their source. The native side calls
 * window.sgxFeed(id, response) with each load of a feed.
 */
private const val DATA_FEED_RUNTIME = """
(function () {
  var feeds = {};
  var timers = {};
  function valueOf(row, col) {
    if (!row || !col || !row.column_values) return '';
    var v = row.column_values[col.name];
    if (v === undefined) v = row.column_values[col.id];
    if (v === undefined || v === null) return '';
    if (typeof v === 'string') {
      try { var p = JSON.parse(v); if (p && typeof p === 'object') v = p; else return v; } catch (e) { return v; }
    }
    if (typeof v === 'object') return v.dataUrl || v.url || v.src || v.fileUrl || v.link || JSON.stringify(v);
    return String(v);
  }
  function activeRows(feed, b) {
    var rows = (feed.rows || []).slice().sort(function (a, c) { return (a.order_index || 0) - (c.order_index || 0); });
    if (b.rowMode === 'match' && b.matchColumnId && b.matchValue) {
      var mc = (feed.columns || []).filter(function (c) { return c.id === b.matchColumnId; })[0];
      if (mc) rows = rows.filter(function (r) {
        var v = r.column_values ? (r.column_values[mc.name] !== undefined ? r.column_values[mc.name] : r.column_values[mc.id]) : undefined;
        return String(v) === String(b.matchValue);
      });
    }
    return rows;
  }
  function show(el, value) {
    if (!value) return;
    var tag = el.tagName;
    if (tag === 'IMG' || tag === 'IFRAME') { if (el.getAttribute('src') !== value) el.setAttribute('src', value); }
    else if (el.textContent !== value) el.textContent = value;
  }
  function bind(el) {
    var b; try { b = JSON.parse(el.getAttribute('data-sgx-feed')); } catch (e) { return; }
    var feed = feeds[b.feedId]; if (!feed) return;
    var col = (feed.columns || []).filter(function (c) { return c.id === b.columnId; })[0];
    if (!col) return;
    var key = 'sgx_feed_' + el.getAttribute('data-sgx-id') + '_' + b.feedId;
    var fixed = parseInt(b.rowMode, 10);
    if (b.rowMode !== 'all' && b.rowMode !== 'match' && !isNaN(fixed)) {
      var all = activeRows(feed, b);
      show(el, valueOf(all[Math.max(0, fixed - 1)], col));
      return;
    }
    var rows = activeRows(feed, b);
    if (!rows.length) return;
    var idx = el.__sgxIdx;
    if (idx === undefined) {
      idx = Math.max(0, (Number(b.initialRow) || 1) - 1);
      if (!b.enableCycleReset) {
        try { var s = Number(localStorage.getItem(key)); if (!isNaN(s) && localStorage.getItem(key) !== null) idx = s; } catch (e) {}
      }
    }
    if (idx >= rows.length) idx = idx % rows.length;
    el.__sgxIdx = idx;
    show(el, valueOf(rows[idx], col));
    var id = el.getAttribute('data-sgx-id');
    if (timers[id]) return;
    var step = Number(b.step) || 1;
    var every = Math.max(1, Number(b.cycleDuration) || 30) * 1000;
    timers[id] = setInterval(function () {
      var f = feeds[b.feedId]; if (!f) return;
      var r = activeRows(f, b); if (!r.length) return;
      el.__sgxIdx = (el.__sgxIdx + step) % r.length;
      if (!b.enableCycleReset) { try { localStorage.setItem(key, String(el.__sgxIdx)); } catch (e) {} }
      show(el, valueOf(r[el.__sgxIdx], col));
    }, every);
  }
  window.sgxFeed = function (feedId, response) {
    var feed = response && (response.dataFeed || response);
    if (!feed) return;
    feeds[feedId] = feed;
    var els = document.querySelectorAll('[data-sgx-feed]');
    for (var i = 0; i < els.length; i++) {
      try { var b = JSON.parse(els[i].getAttribute('data-sgx-feed')); if (b.feedId === feedId) bind(els[i]); } catch (e) {}
    }
  };
})();
"""
