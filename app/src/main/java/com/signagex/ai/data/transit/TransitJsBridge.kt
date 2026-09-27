package com.signagex.ai.data.transit

import android.webkit.JavascriptInterface

/**
 * Exposes the cached transit object to web apps running in the player's WebView.
 *
 * Bound as `window.SignageXTransit`. The web app polls it once a second:
 *
 *     setInterval(function () {
 *         var raw = window.SignageXTransit && window.SignageXTransit.getTransitObject();
 *         if (raw) { render(JSON.parse(raw)); }
 *     }, 1000);
 *
 * A web app that would rather be driven by updates can listen for the event the player
 * dispatches on each change instead of polling:
 *
 *     window.addEventListener('signagex-transit', function (e) { render(JSON.parse(e.detail)); });
 *
 * Every method here is read-only. Calls arrive on the WebView's private JS thread and are
 * served from an in-memory field, so polling never blocks on cross-process IPC.
 */
class TransitJsBridge(private val transitDataSource: TransitDataSource) {

    /** Latest transit object as raw JSON, or null before demoTDM's first publish. */
    @JavascriptInterface
    fun getTransitObject(): String? = transitDataSource.latestTransitObject

    /** True once a transit object is available, for web apps that want to show a placeholder. */
    @JavascriptInterface
    fun hasTransitObject(): Boolean = transitDataSource.latestTransitObject != null

    companion object {
        /** Name bound into the WebView's JS scope. */
        const val JS_NAME = "SignageXTransit"

        /** Event dispatched on window when a new transit object arrives. */
        const val JS_EVENT = "signagex-transit"
    }
}
