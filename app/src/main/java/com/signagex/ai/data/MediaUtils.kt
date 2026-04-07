package com.signagex.ai.data

import android.content.Context
import android.media.AudioManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

object MediaUtils {
    private const val TAG = "MediaUtils"

    fun setMediaRatio(view: View, ratioType: String?) {
        // Hardcoded original dimensions for the media
        val originalWidth = 1920
        val originalHeight = 1080
        val aspectRatio = originalWidth.toFloat() / originalHeight.toFloat()

        when (ratioType) {
            "stretch_to_fill_region" -> {
                // Hardcoded full-screen dimensions
                view.layoutParams.width = 1920
                view.layoutParams.height = 1080
                if (view is ImageView) {
                    view.scaleType =
                        ImageView.ScaleType.FIT_XY // This stretches the image to fit the specified width and height
                }
            }

            "keep_aspect_ratio_without_resizing" -> {
                // Maintain aspect ratio with hardcoded width
                view.layoutParams.width = 1920
                view.layoutParams.height = (1920 / aspectRatio).toInt()
            }

            "fit_region_height" -> {
                // Fit height while maintaining aspect ratio
                val hardcodedHeight = 1080
                view.layoutParams.height = hardcodedHeight
                view.layoutParams.width = (hardcodedHeight * aspectRatio).toInt()
            }

            "fit_region_width" -> {
                // Fit width while maintaining aspect ratio
                val hardcodedWidth = 1920
                view.layoutParams.width = hardcodedWidth
                view.layoutParams.height = (hardcodedWidth / aspectRatio).toInt()
            }

            "fit_to_screen" -> {
                // Full screen dimensions
                view.layoutParams.width = 1920
                view.layoutParams.height = 1080
                if (view is ImageView) {
                    view.scaleType = ImageView.ScaleType.FIT_CENTER
                }
            }

            "scale and crop" -> {
                // Full screen with cropping
                view.layoutParams.width = 1920
                view.layoutParams.height = 1080
                if (view is ImageView) {
                    view.scaleType = ImageView.ScaleType.CENTER_CROP
                }
            }

            "center_crop" -> {
                // Center crop the image
                view.layoutParams.width = 1920
                view.layoutParams.height = 1080
                if (view is ImageView) {
                    view.scaleType = ImageView.ScaleType.CENTER_CROP
                }
            }

            "original_size" -> {
                // Wrap content (original dimensions)
                view.layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
                view.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }

            "stretch_to_fit" -> {
                // Match hardcoded full-screen dimensions
                view.layoutParams.width = 1920
                view.layoutParams.height = 1080
            }

            "custom_ratio" -> {
                // Custom dimensions
                val customWidth = 800
                val customHeight = 600
                view.layoutParams.width = customWidth
                view.layoutParams.height = customHeight
            }

            else -> Log.d("TAG", "No ratio applied for: $ratioType")
        }

        // Request layout update after changing dimensions
        view.requestLayout()
    }


    fun setVolume(context: Context, volumeLevel: Int) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val newVolume = (maxVolume * (volumeLevel / 100.0)).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolume, 0)
        Log.d(TAG, "Volume set to: $newVolume")
    }
}