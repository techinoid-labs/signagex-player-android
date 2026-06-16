package com.signagex.ai.ui.fragments.webview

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
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.utils.FileUtils.getFilePath

class WebViewFragment : BaseFragment() {

    private var webView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())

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
        handler.removeCallbacksAndMessages(null)
        releaseWebViewResources()
    }

    private fun setupWebView() {
        webView?.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    Log.d(TAG, "Navigating to URL: $url")
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // SGX-049: Check if page rendered content or is blank.
                    // After DownloadManager completes, the file may not be fully flushed.
                    // WebView loads an empty/partial file → blank white page.
                    handler.postDelayed({
                        val wv = webView ?: return@postDelayed
                        if (wv.contentHeight == 0 && loadRetryCount < maxLoadRetries) {
                            loadRetryCount++
                            Log.w(TAG, "Page loaded blank (contentHeight=0), retrying ($loadRetryCount/$maxLoadRetries) in ${retryDelayMs}ms")
                            handler.postDelayed({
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

    private fun loadUrl() {
        media?.let { mediaData ->
            val urlToLoad = if (mediaData.mediaType == FragmentFactory.WEB_APP_INSTANCE) {
                val filePath = getFilePath(mediaData.mediaUrl ?: "", requireActivity())
                val file = java.io.File(filePath)

                if (file.exists()) {
                    // SGX-049: Wait for file to have content (DownloadManager may not have flushed yet)
                    if (file.length() == 0L) {
                        Log.w(TAG, "Web-app-instance file exists but is empty (0 bytes), waiting for flush...")
                        handler.postDelayed({ loadUrl() }, 500)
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
                Log.d(TAG, "Loading URL: $urlToLoad")
                webView?.loadUrl(urlToLoad)
            } else {
                Log.e(TAG, "URL is null for media: ${mediaData.id}")
            }
        }
    }

    private fun releaseWebViewResources() {
        val wv = webView ?: return
        wv.apply {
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

