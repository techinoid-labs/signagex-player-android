package com.signagex.ai.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/**
 * The Android side of [ScreenHandover]: captures the content container into a bitmap just
 * before a publish swaps the layout, shows it in [overlay] (a sibling drawn right above the
 * content and below the kiosk / touch layers), and fades it out when the hold ends.
 *
 * The capture draws the container's view tree into a software canvas, so it lives in the
 * container's own coordinates (the CMS screen rotation is applied to the parent, which rotates
 * the overlay the same way). TextureViews (video) do not draw into a software canvas, so their
 * current frame is read with [TextureView.getBitmap] and drawn in place.
 *
 * Everything runs on the main thread. Every failure lets the picture go: a hold must never be
 * able to cover the screen for longer than [ScreenHandover.MAX_HOLD_MS].
 */
class ScreenHandoverOverlay(
    private val overlay: ImageView,
    private val backgroundColor: Int,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val state = ScreenHandover(
        scheduler = { delayMs, task ->
            val r = Runnable { task() }
            handler.postDelayed(r, delayMs)
            ScreenHandover.Cancellable { handler.removeCallbacks(r) }
        },
    ).apply {
        onRelease = { reason ->
            Log.i(TAG, "handover ended ($reason)")
            hide(fade = fadeOnRelease)
        }
    }

    /** False while [clear] ends a hold: the picture goes at once instead of fading. */
    private var fadeOnRelease = true

    init {
        active = state
    }

    /**
     * Captures [content] and holds the picture over it. Call immediately before the old content
     * is removed. Returns false (and holds nothing) when there is nothing to capture.
     */
    fun hold(content: ViewGroup): Boolean {
        if (state.holding) {
            // The overlay already shows the last real picture; the content under it is the
            // half-loaded previous publish. Keep the picture, wait for the newest content.
            state.hold()
            return true
        }
        val shot = capture(content) ?: return false
        overlay.animate().cancel()
        overlay.setImageBitmap(shot)
        overlay.alpha = 1f
        overlay.visibility = View.VISIBLE
        state.hold()
        Log.i(TAG, "holding the last picture while the new content loads")
        return true
    }

    /** Fades the picture out now (another screen, or content that must be seen at once). */
    fun release() = state.release()

    /** Removes the picture at once, without a fade (activity stopping / going away). */
    fun clear() {
        fadeOnRelease = false
        try {
            state.release()
        } finally {
            fadeOnRelease = true
        }
        hide(fade = false)
    }

    fun destroy() {
        clear()
        handler.removeCallbacksAndMessages(null)
        if (active === state) active = null
    }

    private fun hide(fade: Boolean) {
        overlay.animate().cancel()
        if (!fade || overlay.visibility != View.VISIBLE) {
            drop()
            return
        }
        overlay.animate()
            .alpha(0f)
            .setDuration(ScreenHandover.FADE_MS)
            .withEndAction { drop() }
            .start()
    }

    private fun drop() {
        overlay.visibility = View.GONE
        // The bitmap is not recycle()d: the frame that last drew it may still be in flight on
        // the render thread. With no reference left it is reclaimed like any other bitmap.
        overlay.setImageDrawable(null)
        overlay.alpha = 1f
    }

    private fun capture(content: ViewGroup): Bitmap? {
        val w = content.width
        val h = content.height
        if (w <= 0 || h <= 0 || content.childCount == 0 || !content.isShown) return null
        return try {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            // What shows behind the content (the player background), so no pixel of the
            // picture is see-through.
            canvas.drawColor(backgroundColor)
            content.draw(canvas)
            drawTextureViews(content, content, canvas)
            bitmap
        } catch (t: Throwable) { // OutOfMemoryError included: no picture, plain swap as before
            Log.w(TAG, "could not capture the screen for the handover: ${t.message}")
            null
        }
    }

    private fun drawTextureViews(root: View, view: View, canvas: Canvas) {
        if (view.visibility != View.VISIBLE) return
        if (view is TextureView) {
            if (!view.isAvailable || view.width <= 0 || view.height <= 0) return
            val frame = view.getBitmap(view.width, view.height) ?: return
            canvas.save()
            try {
                // Walk from the root down to this view, applying each view's position and
                // transform exactly as the view system does when it draws its children.
                val chain = ArrayList<View>()
                var v: View? = view
                while (v != null && v !== root) {
                    chain.add(v)
                    v = v.parent as? View
                }
                if (v == null) return
                for (i in chain.indices.reversed()) {
                    val c = chain[i]
                    canvas.translate(c.left.toFloat(), c.top.toFloat())
                    if (!c.matrix.isIdentity) canvas.concat(c.matrix)
                    if (i > 0) canvas.translate(-c.scrollX.toFloat(), -c.scrollY.toFloat())
                }
                canvas.drawBitmap(frame, 0f, 0f, null)
            } finally {
                canvas.restore()
                frame.recycle() // ours alone, drawn into the software canvas above
            }
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) drawTextureViews(root, view.getChildAt(i), canvas)
        }
    }

    companion object {
        private const val TAG = "ScreenHandover"

        /** The running player's handover, for the content fragments. Main thread only. */
        private var active: ScreenHandover? = null

        /** A web page / video is starting: the held picture waits for it. Null when nothing is held. */
        fun waitFor(): Int? = active?.waitFor()

        /** The content behind [token] has drawn (or failed, or gone). */
        fun done(token: Int?) {
            if (token != null) active?.done(token)
        }
    }
}
