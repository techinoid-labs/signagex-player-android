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
import com.signagex.ai.data.state.PlayerStateStore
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
    private val playerStateStore = PlayerStateStore(context)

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
        val data = jsonObject.optJSONObject("data") ?: return

        Log.d(TAG, "campaign $jsonObject")

        if (data.has("interactivity")) {
            Log.d(TAG, "interactivity received !!!")
            mPref.putString(PREF_DEVICE_INTERACTIVITY, data.toString())
            return
        }

        // SGX-052: only a real campaign push may overwrite the cached playlist.
        //
        // `data` is not unique to playlists — action_setup_player carries a `data` object too
        // (the player record). This branch used to accept any such payload, so every
        // setup_player (published on connect and on any settings change from the CMS) wrote
        // itself into PREF_DEVICE_PLAYLIST, destroying the cached playlist. startSignage()
        // then handed that blob to CampaignCycler.parse(), which logged
        // "Unknown playback type: action_setup_player", left mCampaigns empty, and the player
        // sat on NoContentScreen until the CMS happened to re-push — on every restart.
        //
        // playerCampaigns is what CampaignCycler.parseCampaign() actually consumes, so gate on
        // it: an empty array still counts (the CMS clearing all campaigns is a real update).
        if (!data.has("playerCampaigns")) {
            Log.i(
                TAG,
                "ignoring non-playlist payload (action=${jsonObject.optString("action")}); " +
                        "cached playlist left intact"
            )
            return
        }

        Log.d(TAG, "No interactivity data found.")
        val payload = jsonObject.toString()
        mPref.putString(PREF_DEVICE_PLAYLIST, payload)
        // SGX-050: stamp "content change at" only when the playlist really differs.
        // The CMS re-pushes the same playlist on unrelated events, so stamping every
        // arrival would turn the CMS column into "last push received at".
        playerStateStore.onPlaylistReceived(payload)
        sendBroadCast()
    }

    private fun sendBroadCast() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED)
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
    }

    private fun execute(command: String) {
        CoroutineScope(Dispatchers.IO).launch {
            // Nothing in here may throw: this coroutine has no exception handler, so an
            // escaping exception kills the whole player process. That is exactly what used
            // to happen on every remote click while the accessibility service was not
            // connected — getInstance() returned null and handleEvent()'s non-null parameter
            // check threw NPE, taking the app down (seen on Fire TV, where the service is
            // unbound after any force-stop until App.onCreate re-arms it).
            try {
                val status = RootUtil.requestRoot()
                if (status) {
                    ShellExecutor.execute(command)
                    return@launch
                }

                val service = GestureDispatchService.getInstance()
                if (service == null) {
                    Log.w(TAG, "cannot run '$command': accessibility service not connected")
                    return@launch
                }
                AccessibilityEvents.handleEvent(service, command)
            } catch (e: Throwable) {
                Log.e(TAG, "failed to execute '$command'", e)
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