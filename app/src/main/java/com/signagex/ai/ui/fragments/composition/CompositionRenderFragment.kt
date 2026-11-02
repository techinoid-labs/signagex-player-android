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
import com.signagex.ai.R
import com.signagex.ai.domain.model.common.CompositionData
import com.signagex.ai.domain.model.common.CompositionObject
import com.signagex.ai.ui.fragments.BaseFragment

class CompositionRenderFragment : BaseFragment() {

    private var webView: WebView? = null

    companion object {
        private const val TAG = "CompositionRenderFrag"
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
        val html = buildCompositionHtml(composition.objects, canvasWidth, canvasHeight)
        webView?.loadDataWithBaseURL("https://signagexai.com", html, "text/html", "UTF-8", null)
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
                <meta name='viewport' content='width=$canvasWidth'>
                <style>
                    * { margin: 0; padding: 0; box-sizing: border-box; }
                    html, body { width: ${canvasWidth}px; height: ${canvasHeight}px; overflow: hidden; background: white; }
                    #composition-canvas { position: relative; width: ${canvasWidth}px; height: ${canvasHeight}px; overflow: hidden; }
                </style>
            </head>
            <body>
                <div id="composition-canvas">
                    $objectsHtml
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildObjectHtml(obj: CompositionObject): String {
        val x = obj.x.toIntOrNull() ?: 0
        val y = obj.y.toIntOrNull() ?: 0
        val w = obj.width.toIntOrNull() ?: 0
        val h = obj.height.toIntOrNull() ?: 0
        val wrapStyle = "position:absolute;left:${x}px;top:${y}px;width:${w}px;height:${h}px;overflow:hidden;"
        val props = obj.properties

        return when (obj.type) {
            "content" -> when {
                props?.kind == "web-app-iframe" && props.iframeSrc != null ->
                    "<iframe src='${props.iframeSrc}' style='${wrapStyle}border:none;' scrolling='no'></iframe>"
                props?.download_url != null ->
                    "<img src='${props.download_url}' style='${wrapStyle}object-fit:cover;' loading='eager'>"
                else -> ""
            }
            "text" -> {
                val htmlContent = props?.html
                if (!htmlContent.isNullOrEmpty()) {
                    "<div style='$wrapStyle'>$htmlContent</div>"
                } else {
                    val text = props?.text ?: ""
                    val fontSize = props?.fontSize ?: 16
                    val fontFamily = props?.fontFamily ?: "Arial, sans-serif"
                    val fill = props?.fill ?: "black"
                    "<div style='${wrapStyle}font-size:${fontSize}px;font-family:${fontFamily};color:${fill};display:flex;align-items:center;justify-content:center;'>$text</div>"
                }
            }
            "shape" -> {
                val svgContent = props?.download_url ?: ""
                "<div style='$wrapStyle'>$svgContent</div>"
            }
            "sticker" -> {
                val src = props?.remoteSrc ?: props?.download_url ?: ""
                "<img src='$src' style='${wrapStyle}object-fit:contain;' loading='eager'>"
            }
            else -> {
                Log.w(TAG, "Unknown composition object type: ${obj.type}")
                ""
            }
        }
    }

    override fun onDestroyView() {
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
