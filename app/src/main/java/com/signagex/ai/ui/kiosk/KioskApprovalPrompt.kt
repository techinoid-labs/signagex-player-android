package com.signagex.ai.ui.kiosk

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.signagex.ai.data.kiosk.KioskApproval
import com.signagex.ai.data.kiosk.KioskApprovalSend

/**
 * Asks the person at the screen whether a clashing kiosk campaign may run. It covers signage or
 * the kiosk, but the manager never offers it during a customer session. Touch, D-pad/keyboard
 * (Approve has focus; Esc or Back moves to Decline) and remote-view taps all work.
 *
 * "New kiosk campaign", the name, its schedule, what it would replace, "Expires in 23 h", then
 * Decline / Approve — the same prompt as the Linux player.
 */
class KioskApprovalPrompt(
    private val layer: FrameLayout,
    private val decide: (KioskApproval, Boolean, (KioskApprovalSend) -> Unit) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var shown: KioskApproval? = null
    private var sending: Boolean? = null
    private var errorText: String? = null

    private val refresh = object : Runnable {
        override fun run() {
            shown?.let { build(it) }
            main.postDelayed(this, 60_000L)
        }
    }

    fun show(approval: KioskApproval?) {
        if (approval?.requestId == shown?.requestId) return
        shown = approval
        sending = null
        errorText = null
        main.removeCallbacks(refresh)
        if (approval == null) {
            layer.removeAllViews()
            layer.visibility = View.GONE
            return
        }
        build(approval)
        layer.visibility = View.VISIBLE
        // "Expires in 23 h" stays current.
        main.postDelayed(refresh, 60_000L)
    }

    private fun build(a: KioskApproval) {
        val ctx = layer.context
        layer.removeAllViews()
        // Readable from about 2 m on 1080p, scales up on 4K.
        val width = layer.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val scale = (width / 1280f).coerceIn(0.9f, 2.2f)
        fun px(dp: Float) = (dp * scale).toInt()
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            this.text = value
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, px(6f))
        }

        layer.setBackgroundColor(0xCC000000.toInt())
        layer.isClickable = true // nothing underneath takes taps while the prompt is up

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(32f), px(32f), px(32f), px(32f))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20f * scale
            }
        }
        card.addView(text("New kiosk campaign", 16f, VIOLET, bold = true))
        card.addView(text(a.name, 34f, INK, bold = true))
        card.addView(text(a.schedule.describe(), 22f, MUTED))
        if (a.replaces.isNotEmpty()) {
            card.addView(View(ctx), LinearLayout.LayoutParams(1, px(14f)))
            card.addView(text("It would replace:", 18f, INK, bold = true))
            a.replaces.forEach { r -> card.addView(text("${r.name} · ${r.schedule.describe()}", 18f, MUTED)) }
        }
        a.expiresIn(System.currentTimeMillis())?.let {
            card.addView(View(ctx), LinearLayout.LayoutParams(1, px(10f)))
            card.addView(text(it, 15f, MUTED))
        }
        errorText?.let {
            card.addView(View(ctx), LinearLayout.LayoutParams(1, px(10f)))
            card.addView(text(it, 17f, ERROR, bold = true))
        }
        card.addView(View(ctx), LinearLayout.LayoutParams(1, px(22f)))

        val busy = sending != null
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val decline = button(if (sending == false) "Sending…" else "Decline", primary = false, enabled = !busy, scale = scale)
        val approve = button(if (sending == true) "Sending…" else "Approve", primary = true, enabled = !busy, scale = scale)
        decline.setOnClickListener { answer(a, false) }
        approve.setOnClickListener { answer(a, true) }
        // Esc / Back moves to Decline, as on Linux.
        val toDecline = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK)) {
                decline.requestFocus(); true
            } else false
        }
        approve.setOnKeyListener(toDecline)
        decline.setOnKeyListener(toDecline)
        buttons.addView(decline, LinearLayout.LayoutParams(0, px(64f), 1f))
        buttons.addView(View(ctx), LinearLayout.LayoutParams(px(16f), 1))
        buttons.addView(approve, LinearLayout.LayoutParams(0, px(64f), 1f))
        card.addView(buttons)

        val scroll = ScrollView(ctx).apply { addView(card) }
        layer.addView(
            scroll,
            FrameLayout.LayoutParams(minOf(px(760f), width - px(48f)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        if (!busy) approve.post { approve.requestFocus() }
    }

    private fun button(label: String, primary: Boolean, enabled: Boolean, scale: Float) = Button(layer.context).apply {
        text = label
        isAllCaps = false
        isEnabled = enabled
        // Focusable for D-pad / keyboard only: focusable in touch mode would make the first tap
        // on a button merely focus it, so Decline needed two taps.
        isFocusable = true
        isFocusableInTouchMode = false
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * scale)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (primary) Color.WHITE else INK)
        fun look(focused: Boolean) = GradientDrawable().apply {
            cornerRadius = 12f * scale
            setColor(if (primary) (if (enabled) VIOLET else 0xFFC4B5FD.toInt()) else Color.WHITE)
            // A visible focus ring for D-pad and keyboard users, inside the button's own bounds.
            setStroke(
                ((if (focused) 4 else 2) * scale).toInt(),
                if (focused) INK else if (primary) Color.TRANSPARENT else 0xFFD1D5DB.toInt(),
            )
        }
        background = look(false)
        setOnFocusChangeListener { v, focused -> v.background = look(focused) }
    }

    private fun answer(a: KioskApproval, approve: Boolean) {
        if (sending != null) return
        sending = approve
        errorText = null
        build(a)
        decide(a, approve) { result ->
            if (shown?.requestId != a.requestId) return@decide
            sending = null
            // Sent or gone: the manager hides the prompt. Failed: it stays.
            errorText = if (result == KioskApprovalSend.FAILED) "Could not send. Try again." else null
            build(a)
        }
    }

    companion object {
        private val VIOLET = 0xFF8B5CF6.toInt()
        private val INK = 0xFF111827.toInt()
        private val MUTED = 0xFF4B5563.toInt()
        private val ERROR = 0xFFB91C1C.toInt()
    }
}
