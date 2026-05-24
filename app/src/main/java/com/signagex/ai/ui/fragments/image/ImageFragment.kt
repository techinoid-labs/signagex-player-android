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
import com.bumptech.glide.Glide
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
                imageView.scaleType = ImageView.ScaleType.FIT_CENTER

                val url = getFilePath(mediaData.mediaUrl, requireActivity())
                Glide.with(this).load(url).into(imageView)
                applyTransition(imageView, mediaData.settings?.transition)
            }
        }
    }
    
}
