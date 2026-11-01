package com.signagex.ai.utils

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Debug overlay that draws a dot under the finger when the CMS turns "show touches" on.
 *
 * It is ONLY that. It used to also own touch-region matching and key-press dispatch for
 * interactivity, which tied both to this view's visibility: `setTouchFeedbackEnabled(false)` sets
 * it `GONE`, and a GONE view receives neither focus nor key events — so key triggers could never
 * fire, and touch triggers only worked while the operator happened to have the debug overlay
 * switched on. Input routing now lives in
 * [com.signagex.ai.ui.player.PlayerActivity.dispatchTouchEvent] and
 * [com.signagex.ai.ui.player.PlayerActivity.dispatchKeyEvent], which run regardless of what is
 * drawn on top.
 */
class TouchCircleView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private val circlePaint: Paint = Paint().apply {
        color = Color.GRAY
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private var posX = -1f
    private var posY = -1f
    private var isTouchEnabled = false

    fun setTouchFeedbackEnabled(enabled: Boolean) {
        isTouchEnabled = enabled
        if (!enabled) {
            posX = -1f
            posY = -1f
        }
        invalidate()
        visibility = if (enabled) VISIBLE else GONE
    }

    /**
     * Records where to draw. Called from the activity's dispatch, not from the view hierarchy, so
     * the dot follows the finger even when a fragment below consumed the gesture.
     */
    fun onTouchFeedback(event: MotionEvent) {
        if (!isTouchEnabled) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                posX = event.x
                posY = event.y
            }

            else -> {
                posX = -1f
                posY = -1f
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (posX >= 0 && posY >= 0 && isTouchEnabled) {
            canvas.drawCircle(posX, posY, CIRCLE_RADIUS_PX, circlePaint)
        }
    }

    companion object {
        private const val CIRCLE_RADIUS_PX = 30f
    }
}
