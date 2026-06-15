package com.signagex.ai.ui.fragments.webview

import android.os.Bundle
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
//        releaseWebViewResources()
    }

    override fun onDestroyView() {
        super.onDestroyView()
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
                    // Return false to let the WebView handle the URL natively.
                    // Previously this called view.loadUrl(url) and returned true,
                    // which caused an infinite reload loop for file:// URLs.
                    return false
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
                    Log.d(TAG, "Loading web-app-instance from cache: $filePath")
                    "file://$filePath"
                } else {
                    Log.w(TAG, "Web-app-instance file not found in cache, loading from URL: ${mediaData.mediaUrl}")
                    mediaData.mediaUrl
                }
            } else {
                val mediaUrl = mediaData.mediaUrl ?: ""
                // SGX-033: Check if URL is a remote URL — load directly without file path resolution.
                // For local/downloaded content, resolve the file path and add the file:// prefix.
                // Previously, local file paths were missing the file:// prefix (e.g. "/storage/...")
                // which caused unreliable rendering in WebView.
                if (mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://")) {
                    val filePath = getFilePath(mediaUrl, requireActivity())
                    val file = java.io.File(filePath)
                    if (file.exists()) {
                        "file://$filePath"
                    } else {
                        mediaUrl  // Fallback to remote URL if file not cached
                    }
                } else {
                    val filePath = getFilePath(mediaUrl, requireActivity())
                    "file://$filePath"
                }
            }
            
            if (urlToLoad != null) {
                Log.d(TAG, "Loading URL: $urlToLoad")
                webView?.loadUrl(urlToLoad)
            } else {
                Log.e(TAG, "URL is null for media: ${mediaData.id}")
            }
        }
    }

    private fun releaseWebViewResources() {
        webView?.apply {
            stopLoading()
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
