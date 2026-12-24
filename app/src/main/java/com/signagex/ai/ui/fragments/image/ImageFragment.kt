package com.signagex.ai.ui.fragments.image

import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import coil.decode.SvgDecoder
import coil.load
import android.graphics.drawable.Drawable
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.signagex.ai.FragmentFactory
import com.signagex.ai.R
import com.signagex.ai.data.AnimUtils.applyTransition
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.utils.FileUtils.getFilePath
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class ImageFragment : BaseFragment() {

    private lateinit var imageView: ImageView

    companion object {
        private const val TAG = "ImageFragment"
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {

        val view = inflater.inflate(R.layout.fragment_imageview, container, false)
        imageView = view.findViewById(R.id.imageView)

        loadImage()

        return view
    }

    /**
     * SGX-056: how an image fills its zone when the CMS did not choose a ratio.
     *
     * The default is FIT_XY — stretch to the zone box — because that is exactly what the CMS
     * preview does, and the preview is the picture the designer approved. In
     * signageX-frontend, `RegionPreviewPlayer.tsx` renders EVERY media item as
     * `<img className="w-full h-full object-fill">` (and the same for video), i.e.
     * `object-fit: fill`, independent X/Y scaling, unconditionally — it never reads
     * `settings.ratio` at all.
     *
     * The two earlier defaults both disagreed with that picture. FIT_CENTER (pre-SGX-053) put
     * every nested image in a letterbox. CENTER_CROP (SGX-053) filled the zone but silently
     * cut the artwork: in the nested test campaign the zone boxes come out very tall and
     * narrow (238x1080 px for a 635x720 design zone), so a crop showed a zoomed vertical
     * slice of each letter instead of the letter.
     *
     * An explicit ratio chosen in the CMS still wins — this only decides the unset case.
     */
    private fun scaleTypeFor(ratio: String?): ImageView.ScaleType = when (ratio) {
        // Every image fills its zone (the content's owner matches it to the zone;
        // a mismatch must never leave bars). The CMS no longer offers a ratio:
        // older stored "keep aspect ratio" / "fit" values, which letterboxed, are
        // treated as stretch. Crop values still crop, which fills the zone too.
        "fill_region", "crop_to_fill_region", "zoom_to_fill" -> ImageView.ScaleType.CENTER_CROP

        // stretch, the old fit values, and everything unset
        else -> ImageView.ScaleType.FIT_XY
    }

    /**
     * A missing or unreadable image used to leave the zone empty and still count as a
     * completed play. It is now a failed play with the reason (proof of play contract v3).
     */
    private val loadFailureListener = object : RequestListener<Drawable> {
        override fun onLoadFailed(
            e: GlideException?,
            model: Any?,
            target: Target<Drawable>?,
            isFirstResource: Boolean,
        ): Boolean {
            val cause = e?.rootCauses?.firstOrNull()?.javaClass?.simpleName
            Log.w(TAG, "image failed to load: ${e?.message}")
            if (isAdded) reportMediaFailed(if (cause != null) "image_load_failed: $cause" else "image_load_failed")
            return false
        }

        override fun onResourceReady(
            resource: Drawable?,
            model: Any?,
            target: Target<Drawable>?,
            dataSource: DataSource?,
            isFirstResource: Boolean,
        ): Boolean = false
    }

    private fun loadImage() {
        media?.let { mediaData ->
            if (mediaData.mediaType == FragmentFactory.STICKER) {
                Log.d(TAG, "sticker found ..... !!!")

                imageView.scaleType = ImageView.ScaleType.FIT_XY

                val stickerUrl = mediaData.settings?.remoteSrc ?: mediaData.mediaUrl
                if (stickerUrl.isNullOrBlank()) {
                    Log.w(TAG, "Sticker URL is null or blank")
                    return
                }

                val filePath = getFilePath(stickerUrl, requireActivity())
                val file = java.io.File(filePath)

                if (file.exists()) {
                    imageView.load(file) {
                        decoderFactory(SvgDecoder.Factory())
                    }
                } else {
                    // Nothing can be shown: a failed play, not a completed one.
                    reportMediaFailed("file_missing")
                }

                mediaData.settings?.rotation?.let { rotation ->
                    Log.d(TAG, "Applying sticker rotation: $rotation degrees")
                    imageView.rotation = rotation.toFloat()
                }

                applyTransition(imageView, mediaData.settings?.transition)
            } else if (mediaData.mediaType == FragmentFactory.IMAGE_SVG) {
                Log.d(TAG, "loading svgs ....")
                
                imageView.load(mediaData.mediaUrl.toByteArray()) {
                    decoderFactory(SvgDecoder.Factory())
                }
                imageView.scaleType = ImageView.ScaleType.FIT_CENTER

            } else {
                imageView.scaleType = scaleTypeFor(mediaData.settings?.ratio)

                val url = getFilePath(mediaData.mediaUrl, requireActivity())
                Glide.with(this).load(url).listener(loadFailureListener).into(imageView)
                applyTransition(imageView, mediaData.settings?.transition)
            }
        }
    }
    
}
