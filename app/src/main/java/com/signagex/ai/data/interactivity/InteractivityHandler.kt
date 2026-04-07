package com.signagex.ai.interactivity

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View.GONE
import android.view.View.VISIBLE
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.domain.model.interactivity.InteractivityResponse
import com.signagex.ai.domain.model.interactivity.Zone
import com.signagex.ai.ui.player.PlayerViewModel.Companion.TOUCH_INTERACTIVITY // Ensure you import your custom view
import com.signagex.ai.utils.TouchCircleView

class InteractivityHandler(
    private val context: Context,
    private val mPref: SharedPrefsHelper,
    private val touchCircleView: TouchCircleView // Added TouchCircleView for feedback
) {

    companion object {
        private const val TAG = "InteractivityHandler"
        const val EXTRA_TOUCH_X = "EXTRA_TOUCH_X"
        const val EXTRA_TOUCH_Y = "EXTRA_TOUCH_Y"
        const val KEY_PRESS_ACTION = "KEY_PRESS_ACTION"
        const val EXTRA_KEY_CODE = "EXTRA_KEY_CODE"
    }

    private var posX = -1f
    private var posY = -1f
    private var isTouchEnabled = true
    private val gson = Gson()

    private val interactivityResponse: InteractivityResponse? by lazy {
        loadInteractivityFromPrefs()
    }


    private fun loadInteractivityFromPrefs(): InteractivityResponse? {
        val jsonString = mPref.getString(PREF_DEVICE_PLAYLIST)
        return if (!jsonString.isNullOrEmpty()) {
            try {
                gson.fromJson(jsonString, InteractivityResponse::class.java)
            } catch (e: JsonSyntaxException) {
                Log.e(TAG, "Failed to parse InteractivityResponse JSON", e)
                null
            }
        } else {
            Log.e(TAG, "InteractivityResponse JSON is empty")
            null
        }
    }


  fun onTouchEvent(event: MotionEvent): Boolean {
        if (isTouchEnabled) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    posX = event.x
                    posY = event.y
                    Log.d(TAG, "Touch event: X=$posX, Y=$posY")



                    checkTouchReceive(posX, posY)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    posX = -1f
                    posY = -1f
                    Log.d(TAG, "Touch event ended: X=$posX, Y=$posY")


                    return true
                }
            }
        }
        return false
    }




    private fun checkTouchReceive(touchX: Float, touchY: Float) {
        if (touchX == -1f || touchY == -1f) return
        Log.d(TAG, "checkTouchReceive: x=$touchX, y=$touchY")

        if (interactivityResponse == null) {
            Log.e(TAG, "InteractivityResponse is null. Cannot check touch interactivity.")
            return
        }

        if (isTouchInsideAnyZone(touchX, touchY)) {
            Log.d(TAG, "Touched inside an interactive zone")
            sendTouchBroadcast(touchX, touchY)
        }
    }

    private fun sendTouchBroadcast(touchX: Float, touchY: Float) {
        val intent = Intent(TOUCH_INTERACTIVITY).apply {
            putExtra(EXTRA_TOUCH_X, touchX)
            putExtra(EXTRA_TOUCH_Y, touchY)
        }
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
        Log.d(TAG, "Broadcasting touch event at X=$touchX, Y=$touchY")
    }

    fun getAllZones(): List<Zone> {
        return interactivityResponse?.data?.interactivity?.flatMap { interactivity ->
            interactivity.triggers.flatMap { trigger ->
                trigger.content.flatMap { content ->
                    content.zones
                }
            }
        } ?: emptyList()
    }

    fun isTouchInsideAnyZone(touchX: Float, touchY: Float): Boolean {
        return getAllZones().any { zone ->
            touchX >= zone.x && touchX <= (zone.x + zone.width) &&
                    touchY >= zone.y && touchY <= (zone.y + zone.height)
        }
    }
}
