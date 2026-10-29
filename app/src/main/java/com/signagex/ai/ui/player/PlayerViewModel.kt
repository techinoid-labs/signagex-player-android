package com.signagex.ai.ui.player

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance
import com.google.gson.Gson
import com.signagex.ai.data.PlayerSettings
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_INTERACTIVITY
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.restriction.CampaignScheduler
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.data.state.ContentSyncAck
import com.signagex.ai.domain.PlayerModel
import com.signagex.ai.domain.StopReason
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.interactivity.InteractivityData
import com.signagex.ai.networks.NetworkReceiver
import com.signagex.ai.ui.fragments.download.DownloadHelper
import com.signagex.ai.utils.FileUtils
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager
import com.signagex.ai.utils.Utils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject


@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val application: Application,
    private val mPlaylist: com.signagex.ai.playlist.CampaignCycler,
    private val mPref: SharedPrefsHelper,
    private val restrictionEngine: RestrictionEngine,
    private val campaignScheduler: CampaignScheduler,
    private val logManager: LogQueueManager,
) : ViewModel() {
    companion object {
        private const val TAG = "PlayerViewModel"
        const val MQTT_MESSAGE_RECEIVED = "mqtt.message.received"
        const val MQTT_MESSAGE_RECEIVED_DELETE_PLAYER = "mqtt.message.received.delete.player"
        const val TOUCH_INTERACTIVITY = "com.signagex.TOUCH_INTERACTIVITY"

        /** A web app ended the current campaign (`signage.stopCurrentCampaign`). */
        const val STOP_CURRENT_CAMPAIGN = "com.signagex.STOP_CURRENT_CAMPAIGN"
        private const val APP_CAMPAIGN_STOP_DEBOUNCE_MS = 1_000L
    }

    sealed class UIManager {
        data object ConnectingScreen : UIManager()
        data class ShowParingScreen(val message: String) : UIManager()

        /**
         * The backend answered `action_stop_player`. [reason] is the raw wire value — the
         * fragment resolves it, so a value added after this build still renders as a generic
         * stop instead of throwing on the way to the screen.
         */
        data class StoppedScreen(val reason: String?, val playerCode: String?) : UIManager()
        data object NoContentScreen : UIManager()
        data class DownloadingScreen(val mediaList: List<String>) : UIManager()
        data class ApplyRotation(val rotation: String) : UIManager()
        data class DisplayMedia(
            val campaign: com.signagex.ai.domain.model.campaign.Campaign,
            val playbackType: String,
        ) : UIManager()
    }

    // SGX-008: Backing property is private — external access only via uiObserver()
    private val _uiManager = MutableLiveData<UIManager>()

    private val appReceiver = AppReceiver()
    private val networkReceiver = NetworkReceiver(this)
    private var durationJob: Job? = null

    // Current playing campaign ID for tracking
    private var currentPlayingCampaignId: String? = null
    @Volatile private var isDisplayingCampaign = false

    // Campaign validity listener
    private val validityListener = object : CampaignScheduler.CampaignValidityListener {
        override fun onCampaignBecameValid(campaign: com.signagex.ai.domain.model.campaign.Campaign) {
            try {
                Log.i(
                    TAG,
                    "Campaign ${campaign.campaign_id} became valid - checking if should start playback"
                )

                // If no campaign is currently playing, start this one
                val currentCampaign = mPlaylist.getCurrentCampaign()
                if (currentCampaign == null || currentPlayingCampaignId == null) {
                    Log.i(
                        TAG,
                        "No campaign currently playing, starting valid campaign ${campaign.campaign_id}"
                    )
                    // Find and start the valid campaign
                    val campaigns = mPlaylist.getCampaignList()
                    val campaignIndex =
                        campaigns.indexOfFirst { it.campaign_id == campaign.campaign_id }
                    if (campaignIndex >= 0) {
                        mPlaylist.setCampaignIndex(campaignIndex)
                        Handler(Looper.getMainLooper()).post {
                            displayNextCampaign()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling campaign became valid: ${e.message}", e)
            }
        }

        override fun onCampaignBecameInvalid(
            campaign: com.signagex.ai.domain.model.campaign.Campaign,
            reason: String,
        ) {
            try {
                Log.i(TAG, "Campaign ${campaign.campaign_id} became invalid (reason: $reason)")

                // If this is the currently playing campaign, stop it
                if (currentPlayingCampaignId == campaign.campaign_id) {
                    Log.d(
                        TAG,
                        "Stopping currently playing campaign ${campaign.campaign_id} due to: $reason"
                    )
                    Handler(Looper.getMainLooper()).post {
                        stopCurrentCampaignGracefully()
                        // Try to find and start next valid campaign
                        displayNextCampaign()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling campaign became invalid: ${e.message}", e)
            }
        }
    }


    fun uiObserver(): LiveData<UIManager> {
        return _uiManager
    }

    /** Called by NetworkReceiver when connectivity is lost. */
    fun showConnectingScreen() {
        _uiManager.postValue(UIManager.ConnectingScreen)
    }


    override fun onCleared() {
        super.onCleared()
        cancelDuration()
        cancelInteractivityTimeout()

        // SGX-007: Unregister broadcast receivers to prevent memory leaks
        try { getInstance(application).unregisterReceiver(appReceiver) } catch (e: Exception) {}
        try { application.unregisterReceiver(networkReceiver) } catch (e: Exception) {}

        // Clean up campaign scheduler
        try {
            campaignScheduler.removeValidityChangeListener(validityListener)
            campaignScheduler.unregisterAllCampaigns()
            campaignScheduler.stopMonitoring()
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning up campaign scheduler: ${e.message}", e)
        }
    }

    fun startSession(activity: android.app.Activity? = null) {
        startSignage(activity = activity)
        registerReceiver()
        startService()

        // Initialize campaign scheduler
        try {
            campaignScheduler.addValidityChangeListener(validityListener)
            campaignScheduler.startMonitoring()
            Log.i(TAG, "Campaign scheduler initialized and started")
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing campaign scheduler: ${e.message}", e)
        }
    }


    fun startSignage(fromBroadCast: Boolean = false, activity: android.app.Activity? = null) {
        cancelDuration()
        // SGX-045: Reset playing ID so campaign re-display is not blocked after republish
        currentPlayingCampaignId = null

        val details = mPref.getString(PREF_DEVICE_DETAILS)
        val playlistResponseDetails = mPref.getString(PREF_DEVICE_PLAYLIST)

        Log.i(TAG, "startSignage: $playlistResponseDetails")

        if (details.isNullOrEmpty()) {
            _uiManager.value = UIManager.ConnectingScreen
            return
        }

        val data: PlayerModel = Gson().fromJson(details, PlayerModel::class.java)

        // SGX-056: the engine cannot answer player_tag / player_name / player_os restrictions
        // without knowing which screen it is. The CMS's own record (`data`) is the source of
        // truth — the campaign payload's `player_tags` is only an echo of it, and older
        // payloads do not carry it at all.
        restrictionEngine.mergePlayerIdentity(
            tags = data.data?.tags,
            name = data.data?.name ?: data.player_name,
            os = data.data?.osversion ?: data.platform,
        )

        // Handled before the settings block on purpose: a stop response carries `settings: {}`,
        // which Gson turns into a Setting whose every field is 0/false. Applying that would
        // mute the screen and drop its brightness as though the CMS had asked for it — an
        // empty settings object means "not sent", not "set everything to zero".
        //
        // A stop is NOT an unpair. The playlist, the cached media, the content timestamps and
        // the pairing state all stay exactly as they are: the backend deleted nothing, and a
        // restore has to resume instantly rather than pay for a full re-sync. All that changes
        // is what is on the glass.
        if (!data.paired && data.action.equals(StopReason.ACTION_STOP_PLAYER, ignoreCase = true)) {
            Log.i(TAG, "player stopped by CMS (reason=${data.reason}) — cache left intact")
            logManager.addLog(
                "player_logs",
                "Player stopped by CMS (reason=${data.reason ?: "unspecified"})",
                LogLevel.WARNING,
                "",
            )
            _uiManager.value = UIManager.StoppedScreen(data.reason, data.player_code)
            return
        }

        if (data.settings != null) {
           if (!Utils.isFireTVDevice(application)) {
               Log.i(TAG, "device is not firStick apply settings ....")
               PlayerSettings.applySettings(data.settings, activity)
           }
            data.settings.screen_rotation?.let {
                val rotation = data.settings.screen_rotation
              if (!Utils.isFireTVDevice(application)) {
                  _uiManager.value = UIManager.ApplyRotation(rotation)
              }
            }
        }

        // Branch on `paired`, never on `action` alone: `action_setup_player` comes back both
        // for an unknown device that must show a pairing code AND for a healthy provisioned
        // screen that should just carry on playing — so reading the action first would send a
        // perfectly good screen back to a pairing prompt it does not need.
        if (!data.paired) {
            _uiManager.value = UIManager.ShowParingScreen(data.player_code)
            return
        }

        val playlistResponse = mPref.getString(PREF_DEVICE_PLAYLIST)
        Log.d(TAG, "playlist_details $playlistResponse")

        playlistResponse?.let {
            // SGX-052: a cached blob CampaignCycler cannot consume is dead weight — clear it so
            // it does not survive restarts and keep getting re-parsed. Campaigns already parsed
            // this session stay in memory, so a live player is not interrupted by the cleanup.
            if (!mPlaylist.parse(playlistResponse) && playlistResponse.isNotEmpty()) {
                Log.w(TAG, "discarding unusable cached playlist (${playlistResponse.length} chars)")
                mPref.putString(PREF_DEVICE_PLAYLIST, "")
            }
            val campaigns = mPlaylist.getCampaignList()

            Log.d(TAG, "total_campaigns: ${campaigns.size}")
            logManager.addLog("player_logs", "Loaded ${campaigns.size} campaign(s)", LogLevel.INFO, "")

            if (campaigns.isEmpty()) {
                com.signagex.ai.data.downloader.DownloadManagerHelper.retainDownloads(application, emptyList())
                _uiManager.value = UIManager.NoContentScreen
                // Unregister all campaigns from scheduler
                try {
                    campaignScheduler.unregisterAllCampaigns()
                } catch (e: Exception) {
                    Log.e(TAG, "Error unregistering campaigns: ${e.message}", e)
                }
                ContentSyncAck.applied(application)
                return
            }

            // SGX-056: when the payload carries `player_tags` it is this screen's tag list,
            // fresher than the cached pairing record. An absent or empty array means the
            // publisher did not send one — NOT that the screen lost its tags — so it must
            // never overwrite what the pairing response established.
            campaigns.flatMap { it.player_tags.orEmpty() }.distinct()
                .takeIf { it.isNotEmpty() }
                ?.let { restrictionEngine.updatePlayerTags(it) }

            // Register all campaigns with the scheduler for monitoring
            try {
                campaigns.forEach { campaign ->
                    campaignScheduler.registerCampaign(campaign)
                }
                Log.d(TAG, "Registered ${campaigns.size} campaigns with scheduler")
            } catch (e: Exception) {
                Log.e(TAG, "Error registering campaigns with scheduler: ${e.message}", e)
            }

            val mediaList = DownloadHelper.getDownloadableMedia(campaigns, application)
            com.signagex.ai.data.downloader.DownloadManagerHelper.retainDownloads(application, mediaList)
            if (mediaList.isEmpty()) {
                displayNextCampaign()
                if (fromBroadCast) verifyWebAppUpdates(campaigns)
                // Every file is on disk and the schedule is live. Also where a download pass
                // ends up: DownloadFragment calls back into startSignage() when it finishes.
                ContentSyncAck.applied(application)
            } else {
                Log.d(TAG, "mediaList: $mediaList")
                _uiManager.postValue(UIManager.DownloadingScreen(mediaList))
            }
        }
    }

    private fun startService() {
        if (MqttClientService.isRunning()) return

        val serviceIntent = Intent(application, MqttClientService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            application.startForegroundService(serviceIntent)
        } else {
            application.startService(serviceIntent)
        }
    }

    /**
     * SGX-050: Silently re-download web-app files in the background.
     * Previously this deleted the cached file and showed DownloadingScreen,
     * which destroyed the currently-playing WebView → blank white screen.
     * Now we just re-download (DownloadManager overwrites) without interrupting display.
     */
    private fun verifyWebAppUpdates(campaigns: List<Campaign>) {
        val mediaList = DownloadHelper.getWebApps(campaigns, application)
        if (mediaList.isEmpty()) return

        Log.i(TAG, "verifyWebAppUpdates: silently re-downloading ${mediaList.size} web-app(s)")

        // Delete old files and re-download silently — no DownloadScreen
        for (media in mediaList) {
            val filePath =
                File(FileUtils.getFilePath(media, application))
            if (filePath.exists()) {
                filePath.delete()
                Log.d(TAG, "Deleted cached webapp for refresh: ${filePath.name}")
            }
        }

        // Enqueue downloads silently in background — no UI interruption
        viewModelScope.launch {
            try {
                com.signagex.ai.data.downloader.DownloadManagerHelper.enqueueDownloads(
                    application, mediaList
                ) { completed, total ->
                    Log.d(TAG, "Background webapp download: $completed/$total")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Background webapp download failed: ${e.message}", e)
            }
        }
    }

    private var lastAppCampaignStopAt = 0L

    private inner class AppReceiver : BroadcastReceiver() {
        override fun onReceive(p0: Context?, p1: Intent?) {
            when (p1?.action) {
                MQTT_MESSAGE_RECEIVED -> {
                    startSignage(true)
                }

                TOUCH_INTERACTIVITY -> {
                    val touchX = p1.getFloatExtra("touch_x", -1f)
                    val touchY = p1.getFloatExtra("touch_y", -1f)

                    val interactivityID = p1.getStringExtra("interactivity_id")
                    checkTouchReceive(touchX, touchY, interactivityID)

                    val keypress = p1.getStringExtra("keypress")
                    if (!keypress.isNullOrEmpty()) {
                        handleKeypress(keypress, interactivityID)
                    }
                }

                STOP_CURRENT_CAMPAIGN -> {
                    // startSession() re-registers this receiver on every onResume, so one
                    // broadcast can arrive more than once; a second delivery would skip a
                    // whole campaign.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastAppCampaignStopAt < APP_CAMPAIGN_STOP_DEBOUNCE_MS) return
                    lastAppCampaignStopAt = now
                    Log.i(TAG, "web app ended campaign $currentPlayingCampaignId — moving on")
                    stopCurrentCampaignGracefully()
                    displayNextCampaign()
                }

                MQTT_MESSAGE_RECEIVED_DELETE_PLAYER -> {
                    mPlaylist.clearCampaignList()
                    currentPlayingCampaignId = null
                    // Unregister all campaigns from scheduler
                    try {
                        campaignScheduler.unregisterAllCampaigns()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error unregistering campaigns on delete: ${e.message}", e)
                    }
                }
            }
        }
    }

    private fun handleKeypress(key: String, interactivityID: String?) {
        Log.d(TAG, "Key press received: $key, interactivityID: $interactivityID")
        playInteractivity(interactivityID)

    }

    private fun registerReceiver() {
        val intentFilter = IntentFilter()
        intentFilter.addAction(MQTT_MESSAGE_RECEIVED)
        intentFilter.addAction(MQTT_MESSAGE_RECEIVED_DELETE_PLAYER)
        intentFilter.addAction(TOUCH_INTERACTIVITY)
        intentFilter.addAction(STOP_CURRENT_CAMPAIGN)
        getInstance(application).registerReceiver(appReceiver, intentFilter)

        val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
        application.registerReceiver(networkReceiver, filter)
    }

    private fun displayNextCampaign() {
        // SGX-045: Prevent concurrent re-entry from validity listener + duration timer
        if (isDisplayingCampaign) {
            Log.w(TAG, "displayNextCampaign() already in progress, skipping")
            return
        }
        isDisplayingCampaign = true
        try {
            // Find the next scheduled campaign
            val scheduledCampaign = findNextScheduledCampaign()

            if (scheduledCampaign == null) {
                Log.w(TAG, "No scheduled campaigns found")
                currentPlayingCampaignId = null
                _uiManager.value = UIManager.NoContentScreen
                return
            }

            // Note: We no longer skip re-display for same campaign — startSignage()
            // resets currentPlayingCampaignId when new data arrives via MQTT.

            // Update current playing campaign ID
            currentPlayingCampaignId = scheduledCampaign.campaign_id

            Log.i(
                TAG,
                "display next campaign !!!! ${scheduledCampaign.zones.size} (ID: ${scheduledCampaign.campaign_id})"
            )
            _uiManager.postValue(UIManager.DisplayMedia(scheduledCampaign, "playbackType"))
            logManager.addLog("player_logs", "Playing campaign: ${scheduledCampaign.campaign_name} (${scheduledCampaign.campaign_id})", LogLevel.INFO, "")
            scheduledCampaign.campaign_settings.duration.toIntOrNull()?.let {
                Log.d(TAG, "campaign size ${mPlaylist.getCampaignList().size}")
                if (mPlaylist.getCampaignList().size == 1) {
                    setDuration(Int.MAX_VALUE)
                } else {
                    setDuration(it)
                }
            }
            Log.i(TAG, "duration: ${scheduledCampaign.campaign_settings.duration}")
        } finally {
            isDisplayingCampaign = false
        }
    }

    private fun stopCurrentCampaignGracefully() {
        try {
            Log.i(TAG, "Stopping current campaign gracefully")

            // Cancel any ongoing duration timers
            cancelDuration()
            cancelInteractivityTimeout()

            currentPlayingCampaignId = null

        } catch (e: Exception) {
            Log.e(TAG, "Error stopping campaign gracefully: ${e.message}", e)
        }
    }

    fun isCampaignScheduled(campaign: com.signagex.ai.domain.model.campaign.Campaign?): Boolean {
        if (campaign == null) {
            Log.d(TAG, "Campaign is null, not scheduled")
            return false
        }

        return try {
            val isScheduled =
                restrictionEngine.isCampaignScheduled(campaign.campaign_schedule, campaign.player_tags)
            Log.i(
                TAG,
                "Campaign ${campaign.campaign_id} (${campaign.campaign_name}) scheduled: $isScheduled"
            )
            isScheduled
        } catch (e: Exception) {
            Log.e(TAG, "Error checking campaign schedule: ${e.message}", e)
            false
        }
    }

    private fun findNextScheduledCampaign(): com.signagex.ai.domain.model.campaign.Campaign? {
        val campaigns = mPlaylist.getCampaignList()
        if (campaigns.isEmpty()) {
            Log.d(TAG, "No campaigns available")
            return null
        }

        val currentIndex = mPlaylist.getCurrentCampaignIndex()
        val startIndex = (currentIndex + 1) % campaigns.size
        var checkedCount = 0

        var index = startIndex
        while (checkedCount < campaigns.size) {
            val campaign = campaigns[index]
            if (isCampaignScheduled(campaign)) {
                mPlaylist.setCampaignIndex(index)
                Log.d(TAG, "Found scheduled campaign at index $index: ${campaign.campaign_name}")
                return campaign
            }
            index = (index + 1) % campaigns.size
            checkedCount++
        }

        Log.w(TAG, "No scheduled campaigns found after checking all ${campaigns.size} campaigns")
        return null
    }

    private fun isCampaignPaused(): Boolean? {
        val currentCampaign = mPlaylist.getCurrentCampaign()
        val isPaused = currentCampaign?.is_paused
        Log.d(TAG, "isCampaignPaused: $isPaused")
        return isPaused
    }


    private fun currentCampaign() {
        val currentCampaign = mPlaylist.getCurrentCampaign()
        Log.d(TAG, "Current campaign !!!! ${currentCampaign?.zones?.size}")

        if (mPlaylist.getCampaignList().size != 1) {
            val duration = currentCampaign?.campaign_settings?.duration?.toInt()?.times(1000L)
            Log.d(TAG, "Campaign duration: $duration ms")

            // Start a timer to call enqueueInteractivity after duration
            if (duration != null) {
                Handler(Looper.getMainLooper()).postDelayed({
                    checkEnqueuedInteractivity()
                }, duration)
            }
        }
    }


    private fun setDuration(duration: Int) {
        durationJob?.cancel()
        // SGX-045: Int.MAX_VALUE means "play forever" — no timer needed
        if (duration == Int.MAX_VALUE) {
            Log.d(TAG, "Duration is MAX_VALUE (single campaign), no timer needed")
            return
        }
        // SGX-007: Use viewModelScope instead of bare CoroutineScope to prevent leaks
        durationJob = viewModelScope.launch(Dispatchers.IO) {
            val durationMillis = duration * 1000L
            delay(durationMillis)
            withContext(Dispatchers.Main) { displayNextCampaign() }
            Log.w(TAG, "display next campaign !!!!")
        }
    }


    private fun checkTouchReceive(touchX: Float, touchY: Float, interactivityID: String?) {
        if (touchX == -1f || touchY == -1f) return
        Log.d(TAG, "checkTouchReceive: x=$touchX, y=$touchY, interactivityID=$interactivityID")

        interactivityID?.let { id ->
            val interactivityJson = mPref.getString(PREF_DEVICE_INTERACTIVITY)

            if (interactivityJson.isNullOrEmpty()) {
                Log.e(TAG, "Interactivity JSON is null or empty")
                return
            }
            Log.d(TAG, "Interactivity JSON: $interactivityJson")

            val interactivityData =
                Gson().fromJson(interactivityJson, InteractivityData::class.java)

            if (interactivityData?.interactivity.isNullOrEmpty()) {
                Log.e(TAG, "Interactivity list is null or empty")
                return
            }

            val interactivityObj = interactivityData.interactivity.find { it.id == id }

            if (interactivityObj == null) {
                Log.e(TAG, "No interactivity found for ID: $id")
                return
            }

            if (interactivityObj.triggers.isNullOrEmpty()) {
                Log.e(TAG, "Triggers list is null or empty for ID: $id")
                return
            }

            val triggerType = interactivityObj.triggers.firstOrNull()?.triggerType

            if (triggerType != null) {
                Log.d(TAG, "Trigger Type: $triggerType")
                when (triggerType) {
                    "Play" -> playInteractivity(id)
                    "Enqueue" -> enqueueInteractivity(id)
                    "Stop" -> stopInteractivity(id)
                    "Play and Enqueue" -> playInteractivity(id)
                    else -> Log.d(TAG, "Unknown triggerType: $triggerType")
                }
            } else {
                Log.e(TAG, "triggerType is null for ID: $id")
            }
        }
    }


    private fun playInteractivity(interactivityID: String?) {
        Log.d(TAG, "playInteractivity: $interactivityID")
        val interactivityJson = mPref.getString(PREF_DEVICE_INTERACTIVITY)
        interactivityJson?.let {
            mPlaylist.handleInteractivity(interactivityJson, interactivityID!!)
            val campaigns = mPlaylist.getCampaignList()

            interactivityTimeout(interactivityJson)


            val mediaList = DownloadHelper.getDownloadableMedia(campaigns, application)
            if (mediaList.isEmpty()) {
                displayNextCampaign()
            } else {
                _uiManager.postValue(UIManager.DownloadingScreen(mediaList))

                // Wait for media to download, then play interactivity
                DownloadHelper.downloadMedia(mediaList) { success ->
                    if (success) {
                        Log.d(TAG, "Download complete, playing interactivity...")
                        displayNextCampaign()
                    } else {
                        Log.e(TAG, "Media download failed!")
                    }
                }
            }
        }
    }

    private fun interactivityTimeout(json: String) {
        var showTime = 0

        val interactivity = Gson().fromJson(json, InteractivityData::class.java)
        showTime += interactivity.interactivity
            .flatMap { it.triggers }
            .flatMap { it.content }
            .flatMap { it.zones }
            .flatMap { it.mediaItems }
            .sumOf { it.settings?.duration ?: 0 }

        Log.d(TAG, "interactivity timeout : $showTime")
        startInteractivityTimeout(showTime.toLong())
    }

    private var interactivityHandler: Handler? = null
    private var interactivityRunnable: Runnable? = null

    private fun startInteractivityTimeout(showTime: Long) {
        cancelInteractivityTimeout()
        interactivityRunnable = Runnable {
            Log.d(TAG, "interactivity start signage on timeouot")

            startSignage()
        }

        interactivityHandler = Handler(Looper.getMainLooper())
        interactivityHandler?.postDelayed(interactivityRunnable!!, showTime * 1000L)
    }

    private fun cancelInteractivityTimeout() {
        interactivityRunnable?.let { interactivityHandler?.removeCallbacks(it) }
    }

    private fun cancelDuration() {
        durationJob?.cancel()
    }

    private val interactivityQueue = mutableListOf<String>() // Queue for interactivity items

    private fun startCampaign() {
        val currentCampaign = mPlaylist.getCurrentCampaign()

        if (currentCampaign != null) {
            val hasReachedEndTime = try {
                restrictionEngine.hasReachedEndTime(currentCampaign.campaign_schedule)
            } catch (e: Exception) {
                Log.e(TAG, "Error checking end time: ${e.message}", e)
                false
            }

            if (hasReachedEndTime) {
                Log.i(
                    TAG,
                    "🎬 Current campaign ${currentCampaign.campaign_id} has reached end time, finding next scheduled campaign"
                )
                displayNextCampaign()
                return
            }

            if (!isCampaignScheduled(currentCampaign)) {
                Log.d(TAG, "🎬 Current campaign is not scheduled, finding next scheduled campaign")
                displayNextCampaign()
                return
            }
        }

        Log.i(
            TAG,
            "🎬 Current campaign is displaying: ${currentCampaign?.zones?.size} zones (ID: ${currentCampaign?.campaign_id})"
        )

        val duration = currentCampaign?.campaign_settings?.duration?.toIntOrNull() ?: 0
        if (duration > 0) {
            val durationMillis = duration * 1000L
            Log.d(
                TAG,
                "⏳ Campaign duration: $durationMillis ms. Interactivity will play after this."
            )

            Handler(Looper.getMainLooper()).postDelayed({
                Log.d(TAG, "Campaign duration complete! Checking interactivity queue.")

                val stillValid = currentCampaign?.let { isCampaignScheduled(it) } ?: false
                if (!stillValid) {
                    Log.d(TAG, "🔄 Campaign became invalid during playback, finding next campaign")
                    displayNextCampaign()
                    return@postDelayed
                }

                if (interactivityQueue.isNotEmpty()) {
                    Log.d(TAG, "Playing enqueued interactivity after campaign ends.")
                    playNextFromQueue()
                } else {
                    Log.d(TAG, "🔄 No interactivity found, restarting campaign.")
                    displayNextCampaign()
                }
            }, durationMillis)
        } else {
            Log.e(TAG, "Campaign duration is missing! Skipping timer.")
        }
    }


    private fun enqueueInteractivity(interactivityID: String) {
        interactivityQueue.add(interactivityID)
        Log.i(
            TAG,
            "📥 Enqueued interactivity: $interactivityID. Queue size: ${interactivityQueue.size}"
        )

        val isCampaignRunning = isCampaignActive()

        if (!isCampaignRunning) {
            Log.d(TAG, "No active campaign, playing enqueued interactivity now.")
            playNextFromQueue()
        } else {
            val campaignDuration = getCampaignDurationMillis()
            Log.d(
                TAG,
                "🕒 Campaign is still playing. Interactivity will be played after duration: $campaignDuration ms"
            )

            Handler(Looper.getMainLooper()).postDelayed({
                Log.d(TAG, "Campaign duration complete! Checking interactivity queue.")
                if (interactivityQueue.isNotEmpty()) {
                    playNextFromQueue()
                } else {
                    Log.d(TAG, "No interactivity found, restarting campaign.")
                    startCampaign()
                }
            }, campaignDuration)
        }
    }

    private fun getCampaignDurationMillis(): Long {
        val currentCampaign = mPlaylist.getCurrentCampaign()
        return (currentCampaign?.campaign_settings?.duration?.toIntOrNull() ?: 0) * 1000L
    }

    private fun isCampaignActive(): Boolean {
        val currentCampaign = mPlaylist.getCurrentCampaign()
        return currentCampaign != null && currentCampaign.campaign_settings.duration.toIntOrNull() ?: 0 > 0
    }


    private fun playNextFromQueue() {
        if (interactivityQueue.isNotEmpty()) {
            val nextInteractivity = interactivityQueue.removeAt(0)
            Log.d(TAG, "Playing interactivity: $nextInteractivity")

            playInteractivity(nextInteractivity)

            // SGX-013: Read actual interactivity duration instead of hardcoded 10000L
            val interactivityJson = mPref.getString(PREF_DEVICE_INTERACTIVITY)
            val durationMillis = try {
                val interactivityData = com.google.gson.Gson().fromJson(interactivityJson, InteractivityData::class.java)
                val totalDuration = interactivityData?.interactivity
                    ?.flatMap { it.triggers }
                    ?.flatMap { it.content }
                    ?.flatMap { it.zones }
                    ?.flatMap { it.mediaItems }
                    ?.sumOf { it.settings?.duration ?: 0 } ?: 0
                if (totalDuration > 0) totalDuration * 1000L else 10_000L // fallback 10s
            } catch (e: Exception) {
                Log.w(TAG, "Could not read interactivity duration, using 10s default: ${e.message}")
                10_000L
            }
            Log.d(TAG, "Interactivity duration: $durationMillis ms")

            Handler(Looper.getMainLooper()).postDelayed({
                Log.d(TAG, "Interactivity completed. Checking next.")

                if (interactivityQueue.isNotEmpty()) {
                    playNextFromQueue()
                } else {
                    Log.d(TAG, "No more interactivity. Restarting campaign.")
                    startCampaign()
                }
            }, durationMillis)
        } else {
            Log.d(TAG, "No enqueued interactivity. Restarting campaign.")
            startCampaign()
        }
    }


    private fun checkEnqueuedInteractivity() {
        if (interactivityQueue.isNotEmpty()) {
            Log.d(TAG, "▶️ Playing next enqueued interactivity")
            playNextFromQueue()
        } else {
            Log.d(TAG, "⚠️ No enqueued interactivity")
        }
    }

    private fun stopInteractivity(interactivityID: String?) {
        if (interactivityID.isNullOrEmpty()) return

        Log.d(TAG, "🛑 Stopping interactivity for ID: $interactivityID")

        cancelInteractivityTimeout()
        cancelDuration()

        val isCurrentlyPlaying = interactivityQueue.contains(interactivityID)
        if (isCurrentlyPlaying) {
            Log.d(TAG, "🛑 Removing interactivity from queue: $interactivityID")
            interactivityQueue.remove(interactivityID)
        }


        stopMediaPlayback(interactivityID)

        if (interactivityQueue.isEmpty()) {
            Log.d(TAG, "🔄 No more interactivity in queue. Restarting campaign.")
            startCampaign()
        }
    }


    private fun stopMediaPlayback(interactivityID: String) {
        Log.d(TAG, "🛑 Stopping media playback for interactivity ID: $interactivityID")
        startSignage()


    }


    private fun playAndEnqueue() {
        // ToDo: Play media and enqueue interactivity
    }

}
