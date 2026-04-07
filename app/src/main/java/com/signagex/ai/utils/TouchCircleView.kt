package com.signagex.ai.utils

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_INTERACTIVITY
import com.signagex.ai.domain.model.interactivity.ControlRegion
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.InteractivityData
import com.signagex.ai.domain.model.interactivity.InteractivityResponse
import com.signagex.ai.domain.model.interactivity.Zone
import com.signagex.ai.ui.player.PlayerViewModel.Companion.TOUCH_INTERACTIVITY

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
    private val keypressActions = mutableMapOf<String, () -> Unit>()
    private val mPref = SharedPrefsHelper(context)
    private val gson = Gson()

    init {
        isClickable = true
        isFocusable = true
    }

    fun setTouchFeedbackEnabled(enabled: Boolean) {
        isTouchEnabled = enabled
        if (!enabled) {
            posX = -1f
            posY = -1f
            invalidate()
        }
        visibility = if (enabled) VISIBLE else GONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isTouchEnabled) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                posX = event.x
                posY = event.y
                invalidate()
                Log.d(TAG, "Touch event: X=$posX, Y=$posY")
                checkTouchReceive(posX, posY)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                posX = -1f
                posY = -1f
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        event?.let {
            val keyChar = KeyEvent.keyCodeToString(it.keyCode).replace("KEYCODE_", "").lowercase()
            Log.d(TAG, "Key pressed: $keyChar")

            checkKeyPress(keyChar)

            // Invoke any associated action
            keypressActions[keyChar]?.invoke()
        }
        return super.onKeyDown(keyCode, event)
    }


    private fun checkKeyPress(key: String) {
        val interactivityList = loadInteractivityFromPrefs()?.interactivity ?: emptyList()

        if (interactivityList.isEmpty()) {
            Log.e(TAG, "No interactivity data found")
            return
        }

        for (interactivity in interactivityList) {
            interactivity.keyPress?.let { keys ->
                val normalizedKeys = keys.map { it.trim().lowercase() } // Normalize input
                if (normalizedKeys.contains(key.trim().lowercase())) {
                    Log.d(TAG, "Keypress action found for key: $key in Interactivity ID: ${interactivity.id}")

                    // Handle keypress based on interactivity ID
                    sendKeyPressBroadcast(key,interactivity.id)
                    return
                }
            }
        }

        Log.d(TAG, "No matching key press action found for: $key")
    }


    private fun sendKeyPressBroadcast(keyChar: String,interactivityID: String = "-1") {
        val intent = Intent(TOUCH_INTERACTIVITY).apply {
            putExtra("keypress", keyChar)
            putExtra("interactivity_id", interactivityID)
        }
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
        Log.d(TAG, "Broadcasting keypress event: $keyChar")
        Log.d(TAG, "Interactivity ID: $interactivityID")
    }


    private fun sendTouchBroadcast(touchX: Float, touchY: Float, interactivityID: String = "-1") {
        val intent = Intent(TOUCH_INTERACTIVITY).apply {
            putExtra("touch_x", touchX)
            putExtra("touch_y", touchY)
            putExtra("interactivity_id", interactivityID)
        }
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
        Log.d(TAG, "Broadcasting touch event at X=$touchX, Y=$touchY")
    }

    private fun loadInteractivityFromPrefs(): InteractivityData? {
        val jsonString = mPref.getString(PREF_DEVICE_INTERACTIVITY)
        Log.d(TAG, "Interactivity JSON: $jsonString")
        return if (jsonString.isNullOrEmpty()) {
            Log.e(TAG, "InteractivityResponse JSON is empty")
            null
        } else try {
            gson.fromJson(jsonString, InteractivityData::class.java)
        } catch (e: JsonSyntaxException) {
            Log.e(TAG, "Failed to parse InteractivityResponse JSON", e)
            null
        }
    }


    private fun checkTouchReceive(touchX: Float, touchY: Float) {
        val interactivityID = isTouchInsideRegion(touchX, touchY) // Get list of touched regions

        if (interactivityID != "-1") {
            sendTouchBroadcast(touchX, touchY, interactivityID)
        } else {
            Log.d(TAG, "Touch outside region by ktk")
        }
    }


    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (posX >= 0 && posY >= 0 && isTouchEnabled) {
            canvas.drawCircle(posX, posY, 30f, circlePaint)
        }
    }

    private fun getAllZones(): List<Zone> {
        return loadInteractivityFromPrefs()?.interactivity?.flatMap { interactivity ->
            interactivity.triggers.flatMap { trigger ->
                trigger.content.flatMap { content -> content.zones }
            }
        } ?: emptyList()
    }

    private fun isTouchInsideRegion(touchX: Float, touchY: Float): String {
        val screenWidth = resources.displayMetrics.widthPixels.toFloat()
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()

        val response = loadInteractivityFromPrefs()?.interactivity
        var interactivityID = "-1"

        if (response.isNullOrEmpty()) {
            Log.e(TAG, "No interactivity data found")
            return interactivityID
        }

        for (interactivity in response) {
            for (control in interactivity.control) { // Loop through all control regions
                val scaledX = control.x.toFloat() * (screenWidth / 1920f)
                val scaledY = control.y.toFloat() * (screenHeight / 1080f)
                val scaledWidth = control.width.toFloat() * (screenWidth / 1920f)
                val scaledHeight = control.height.toFloat() * (screenHeight / 1080f)

                Log.d(
                    TAG,
                    "Checking touch at ($touchX, $touchY) against region X=$scaledX, Y=$scaledY, W=$scaledWidth, H=$scaledHeight"
                )

                if (touchX in scaledX..(scaledX + scaledWidth) && touchY in scaledY..(scaledY + scaledHeight)) {
                    Log.d(TAG, "Touch detected inside region!")
                    interactivityID = interactivity.id
                    break
                }
            }

            if (interactivityID != "-1") break
        }

        return interactivityID
    }


    companion object {
        private const val TAG = "TouchCircleView"
    }
}