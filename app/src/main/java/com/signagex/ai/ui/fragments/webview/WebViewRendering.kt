package com.signagex.ai.ui.fragments.webview

import android.view.View
import android.webkit.WebView
import com.signagex.ai.data.settings.PlayerConfig

/**
 * Settings → "Use legacy HTML5 WebView": render web apps in software.
 *
 * GPU compositing in some vendors' WebView builds tears, flickers or paints black boxes over
 * CSS animations and canvas; software layers are slower but draw what the page asks for.
 * Off, the view keeps the platform default (no layer, still hardware accelerated) — a forced
 * hardware layer would cost an extra full-size texture per web zone.
 */
fun WebView.applyRenderingMode() {
    setLayerType(
        if (PlayerConfig.legacyWebView) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_NONE,
        null,
    )
}
