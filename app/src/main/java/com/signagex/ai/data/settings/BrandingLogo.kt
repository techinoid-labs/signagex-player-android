package com.signagex.ai.data.settings

import android.content.Context
import android.widget.ImageView
import coil.ImageLoader
import coil.load
import com.signagex.ai.R

/**
 * Puts the logo from Player Configuration → Customization into the player's own screens
 * (start-up, connecting, downloading, no content, stopped, closed), or the SignageX logo
 * when none is set.
 *
 * Uses a loader that ignores HTTP cache headers: object storage serves the logo with
 * no-cache, and the logo has to appear on a cold boot with no network — that is exactly when
 * these screens are on.
 */
object BrandingLogo {
    @Volatile private var loader: ImageLoader? = null

    private fun loader(context: Context): ImageLoader =
        loader ?: synchronized(this) {
            loader ?: ImageLoader.Builder(context.applicationContext)
                .respectCacheHeaders(false)
                .build()
                .also { loader = it }
        }

    /** Nullable on purpose: a layout variant without the logo must never crash its screen. */
    fun apply(view: ImageView?) {
        view ?: return
        val url = PlayerConfig.logoUrl(view.context)
        if (url == null) {
            view.setImageResource(R.drawable.logo)
            return
        }
        view.load(url, loader(view.context)) {
            placeholder(R.drawable.logo)
            error(R.drawable.logo)
            crossfade(false)
        }
    }
}
