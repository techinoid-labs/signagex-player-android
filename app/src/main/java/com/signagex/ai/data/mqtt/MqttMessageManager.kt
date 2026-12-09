package com.signagex.ai.data.mqtt

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.data.ShellExecutor
import com.signagex.ai.data.interactivity.InteractivityMatcher
import com.signagex.ai.data.mqtt.InputAction.ACTION_DELETE
import com.signagex.ai.data.mqtt.InputAction.ACTION_SETUP_PLAYER
import com.signagex.ai.data.mqtt.InputAction.Companion.fromString
import com.signagex.ai.data.mqtt.InputAction.START_REMOTE_VIEW
import com.signagex.ai.data.mqtt.InputAction.STOP_REMOTE_VIEW
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_INTERACTIVITY
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.state.ContentSyncAck
import com.signagex.ai.data.state.HeldPlaylist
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
    companion object {
        /** Broadcast when a fresh `create_interactivity` payload has been cached. */
        const val INTERACTIVITY_RECEIVED = "com.signagex.INTERACTIVITY_RECEIVED"

        /**
         * Added by MqttClientHelper to an `action_reboot` or `publish_campaign` the broker
         * replayed (retained). A replayed publish of the cached playlist is skipped (PlaylistReplay).
         */
        const val RETAINED_FLAG = "_retained"

        /** A remote `send_text` that is really a key trigger. Carries [EXTRA_KEY]. */
        const val REMOTE_KEY_PRESS = "com.signagex.REMOTE_KEY_PRESS"
        const val EXTRA_KEY = "key"

        /** Remote typing is about to be injected — ignore the key events it produces. */
        const val SUPPRESS_KEY_TRIGGERS = "com.signagex.SUPPRESS_KEY_TRIGGERS"

        /** CMS "Run now" for an on-demand interactivity. Carries [EXTRA_INTERACTIVITY_ID]. */
        const val RUN_INTERACTIVITY = "com.signagex.RUN_INTERACTIVITY"
        const val EXTRA_INTERACTIVITY_ID = "interactivity_id"

        const val PLAY_ON_DEMAND = "com.signagex.PLAY_ON_DEMAND"
        const val STOP_ON_DEMAND = "com.signagex.STOP_ON_DEMAND"
        const val EXTRA_CAMPAIGN_ID = "campaign_id"
        const val EXTRA_REPEAT = "repeat"
        const val EXTRA_MODE = "mode"
    }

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
            Log.i(TAG, "interactivity received (${data.optJSONArray("interactivity")?.length() ?: 0} items)")
            mPref.putString(PREF_DEVICE_INTERACTIVITY, data.toString())
            // The cached payload used to be written and nothing told. Anything already holding a
            // parsed copy — the store, the clock-driven scheduler — stayed on the old one until
            // the process restarted, so a republished trigger simply did not take effect.
            LocalBroadcastManager.getInstance(context)
                .sendBroadcast(Intent(INTERACTIVITY_RECEIVED))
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
        // Set by MqttClientHelper on the broker's retained copy; not part of the playlist.
        val retained = jsonObject.optBoolean(RETAINED_FLAG, false)
        jsonObject.remove(RETAINED_FLAG)
        val payload = jsonObject.toString()
        // The playlist the screen already holds, sent again: a backend re-send (`resend: true`), the
        // broker replaying the retained publish on a reconnect, or a plain republish of identical
        // content (e.g. a live Photo Wall re-published at an event boundary). Acting on it would
        // restart playback and reload web pages, so it is skipped, as on Windows, Tizen and Chrome.
        val resend = jsonObject.optBoolean("resend")
        if (PlaylistReplay.skipUnchanged(
                resend = resend,
                retained = retained,
                samePlaylist = PlaylistReplay.samePlaylist(mPref.getString(PREF_DEVICE_PLAYLIST), data),
                screenComplete = { !ContentSyncAck.lastPassFailed() && missingFiles(payload) == 0 },
            )
        ) {
            val kind = if (retained) "retained replay" else if (resend) "re-send" else "republish"
            Log.i(TAG, "playlist unchanged ($kind) — not restarting playback")
            if (PlaylistReplay.dropsHeld(resend = resend, retained = retained, heldWaiting = !mPref.getString(HeldPlaylist.PREF_HELD_PLAYLIST).isNullOrEmpty())) {
                // A new publish of what the screen already shows supersedes a held one: drop it,
                // so it is not applied later over this content, and confirm the pushes now.
                mPref.putString(HeldPlaylist.PREF_HELD_PLAYLIST, "")
                Log.i(TAG, "held content dropped: a newer publish keeps the current content")
                ContentSyncAck.supersedeHeld().forEach { ack -> syncAck?.invoke(ack) }
                return
            }
            // No pass follows, so its content_synced must not wait for one (ContentSyncAck.unchanged).
            ContentSyncAck.unchanged()?.let { ack -> syncAck?.invoke(ack) }
            return
        }
        // Connectivity: while downloads are not allowed, a publish that needs files this screen
        // does not have waits (HeldPlaylist); the screen keeps playing what it has.
        if (!com.signagex.ai.data.settings.PlayerConfig.downloadsAllowed(context)) {
            val missing = missingFiles(payload)
            if (HeldPlaylist.shouldHold(downloadsAllowed = false, missingFiles = missing)) {
                mPref.putString(HeldPlaylist.PREF_HELD_PLAYLIST, payload)
                // content_synced "held" now (the CMS shows Syncing); "ok" once it is applied.
                ContentSyncAck.holdPending().forEach { ack -> syncAck?.invoke(ack) }
                Log.i(TAG, "new content held: $missing file(s) to download, downloads not allowed now")
                log?.invoke(
                    "New content waits: downloads are not allowed now (data saving, download schedule or " +
                        "network restriction). The screen keeps playing what it has and switches once they are.",
                )
                return
            }
        }
        // Applied now: an older held publish is obsolete, and this pass acknowledges it too.
        mPref.putString(HeldPlaylist.PREF_HELD_PLAYLIST, "")
        ContentSyncAck.releaseHeld()
        applyPlaylist(payload)
    }

    /** CMS Events lines from here (set by MqttClientService). */
    var log: ((String) -> Unit)? = null

    /** Publishes a `content_synced` acknowledgement (set by MqttClientService). */
    var syncAck: ((JSONObject) -> Unit)? = null

    /** Files of the payload's playing (not paused) campaigns that are not on the screen yet. */
    private fun missingFiles(payload: String): Int = try {
        val campaigns = com.signagex.ai.playlist.CampaignCycler().apply { parse(payload) }.getCampaignList()
        com.signagex.ai.ui.fragments.download.DownloadHelper.getDownloadableMedia(campaigns, context).size
    } catch (e: Exception) {
        Log.w(TAG, "could not list the new content's files: ${e.message}")
        0
    }

    /**
     * Downloads are allowed again: the held publish (if any) becomes the playlist and playback
     * picks it up exactly like a fresh publish. Returns whether there was one.
     */
    fun releaseHeldPlaylist(): Boolean {
        val held = mPref.getString(HeldPlaylist.PREF_HELD_PLAYLIST)
        if (held.isNullOrEmpty()) return false
        mPref.putString(HeldPlaylist.PREF_HELD_PLAYLIST, "")
        ContentSyncAck.releaseHeld()
        Log.i(TAG, "downloads allowed: applying the held content")
        applyPlaylist(held)
        return true
    }

    private fun applyPlaylist(payload: String) {
        mPref.putString(PREF_DEVICE_PLAYLIST, payload)
        // Remember which pairing this playlist belongs to, so a screen later paired to another
        // organisation drops it instead of playing it there (see PlaylistOwner).
        mPref.putString(
            com.signagex.ai.data.state.PlaylistOwner.PREF_PLAYLIST_OWNER,
            com.signagex.ai.data.state.PlaylistOwner.of(
                mPref.getString(com.signagex.ai.data.repository.SharedPrefsHelper.PREF_DEVICE_CODE),
                com.signagex.ai.data.state.PlaylistOwner.playerIdFromDetails(mPref.getString(PREF_DEVICE_DETAILS)),
            ),
        )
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

    private fun execute(command: String, suppressKeyTriggers: Boolean = false) {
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
                    // Armed here, not when the message arrived: requestRoot() and ShellExecutor
                    // each spawn a `su` process first, which on these boxes takes seconds — long
                    // enough for a window started earlier to have already closed by the time the
                    // first character is actually injected.
                    if (suppressKeyTriggers) armKeyTriggerSuppression()
                    ShellExecutor.execute(command)
                    return@launch
                }

                val service = GestureDispatchService.getInstance()
                if (service == null) {
                    Log.w(TAG, "cannot run '$command': accessibility service not connected")
                    return@launch
                }
                if (suppressKeyTriggers) armKeyTriggerSuppression()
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
                    handleSendText(jsonObject)
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.RUN_INTERACTIVITY -> {
                    handleRunInteractivity(jsonObject)
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.PLAY_ON_DEMAND -> {
                    // {campaign_id, repeat (0 = until stopped or midnight), mode: play|queue|playqueue}
                    val data = jsonObject.optJSONObject("data") ?: jsonObject
                    val campaignId = data.optString("campaign_id").takeIf { it.isNotBlank() }
                    if (campaignId == null) {
                        Log.e(TAG, "play_on_demand without campaign_id — ignoring")
                    } else {
                        LocalBroadcastManager.getInstance(context).sendBroadcast(
                            Intent(PLAY_ON_DEMAND)
                                .putExtra(EXTRA_CAMPAIGN_ID, campaignId)
                                .putExtra(EXTRA_REPEAT, data.optInt("repeat", 1))
                                .putExtra(EXTRA_MODE, data.optString("mode", "play"))
                        )
                    }
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.STOP_ON_DEMAND -> {
                    LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(STOP_ON_DEMAND))
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.CAPTURE_PROOF_SCREENSHOT -> {
                    val data = jsonObject.optJSONObject("data")
                    Log.i(TAG, "capture_proof_screenshot received")
                    return MqttInstantAction.CaptureProofScreenshot(
                        requestId = data.optStringOrNull("request_id"),
                        campaignId = data.optStringOrNull("campaign_id"),
                    )
                }

                InputAction.PROOF_SCREENSHOT_SCHEDULE -> {
                    val data = jsonObject.optJSONObject("data")
                    Log.i(TAG, "proof_screenshot_schedule received: $data")
                    return MqttInstantAction.ProofScreenshotSchedule(
                        intervalMinutes = data?.optInt("interval_minutes", 0) ?: 0,
                        until = data.optStringOrNull("until"),
                        campaignId = data.optStringOrNull("campaign_id"),
                    )
                }

                InputAction.CLICK -> {
                    execute(InputAction.getClick(jsonObject))
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.SCROLL -> {
                    execute(InputAction.getScroll(jsonObject))
                    return MqttInstantAction.NoActionRequired
                }

                InputAction.HIGH_RES -> return MqttInstantAction.RemoteViewQuality(com.signagex.ai.data.screencapture.RemoteViewMode.HIGH)
                InputAction.LOW_RES -> return MqttInstantAction.RemoteViewQuality(com.signagex.ai.data.screencapture.RemoteViewMode.LOW)
                START_REMOTE_VIEW -> return MqttInstantAction.StartRemoteView
                STOP_REMOTE_VIEW -> return MqttInstantAction.StopRemoteView
                ACTION_DELETE -> return MqttInstantAction.DeletePlayer(
                    retained = jsonObject.optBoolean(RETAINED_FLAG, false),
                )
                InputAction.ACTION_REBOOT -> return MqttInstantAction.Reboot(
                    retained = jsonObject.optBoolean(RETAINED_FLAG, false),
                )
                InputAction.ACTION_SEND_LOGS -> return MqttInstantAction.SendLogs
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

    /**
     * Routes a remote `send_text` to either the interactivity layer or the input injector.
     *
     * `send_text` reaches the screen as `input text "<msg>"`, run through `su` when the box is
     * rooted and otherwise through the accessibility service. Only the first of those produces
     * real key events, and the second one calls ACTION_SET_TEXT on a focused editable field — of
     * which a signage surface has none — so on a non-rooted player a remote key press used to
     * reach nothing at all. Dispatching in-process removes that dependency entirely.
     */
    private fun handleSendText(jsonObject: JSONObject) {
        val text = jsonObject.optString("message")

        // One character is a key trigger, not something to type. Handling it here instead of
        // injecting it also means it is not delivered twice on a rooted box, where the injected
        // event would come back through PlayerActivity.dispatchKeyEvent as a second activation.
        if (text.length == 1 && isBoundToInteractivity(text)) {
            Log.i(TAG, "remote key '$text' is bound to an interactivity — dispatching in-process")
            LocalBroadcastManager.getInstance(context).sendBroadcast(
                Intent(REMOTE_KEY_PRESS).putExtra(EXTRA_KEY, text.lowercase())
            )
            return
        }

        // Longer text is text. `input text` injects one key event per character, so typing "cat"
        // into a web app would otherwise fire an "a" trigger mid-word — tell the player to ignore
        // the keys it is about to see.
        execute(InputAction.getText(jsonObject), suppressKeyTriggers = text.length > 1)
    }

    /**
     * CMS "Run now": play an on-demand interactivity once, immediately.
     *
     * The message is fire-and-forget — the CMS gets no acknowledgement and the broker does not
     * retain it, so it is run on arrival and never stored. Whether the trigger exists, and whether
     * its restrictions allow it right now, is decided by
     * [com.signagex.ai.ui.player.PlayerViewModel.triggerInteractivity], which is the same gate
     * every other activation source goes through.
     */
    private fun handleRunInteractivity(jsonObject: JSONObject) {
        val id = InputAction.getInteractivityId(jsonObject)
        if (id == null) {
            Log.e(TAG, "run_interactivity without data.interactivity_id — ignoring: $jsonObject")
            return
        }
        Log.i(TAG, "run_interactivity received for '$id'")
        LocalBroadcastManager.getInstance(context).sendBroadcast(
            Intent(RUN_INTERACTIVITY).putExtra(EXTRA_INTERACTIVITY_ID, id)
        )
    }

    private fun armKeyTriggerSuppression() {
        LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(SUPPRESS_KEY_TRIGGERS))
    }

    /**
     * Whether [text] is claimed by any configured `key_press`. This is a cheap membership test,
     * not the gate — [com.signagex.ai.ui.player.PlayerViewModel] re-resolves the key and evaluates
     * the restriction groups against the live player identity before anything plays.
     */
    private fun isBoundToInteractivity(text: String): Boolean =
        InteractivityMatcher.parse(mPref.getString(PREF_DEVICE_INTERACTIVITY).orEmpty())
            .any { item -> item.keyPress.orEmpty().any { it.trim().equals(text, ignoreCase = true) } }

    /** `optString` turns JSON null into the text "null"; the CMS sends `"campaign_id": null`. */
    private fun JSONObject?.optStringOrNull(name: String): String? {
        if (this == null || isNull(name)) return null
        return optString(name).takeIf { it.isNotBlank() }
    }

    private fun setupPlayer(message: String) {
        mPref.putString(PREF_DEVICE_DETAILS, message)
        // Kept current even when the player screen is not open; see PlayerConfig.
        try {
            val settings = com.google.gson.Gson()
                .fromJson(message, com.signagex.ai.domain.PlayerModel::class.java)?.settings
            if (settings != null) com.signagex.ai.data.settings.PlayerConfig.update(context, settings)
        } catch (e: Exception) {
            Log.w(TAG, "setup_player settings unreadable: ${e.message}")
        }
        // Details, not a playlist: the view model applies settings in place and only restarts
        // playback when pairing or the stop state changed.
        LocalBroadcastManager.getInstance(context)
            .sendBroadcast(Intent(com.signagex.ai.ui.player.PlayerViewModel.DEVICE_DETAILS_CHANGED))
    }

    sealed class MqttInstantAction {
        data class RemoteViewQuality(val mode: com.signagex.ai.data.screencapture.RemoteViewMode) : MqttInstantAction()
        data object StartRemoteView : MqttInstantAction()
        data object StopRemoteView : MqttInstantAction()
        data object NoActionRequired : MqttInstantAction()
        /** `action_delete`. [retained] is true for a copy the broker replayed on (re)subscribe. */
        data class DeletePlayer(val retained: Boolean = false) : MqttInstantAction()

        /** `action_reboot`. [retained] is true for a copy the broker replayed on reconnect. */
        data class Reboot(val retained: Boolean) : MqttInstantAction()
        data object SendLogs : MqttInstantAction()
        data class CaptureProofScreenshot(val requestId: String?, val campaignId: String?) : MqttInstantAction()
        data class ProofScreenshotSchedule(
            val intervalMinutes: Int,
            val until: String?,
            val campaignId: String?,
        ) : MqttInstantAction()
    }
}