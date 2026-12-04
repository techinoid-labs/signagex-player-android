package com.signagex.ai

import android.os.Bundle
import android.util.Log
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.ui.fragments.BaseFragment.Companion.EXTRA_MEDIA
import com.signagex.ai.ui.fragments.composition.CompositionRenderFragment
import com.signagex.ai.ui.fragments.exoplayer.ExoPlayerFragment
import com.signagex.ai.ui.fragments.image.ImageFragment
import com.signagex.ai.ui.fragments.text.TextFragment
import com.signagex.ai.ui.fragments.webview.WebViewFragment

object FragmentFactory {

    private const val IMAGE_PNG = "image/png"
    private const val IMAGE_JPG = "image/jpg"
    private const val IMAGE_JPEG = "image/jpeg"
    private const val IMAGE_WEBP = "image/webp"
    private const val IMAGE = "image"
    const val IMAGE_SVG = "shape"
    const val NESTED_CAMPAIGN = "nested_campaign"
    const val MEDIA_TYPE_CAMPAIGN = "campaign"
    const val MEDIA_TYPE_CONTENT = "content"
    const val TEXT = "text"
    const val STICKER = "sticker"
    const val WEB_APP_INSTANCE = "web_app_instance"
    const val COMPOSITION = "composition"
    val VIDEO_MP4 = "video/mp4"
    val VIDEO = "video"
    val URL = "text/html"


    // SGX-051: ZoneFragment.handleNestedZones already treats these as video when it decides
    // whether a zone needs a decoder. They were missing here, so a media item the server
    // tagged "video/mov" or "video/mkv" fell through to null and rendered as a black zone.
    private const val VIDEO_MOV = "video/mov"
    private const val VIDEO_MKV = "video/mkv"
    private const val VIDEO_WEBM = "video/webm"
    private const val VIDEO_AVI = "video/avi"

    fun create(media: MediaItem): BaseFragment? {
        val fragment: BaseFragment = when (media.mediaType) {
            VIDEO, VIDEO_MP4, VIDEO_MOV, VIDEO_MKV, VIDEO_WEBM, VIDEO_AVI -> ExoPlayerFragment()
            IMAGE, IMAGE_SVG, IMAGE_PNG, IMAGE_JPG, IMAGE_JPEG, IMAGE_WEBP, STICKER -> ImageFragment()
            URL, WEB_APP_INSTANCE -> WebViewFragment()
            TEXT -> TextFragment()
            COMPOSITION -> CompositionRenderFragment()
            // The library stores the upload's own MIME type (image/gif, image/bmp,
            // video/quicktime, video/x-matroska, ...). Match the family, as the Linux player
            // does, so a format the list above does not name still plays.
            else -> when {
                media.mediaType?.startsWith("video/", ignoreCase = true) == true -> ExoPlayerFragment()
                media.mediaType?.startsWith("image/", ignoreCase = true) == true -> ImageFragment()
                // P19: audio (audio/mpeg, audio/mp4, ...) plays through the same player as video;
                // the zone stays black while it plays. It had no renderer and was skipped.
                media.mediaType?.startsWith("audio/", ignoreCase = true) == true -> ExoPlayerFragment()
                else -> null
            } ?: run {
                // SGX-051: never fail silently here. Returning a bare null is what made the
                // nested-campaign bug invisible — the zone just went black with nothing in
                // logcat to explain it. An unrenderable media type is a payload problem and
                // has to be visible as one.
                Log.e(
                    "FragmentFactory",
                    "No renderer for mediaType='${media.mediaType}' (id=${media.id}, " +
                        "url=${media.mediaUrl}) — zone will stay empty",
                )
                return null
            }
        }

        val bundle = Bundle()
        bundle.putSerializable(EXTRA_MEDIA, media)
        Log.d("FragmentFactory", "Media Received: $media")

        fragment.arguments = bundle

        return fragment
    }

    fun getMediaTypeFromUrl(url: String?): String {
        if (url.isNullOrBlank()) return URL

        val cleanUrl = url.substringBefore("?").lowercase()

        return when {
            cleanUrl.endsWith(".png") -> IMAGE_PNG
            cleanUrl.endsWith(".jpg") -> IMAGE_JPG
            cleanUrl.endsWith(".jpeg") -> IMAGE_JPEG
            cleanUrl.endsWith(".webp") -> IMAGE_WEBP
            cleanUrl.endsWith(".gif") -> "image/gif"
            cleanUrl.endsWith(".bmp") -> "image/bmp"

            cleanUrl.endsWith(".mp4") -> VIDEO_MP4
            cleanUrl.endsWith(".mov") ||
                    cleanUrl.endsWith(".mkv") ||
                    cleanUrl.endsWith(".avi") ||
                    cleanUrl.endsWith(".webm") -> VIDEO

            cleanUrl.startsWith("http://") ||
                    cleanUrl.startsWith("https://") -> URL

            else -> URL
        }
    }
}
