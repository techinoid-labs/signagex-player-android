package com.signagex.ai.ui.player

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.decode.SvgDecoder
import coil.load
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.signagex.ai.R
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.domain.OrganizationDetails

/**
 * Exit confirmation for the player, showing the organisation the player belongs to.
 *
 * A signage player is not an app someone means to close: the back key is one D-pad press
 * away on every remote, and closing it takes a screen off air until somebody walks up to
 * it. So back opens this instead of finishing the activity, with the organisation details
 * from the CMS response on it — that is what tells the person in front of the screen whose
 * content they are about to stop.
 *
 * Nothing about it can strand the screen: if nobody answers, the countdown expires and
 * playback carries on, the same defence used for the screen-capture consent dialog.
 */
class ExitConfirmationDialog(
    private val activity: Activity,
    private val prefs: SharedPrefsHelper,
    private val onExitConfirmed: () -> Unit,
) {
    private var dialog: Dialog? = null
    private val countdownHandler = Handler(Looper.getMainLooper())
    private var dismissAtMillis = 0L

    val isShowing: Boolean get() = dialog?.isShowing == true

    fun show() {
        if (isShowing) return

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_exit_confirmation, null)
        bindDetails(view)

        val countdownLabel = view.findViewById<TextView>(R.id.txtExitCountdown)
        val keepPlaying = view.findViewById<TextView>(R.id.btnKeepPlaying)
        val exitPlayer = view.findViewById<TextView>(R.id.btnExitPlayer)

        val created = object : Dialog(activity) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                restartCountdown(countdownLabel)
                return super.dispatchKeyEvent(event)
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                // Observe before children consume the event, without swallowing clicks.
                restartCountdown(countdownLabel)
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(view)
            // Back / outside tap means "I did not mean to close the player" — the same
            // answer as Keep Playing, so both are allowed and both just dismiss.
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        dialog = created

        keepPlaying.setOnClickListener { dismiss() }
        exitPlayer.setOnClickListener {
            dismiss()
            onExitConfirmed()
        }

        created.setOnDismissListener {
            countdownHandler.removeCallbacksAndMessages(null)
            dialog = null
        }

        showKeepingImmersive(created)

        // Keep Playing is the safe answer, so it holds focus: a remote press on OK cannot
        // take the screen off air by accident.
        keepPlaying.requestFocus()

        restartCountdown(countdownLabel)
    }

    fun dismiss() {
        countdownHandler.removeCallbacksAndMessages(null)
        dialog?.let { if (it.isShowing) it.dismiss() }
        dialog = null
    }

    // ------------------------------------------------------------------ details

    private fun bindDetails(view: View) {
        val deviceDetails = prefs.getString(PREF_DEVICE_DETAILS)
        val organization = OrganizationDetails.from(deviceDetails)

        val nameLabel = view.findViewById<TextView>(R.id.txtOrganizationName)
        val logo = view.findViewById<ImageView>(R.id.imgOrganizationLogo)
        val organizationRows = view.findViewById<LinearLayout>(R.id.containerOrganizationRows)
        val playerRows = view.findViewById<LinearLayout>(R.id.containerPlayerRows)
        val divider = view.findViewById<View>(R.id.dividerExitDetails)

        organization.name?.let {
            nameLabel.text = it
            nameLabel.visibility = View.VISIBLE
        }

        organization.logoUrl?.let { url ->
            logo.visibility = View.VISIBLE
            // Some CMS organisations upload an SVG logo; the decoder is harmless for the
            // raster ones. A failed load just leaves the placeholder-less view empty.
            logo.load(url) { decoderFactory(SvgDecoder.Factory()) }
        }

        organization.rows.forEach { row ->
            organizationRows.addView(detailRow(row.label, row.value, organizationRows))
        }

        if (organization.isEmpty) {
            // An unpaired player has never had a CMS response, and the dialog still has to
            // say something rather than show an empty box.
            organizationRows.addView(
                detailRow(
                    label = "",
                    value = activity.getString(R.string.exit_dialog_no_organization),
                    parent = organizationRows,
                )
            )
        }

        val identity = playerIdentityRows(deviceDetails)
        identity.forEach { (label, value) ->
            playerRows.addView(detailRow(label, value, playerRows))
        }
        if (identity.isNotEmpty()) divider.visibility = View.VISIBLE
    }

    private fun detailRow(label: String, value: String, parent: ViewGroup): View {
        val row = LayoutInflater.from(activity)
            .inflate(R.layout.item_exit_detail_row, parent, false)
        val labelView = row.findViewById<TextView>(R.id.txtDetailLabel)
        val valueView = row.findViewById<TextView>(R.id.txtDetailValue)

        if (label.isEmpty()) {
            // Full-width note (the "no organisation yet" case) rather than a label column.
            labelView.visibility = View.GONE
        } else {
            labelView.text = label
        }
        valueView.text = value
        return row
    }

    /**
     * Player identity straight off the stored device details.
     *
     * Read as a JsonObject rather than through PlayerModel because the same pref is also
     * written verbatim from the MQTT `setup_player` payload, which need not carry every
     * field PlayerModel declares as non-null.
     */
    private fun playerIdentityRows(deviceDetailsJson: String?): List<Pair<String, String>> {
        if (deviceDetailsJson.isNullOrBlank()) return emptyList()

        val root = try {
            Gson().fromJson(deviceDetailsJson, JsonObject::class.java)
        } catch (e: Exception) {
            Log.w(TAG, "device details are not a JSON object — skipping player rows", e)
            null
        } ?: return emptyList()

        fun text(key: String): String? = root.get(key)
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" }

        return buildList {
            text("player_name")?.let { add(activity.getString(R.string.exit_dialog_label_player_name) to it) }
            text("player_code")?.let { add(activity.getString(R.string.exit_dialog_label_player_code) to it) }
            text("paired")?.let {
                val paired = if (it.equals("true", ignoreCase = true)) "Yes" else "No"
                add(activity.getString(R.string.exit_dialog_label_paired) to paired)
            }
        }
    }

    // ---------------------------------------------------------------- countdown

    private fun restartCountdown(label: TextView) {
        if (!isShowing) return
        countdownHandler.removeCallbacksAndMessages(null)
        dismissAtMillis = SystemClock.elapsedRealtime() + AUTO_DISMISS_SECONDS * 1_000L
        label.visibility = View.VISIBLE
        tickCountdown(label)
    }

    private fun tickCountdown(label: TextView) {
        if (!isShowing) return
        val remaining = dismissAtMillis - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            Log.i(TAG, "exit confirmation idle — resuming playback")
            dismiss()
            return
        }
        val secondsLeft = ((remaining + 999L) / 1_000L).toInt()
        label.text = activity.getString(R.string.exit_dialog_countdown, secondsLeft)
        countdownHandler.postDelayed({ tickCountdown(label) }, minOf(1_000L, remaining))
    }

    /**
     * Shows the dialog without letting the system bars back onto the screen.
     *
     * A focusable window re-applies its own decor flags on the way up, which un-hides the
     * bars the player spent onResume() hiding. Going up unfocusable, matching the
     * activity's immersive flags, then taking focus back is the standard way around it —
     * and focus has to come back, or the D-pad could not reach the buttons.
     */
    private fun showKeepingImmersive(dialog: Dialog) {
        val window = dialog.window
        if (window == null) {
            dialog.show()
            return
        }

        window.setFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        )
        dialog.show()
        applyImmersive(window)
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun applyImmersive(window: Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            or View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    companion object {
        private const val TAG = "ExitConfirmationDialog"

        /**
         * Seconds the popup may cover the playlist before it gives up and resumes.
         * Shorter than the screen-capture consent timeout — nobody has to answer this one.
         */
        private const val AUTO_DISMISS_SECONDS = 20
    }
}
