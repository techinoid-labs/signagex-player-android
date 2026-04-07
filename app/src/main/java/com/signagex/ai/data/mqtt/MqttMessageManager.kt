package com.signagex.ai.data.mqtt

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.data.ShellExecutor
import com.signagex.ai.data.mqtt.InputAction.ACTION_DELETE
import com.signagex.ai.data.mqtt.InputAction.ACTION_SETUP_PLAYER
import com.signagex.ai.data.mqtt.InputAction.Companion.fromString
import com.signagex.ai.data.mqtt.InputAction.START_REMOTE_VIEW
import com.signagex.ai.data.mqtt.InputAction.STOP_REMOTE_VIEW
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_INTERACTIVITY
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.service.AccessibilityEvents
import com.signagex.ai.data.service.GestureDispatchService
import com.signagex.ai.ui.player.PlayerViewModel.Companion.MQTT_MESSAGE_RECEIVED
import com.signagex.ai.utils.RootUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

class MqttMessageManager(val context: Context) {
    private val TAG = "MqttMessageManager"
    private val mPref = SharedPrefsHelper(context)

    fun parse(message: String) {
        val jsonObject: JSONObject

        try {
            jsonObject = JSONObject(message)
            if (jsonObject.has("data")) manageData(jsonObject)
            if (jsonObject.has("user")) manageUser(jsonObject)
        } catch (e: JSONException) {
            Log.e(TAG, "Failed to parse JSON: ${e.message}", e)
        }
    }


    private fun manageUser(jsonObject: JSONObject) {
        val userObject = jsonObject.getJSONObject("user")
        val organisationName = userObject.optString("organisation_name")
        val email = userObject.optString("email")

        if (jsonObject.has("settings")) {
            Log.d(TAG, "Settings object found in the JSON")
            val settingsObject = jsonObject.getJSONObject("settings")
            val deviceModel = settingsObject.optString("device_model")
            val playerCode = settingsObject.optString("player_code")

            AccountManagerHelper.addAccount(
                context = context, organisationName, email, deviceModel, playerCode
            )

            Log.d(TAG, "account has been added successfully...!")

        } else {
            Log.d(TAG, "Settings object not found in the JSON")
        }
    }

    private fun manageData(jsonObject: JSONObject) {
        if (jsonObject.has("data")) {
            Log.d(TAG, "campaign ${jsonObject}")

            val data = jsonObject.optJSONObject("data")

            if (data != null && data.has("interactivity")) {
                Log.d(TAG, "interactivity received !!!")
                mPref.putString(PREF_DEVICE_INTERACTIVITY, data.toString())
            } else {
                Log.d(TAG, "No interactivity data found.")
                mPref.putString(PREF_DEVICE_PLAYLIST, jsonObject.toString())
                sendBroadCast()
            }
        }

    }

    private fun sendBroadCast() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED)
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
    }

    private fun execute(command: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val status = RootUtil.requestRoot()
            if (status) {
                ShellExecutor.execute(command)
            } else {
                val service = GestureDispatchService.getInstance()
                AccessibilityEvents.handleEvent(service, command)
            }
        }
    }

    fun handleActions(jsonObject: JSONObject): MqttInstantAction {
        try {
            val action = jsonObject.optString("action", "").uppercase()

            when (val inputAction = fromString(action)) {
                InputAction.SEND_TEXT -> {
                    execute(InputAction.getText(jsonObject))
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.CLICK -> {
                    execute(InputAction.getClick(jsonObject))
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.SCROLL -> {
                    execute(InputAction.getScroll(jsonObject))
                    return MqttInstantAction.NoActionRequired
                }

                START_REMOTE_VIEW -> return MqttInstantAction.StartRemoteView
                STOP_REMOTE_VIEW -> return MqttInstantAction.StopRemoteView
                ACTION_DELETE -> return MqttInstantAction.DeletePlayer
                ACTION_SETUP_PLAYER -> {
                    setupPlayer(jsonObject.toString())
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.UNKNOWN -> return MqttInstantAction.NoActionRequired

                else -> {
                    inputAction.command?.let { execute(it) }
                    return MqttInstantAction.NoActionRequired
                }
            }

        } catch (e: Exception) {
            return MqttInstantAction.NoActionRequired
        }
    }

    private fun setupPlayer(message: String) {
        mPref.putString(PREF_DEVICE_DETAILS, message)
        sendBroadCast()
    }

    sealed class MqttInstantAction {
        data object StartRemoteView : MqttInstantAction()
        data object StopRemoteView : MqttInstantAction()
        data object NoActionRequired : MqttInstantAction()
        data object DeletePlayer : MqttInstantAction()
    }
}