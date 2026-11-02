package com.signagex.ai.data

import android.util.Log
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.TranslateAnimation
import com.signagex.ai.data.settings.PlayerConfig

object AnimUtils {
    private const val TAG = "AnimUtils"

    fun applyTransition(view: View, transitionType: String?) {
        // Settings → "Disable transitions" overrides every campaign's own choice.
        if (PlayerConfig.disableTransitions) {
            Log.d(TAG, "transitions disabled in Player Configuration — skipping $transitionType")
            return
        }
        when (normalize(transitionType)) {
            "fade_in" -> fadeIn(view)
            "slide_over_left_to_right" -> slideOverLeftToRight(view)
            "slide_over_right_to_left" -> slideOverRightToLeft(view)
            "slide_over_top_to_bottom" -> slideOverTopToBottom(view)
            "slide_over_bottom_to_top" -> slideOverBottomToTop(view)
            "slide_in_left_to_right" -> slideInOutLeftToRight(view)
            "slide_in_right_to_left" -> slideInOutRightToLeft(view)
            "slide_in_top_to_bottom" -> slideInOutTopToBottom(view)
            "slide_in_bottom_to_top" -> slideInOutBottomToTop(view)
            else -> Log.d(TAG, "no_transitions")
        }
    }

    /**
     * The CMS spells transitions its own way — "Fade" (content default), "fade", "fade-in",
     * "fade-out", "slide", "none" — while this file matches snake_case names, so none of the
     * CMS values ever animated. Map them onto the names below; exact names pass through.
     */
    internal fun normalize(transitionType: String?): String? {
        val key = transitionType?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
        return when (key) {
            "fade", "fade_out" -> "fade_in"
            "slide" -> "slide_over_right_to_left"
            else -> key
        }
    }

    private fun fadeIn(view: View) {
        val fadeIn = AlphaAnimation(0.0f, 1.0f)
        fadeIn.duration = 1000 // Duration for fade-in effect
        fadeIn.fillAfter = true
        view.startAnimation(fadeIn)
    }

    private fun slideOverLeftToRight(view: View) {
        val slide = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            -1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slide.duration = 1000
        slide.fillAfter = true
        view.startAnimation(slide)
    }

    private fun slideOverRightToLeft(view: View) {
        val slide = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slide.duration = 1000
        slide.fillAfter = true
        view.startAnimation(slide)
    }

    private fun slideOverTopToBottom(view: View) {
        val slide = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            -1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slide.duration = 1000
        slide.fillAfter = true
        view.startAnimation(slide)
    }

    private fun slideOverBottomToTop(view: View) {
        val slide = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slide.duration = 1000
        slide.fillAfter = true
        view.startAnimation(slide)
    }

    private fun slideInOutBottomToTop(view: View) {
        // Slide in from the bottom
        val slideIn = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slideIn.duration = 1000
        slideIn.fillAfter = true
        view.startAnimation(slideIn)
    }

    private fun slideInOutLeftToRight(view: View) {
        // Slide in from the left
        val slideIn = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            -1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slideIn.duration = 1000
        slideIn.fillAfter = true
        view.startAnimation(slideIn)
    }

    private fun slideInOutRightToLeft(view: View) {
        // Slide in from the right
        val slideIn = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slideIn.duration = 1000
        slideIn.fillAfter = true
        view.startAnimation(slideIn)
    }

    private fun slideInOutTopToBottom(view: View) {
        // Slide in from the top
        val slideIn = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f,
            Animation.RELATIVE_TO_PARENT,
            -1.0f,
            Animation.RELATIVE_TO_PARENT,
            0.0f
        )
        slideIn.duration = 1000
        slideIn.fillAfter = true
        view.startAnimation(slideIn)
    }
}