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
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance
import com.google.gson.Gson
import com.signagex.ai.data.PlayerSettings
import com.signagex.ai.data.downloader.DownloadManagerHelper
import com.signagex.ai.data.interactivity.InteractivityCampaignMapper
import com.signagex.ai.data.interactivity.InteractivityScheduler
import com.signagex.ai.data.interactivity.InteractivityStore
import com.signagex.ai.data.interactivity.LocalApiServer
import com.signagex.ai.data.mqtt.MqttMessageManager
import com.signagex.ai.data.webapp.SignageJsBridge
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.restriction.CampaignScheduler
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.data.settings.DisplayPower
import com.signagex.ai.data.settings.PlayerConfig
import com.signagex.ai.data.settings.PlayerConfigRuntime
import com.signagex.ai.data.settings.WorkingHours
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.data.state.ContentSyncAck
import com.signagex.ai.domain.PlayerModel
import com.signagex.ai.data.state.PlaylistOwner
import com.signagex.ai.domain.Setting
import com.signagex.ai.domain.StopReason
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.Trigger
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject


@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val application: Application,
    private val mPlaylist: com.signagex.ai.playlist.CampaignCycler,
    private val mPref: SharedPrefsHelper,
    private val restrictionEngine: RestrictionEngine,
    private val interactivityStore: InteractivityStore,
    private val campaignScheduler: CampaignScheduler,
    private val logManager: LogQueueManager,
    private val playbackAnnouncer: com.signagex.ai.data.nowplaying.PlaybackAnnouncer,
) : ViewModel() {
    companion object {
        private const val TAG = "PlayerViewModel"

        /** A campaign's length on screen when the CMS sent none (the backend's playlist default). */
        private const val DEFAULT_CAMPAIGN_SECONDS = 30
        const val MQTT_MESSAGE_RECEIVED = "mqtt.message.received"
        const val MQTT_MESSAGE_RECEIVED_DELETE_PLAYER = "mqtt.message.received.delete.player"

        /**
         * The cached device details (pairing state + Player Configuration) changed, from either
         * `player/connection` or MQTT `action_setup_player`. Unlike [MQTT_MESSAGE_RECEIVED] it does
         * not restart playback unless the pairing or stop state moved.
         */
        const val DEVICE_DETAILS_CHANGED = "device.details.changed"

        /** `trigger_type` values, exactly as the CMS spells them on the wire. */
        private const val TRIGGER_PLAY = "play"
        private const val TRIGGER_STOP = "stop"
        private const val TRIGGER_ENQUEUE = "enqueue"
        private const val TRIGGER_ENQUEUE_AND_PLAY = "enqueue_and_play"

        /** What activated an interactivity item — logged, and carried into the player log. */
        private const val SOURCE_KEY_PRESS = "key_press"
        private const val SOURCE_TOUCH = "touch_region"
        private const val SOURCE_ON_DEMAND = "on_demand"
        private const val SOURCE_QUEUE = "queue"
        private const val SOURCE_LOCAL_API = "local_api"
        private const val SOURCE_TIMEOUT = "interactivity_timeout"

        /** play_on_demand modes, as OnSign's HTTP trigger names them. */
        private const val MODE_PLAY = "play"
        private const val MODE_QUEUE = "queue"
        private const val MODE_PLAY_QUEUE = "playqueue"

        /**
         * Minimum gap between two `signage.stopCurrentCampaign()` calls. A page that is the only
         * thing in the playlist is re-displayed by its own request, so without this a widget with
         * `autoTerminate` on would end itself, restart, and end itself again in a tight loop.
         */
        private const val WEB_APP_STOP_DEBOUNCE_MS = 2_000L

        /**
         * How long key triggers stay muted once remote typing starts. Covers the `su` spawn
         * inside ShellExecutor plus the injection itself; the characters land within a few
         * hundred ms of each other once `input text` is actually running.
         */
        private const val REMOTE_TYPING_SUPPRESSION_MS = 5_000L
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
            /** Proof-of-play `playback_reason` for everything this layout plays. */
            val playbackReason: String = com.signagex.ai.data.pop.ContentPlayReport.REASON_SCHEDULED,
            /**
             * How long the layout stays on screen before something else takes its place (its
             * turn in the screen loop, an on-demand run, a trigger's time). Null: until replaced.
             * Proof of play uses it to tell the end of a turn from a cut (contract v3 §4.1).
             */
            val turnSeconds: Int? = null,
            /** [SystemClock.elapsedRealtime] when that time runs out; null with [turnSeconds]. */
            val turnEndsAtMs: Long? = null,
        ) : UIManager() {
            companion object {
                /** A layout shown for [turnSeconds] from now (null: until something replaces it). */
                fun timed(
                    campaign: com.signagex.ai.domain.model.campaign.Campaign,
                    playbackType: String,
                    playbackReason: String,
                    turnSeconds: Int?,
                ) = DisplayMedia(
                    campaign, playbackType, playbackReason, turnSeconds,
                    turnSeconds?.let { SystemClock.elapsedRealtime() + it * 1000L },
                )
            }
        }

        /** Outside the working schedule (Player Configuration → Schedule). */
        data class OffHoursScreen(val state: WorkingHours.State.Closed) : UIManager()
    }

    // SGX-008: Backing property is private — external access only via uiObserver()
    private val _uiManager = MutableLiveData<UIManager>()

    private val appReceiver = AppReceiver()
    @Volatile private var receiversRegistered = false
    private val networkReceiver = NetworkReceiver(this)
    private var durationJob: Job? = null

    /** Time-based Player Configuration: working hours, brightness, volume timeout, reboot, downloads. */
    private val configRuntime by lazy {
        PlayerConfigRuntime(
            context = application,
            scope = viewModelScope,
            onWorkingHoursChanged = ::onWorkingHoursChanged,
            onDownloadWindowOpened = {
                // A held publish (HeldPlaylist) goes first: it re-enters playback like a fresh
                // publish. Otherwise resume the downloads deferred for the current playlist.
                if (!MqttMessageManager(application).releaseHeldPlaylist() && downloadsDeferred) startSignage()
                onDownloadsAllowedAgain()
            },
        )
    }

    /**
     * Non-null while the screen is outside its working schedule. Evaluated directly rather than
     * read from the runtime's last tick, so a player that boots at night never flashes content
     * before the first tick lands.
     */
    private val closedState: WorkingHours.State.Closed?
        get() = WorkingHours.evaluate(PlayerConfig.current.working_schedule) as? WorkingHours.State.Closed

    /** Set when the download policy held back media; cleared when the window opens. */
    @Volatile private var downloadsDeferred = false

    /** Web-app refresh / interactivity prefetch held back by the download policy (S26-S28). */
    @Volatile private var webAppRefreshDeferred = false
    @Volatile private var interactivityPrefetchDeferred = false

    /** paired/action/reason/code of the details last routed, so a settings-only change does not restart playback. */
    private var lastRouting: String? = null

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


    /**
     * True while a Local API trigger set to play on top is on screen over a kiosk campaign: the
     * activity holds the kiosk back until it ends (emergency messages show above the kiosk).
     */
    private val _kioskTriggerOnTop = MutableLiveData(false)
    fun kioskTriggerOnTop(): LiveData<Boolean> = _kioskTriggerOnTop
    @Volatile private var kioskTriggerOnTop = false

    private fun setKioskTriggerOnTop(value: Boolean) {
        if (kioskTriggerOnTop == value) return
        kioskTriggerOnTop = value
        _kioskTriggerOnTop.postValue(value)
    }

    /**
     * A kiosk campaign owns the screen while it shows: a trigger playing full screen ends (it would
     * otherwise sit hidden underneath) and nothing queued follows. Triggers in one region of a
     * campaign end too: the whole screen is the kiosk's.
     */
    private val kioskCoverageListener: (Boolean) -> Unit = { covering ->
        if (covering && playingInteractivityId != null && !kioskTriggerOnTop) {
            Log.i(TAG, "kiosk campaign started: ending trigger $playingInteractivityId")
            interactivityEndJob?.cancel()
            interactivityQueue.clear()
            playingInteractivityId = null
            playingActionIndex = 0
            resumeNormalPlayback()
        }
    }

    init {
        com.signagex.ai.data.kiosk.KioskCoverage.addListener(kioskCoverageListener)
    }

    fun uiObserver(): LiveData<UIManager> {
        return _uiManager
    }

    /** Called by NetworkReceiver when connectivity is lost and there is nothing to play (ConnectivityUi). */
    fun showConnectingScreen() {
        _uiManager.postValue(UIManager.ConnectingScreen)
    }

    /** The full-screen "connecting" page is what the screen shows. */
    fun isShowingConnecting(): Boolean = _uiManager.value is UIManager.ConnectingScreen

    /** Failure lines sent for the last download pass, so a pass repeating them stays quiet. */
    private var lastDownloadFailures: Set<String> = emptySet()

    /**
     * A download pass ended (DownloadFragment): one Device Events line per file still missing,
     * naming it and saying what happens next (contract C5), then playback as before.
     */
    fun onDownloadPassComplete() {
        try {
            val lines = mPlaylist.getCampaignList()
                .flatMap { DownloadHelper.getDownloadableMedia(listOf(it), application) }
                .distinct()
                .map { com.signagex.ai.data.downloader.DownloadFailureLine.campaign(it) }
                .distinct()
                .take(com.signagex.ai.data.downloader.DownloadFailureLine.MAX_LINES)
                .toSet()
            (lines - lastDownloadFailures).forEach { logManager.addLog("player_logs", it, LogLevel.WARNING, "") }
            lastDownloadFailures = lines
        } catch (e: Exception) {
            Log.w(TAG, "download failure lines not built: ${e.message}")
        }
        startSignage()
    }

    /** The CMS stopped this screen (StoppedScreen is what it shows). */
    fun isShowingStopped(): Boolean = _uiManager.value is UIManager.StoppedScreen

    /** When a publish (MQTT_MESSAGE_RECEIVED) last asked to hold the picture; 0 = no request. */
    private var handoverRequestedAt = 0L

    /**
     * One-shot: true when the screen state about to be shown comes from a publish, so the
     * activity holds the last picture over it (ScreenHandoverOverlay). Consumed by the first
     * screen state after the publish, whatever it is; a stale request is ignored.
     */
    fun takeHandoverRequest(): Boolean {
        val at = handoverRequestedAt
        handoverRequestedAt = 0L
        return at > 0L && SystemClock.elapsedRealtime() - at <= ScreenHandover.REQUEST_TTL_MS
    }

    /** Paired: the CMS's record of this screen is stored. */
    fun isPaired(): Boolean = !mPref.getString(PREF_DEVICE_DETAILS).isNullOrEmpty()

    /** A playlist from the CMS is stored, so the screen has content to play offline. */
    fun hasCachedPlaylist(): Boolean = !mPref.getString(PREF_DEVICE_PLAYLIST).isNullOrEmpty()


    override fun onCleared() {
        super.onCleared()
        com.signagex.ai.data.kiosk.KioskCoverage.removeListener(kioskCoverageListener)
        configRuntime.stop()
        cancelDuration()
        cancelInteractivityTimeout()
        interactivityScheduler.cancelAll()

        // SGX-007: Unregister broadcast receivers to prevent memory leaks
        receiversRegistered = false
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
        LocalApiServer.status = {
            org.json.JSONObject()
                .put("visible", closedState == null)
                .put("playing", playingInteractivityId != null || currentPlayingCampaignId != null)
                .put("campaign_id", currentPlayingCampaignId ?: org.json.JSONObject.NULL)
                .put("interactivity_id", playingInteractivityId ?: org.json.JSONObject.NULL)
        }
        startSignage(activity = activity)
        configRuntime.start()
        registerReceiver()
        startService()
        refreshInteractivity()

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
            // A picked place (Player Configuration → Location) wins over the CMS location name.
            locationName = com.signagex.ai.data.restriction.LocationRulePosition
                .name(data.settings?.manual_location, data.data?.locationName),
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
                "Playback paused by SignageX: ${stopReasonText(data.reason)} " +
                    "The screen resumes on its own once this is resolved.",
                LogLevel.WARNING,
                "",
            )
            _uiManager.value = UIManager.StoppedScreen(data.reason, data.player_code)
            return
        }

        lastRouting = routingOf(data)
        applyConfig(data.settings, activity)

        // Branch on `paired`, never on `action` alone: `action_setup_player` comes back both
        // for an unknown device that must show a pairing code AND for a healthy provisioned
        // screen that should just carry on playing — so reading the action first would send a
        // perfectly good screen back to a pairing prompt it does not need.
        if (!data.paired) {
            _uiManager.value = UIManager.ShowParingScreen(data.player_code)
            return
        }

        dropPlaylistOfPreviousPairing(data)

        // Outside working hours nothing plays; the playlist is picked up again when they open.
        closedState?.let { showOffHours(it, force = true); return }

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
                _uiManager.value = UIManager.NoContentScreen
                // Unregister all campaigns from scheduler
                try {
                    campaignScheduler.unregisterAllCampaigns()
                } catch (e: Exception) {
                    Log.e(TAG, "Error unregistering campaigns: ${e.message}", e)
                }
                // An empty publish is applied as soon as nothing plays: acknowledge it.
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
            downloadsDeferred = mediaList.isNotEmpty() && !PlayerConfig.downloadsAllowed(application)
            if (downloadsDeferred) {
                // Connectivity → download schedule / network restriction: keep playing what is
                // already on disk; the runtime calls startSignage() when the window opens.
                Log.i(TAG, "downloads deferred by policy (${mediaList.size} file(s)) — playing cached content")
                logManager.addLog("player_logs", "Downloads deferred by download schedule or network restriction", LogLevel.INFO, "")
                displayNextCampaign()
            } else if (mediaList.isEmpty()) {
                displayNextCampaign()
                if (fromBroadCast) verifyWebAppUpdates(campaigns)
                // C19: every file is on disk and the schedule is live, so the publish is applied:
                // `content_synced` ok for each push waiting on this pass. A download pass ends
                // here too (DownloadFragment calls back into startSignage). A publish HELD by the
                // download policy is not among them (ContentSyncAck.holdPending).
                ContentSyncAck.applied(application)
            } else {
                Log.d(TAG, "mediaList: $mediaList")
                _uiManager.postValue(UIManager.DownloadingScreen(mediaList))
            }
        }
    }

    /**
     * Clears a cached playlist that was received for a different pairing (another player code or
     * CMS player record), e.g. a screen moved to a new organisation that has published nothing
     * yet. Without this the screen kept looping the previous organisation's campaigns. The cache
     * of the current pairing — including while offline — is never touched. See PlaylistOwner.
     */
    private fun dropPlaylistOfPreviousPairing(data: PlayerModel) {
        val current = PlaylistOwner.of(data.player_code, data.data?.id)
        val stored = mPref.getString(PlaylistOwner.PREF_PLAYLIST_OWNER)
        if (PlaylistOwner.belongsElsewhere(stored, current)) {
            Log.w(TAG, "cached playlist belongs to [$stored], screen is now [$current] — clearing it")
            mPref.putString(PREF_DEVICE_PLAYLIST, "")
            mPlaylist.clearCampaignList()
            currentPlayingCampaignId = null
            try {
                campaignScheduler.unregisterAllCampaigns()
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering campaigns of the previous pairing: ${e.message}", e)
            }
            logManager.addLog(
                "player_logs",
                "Cleared content cached for a previous pairing",
                LogLevel.WARNING,
                "",
            )
        }
        // Older installs have no stamp yet: adopt the current pairing rather than guess.
        if (stored != current) mPref.putString(PlaylistOwner.PREF_PLAYLIST_OWNER, current)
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
        // Connectivity: new downloads wait for the download window / allowed network. The
        // cached web apps keep playing; the refresh runs when downloads are allowed again.
        if (!PlayerConfig.downloadsAllowed(application)) {
            Log.i(TAG, "verifyWebAppUpdates: ${mediaList.size} web-app refresh(es) wait — downloads not allowed now")
            webAppRefreshDeferred = true
            return
        }
        webAppRefreshDeferred = false

        Log.i(TAG, "verifyWebAppUpdates: silently re-downloading ${mediaList.size} web-app(s)")

        // Re-download silently, no DownloadScreen. The cached copy is NOT deleted first: the
        // new one replaces it only once complete, so a failed download (offline, server
        // error) keeps the previous version playing instead of leaving the zone empty.
        viewModelScope.launch {
            try {
                com.signagex.ai.data.downloader.DownloadManagerHelper.enqueueDownloads(
                    application, mediaList, refresh = true,
                ) { completed, total ->
                    Log.d(TAG, "Background webapp download: $completed/$total")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Background webapp download failed: ${e.message}", e)
            }
        }
    }

    private inner class AppReceiver : BroadcastReceiver() {
        override fun onReceive(p0: Context?, p1: Intent?) {
            when (p1?.action) {
                MQTT_MESSAGE_RECEIVED -> {
                    // New content: keep the last picture on screen until it has drawn.
                    handoverRequestedAt = SystemClock.elapsedRealtime()
                    startSignage(true)
                }

                DEVICE_DETAILS_CHANGED -> onDeviceDetailsChanged()

                MqttMessageManager.PLAY_ON_DEMAND -> playOnDemand(
                    p1.getStringExtra(MqttMessageManager.EXTRA_CAMPAIGN_ID).orEmpty(),
                    p1.getIntExtra(MqttMessageManager.EXTRA_REPEAT, 1),
                    p1.getStringExtra(MqttMessageManager.EXTRA_MODE) ?: MODE_PLAY,
                )

                MqttMessageManager.STOP_ON_DEMAND -> stopOnDemand()

                MqttMessageManager.INTERACTIVITY_RECEIVED -> refreshInteractivity()

                MqttMessageManager.REMOTE_KEY_PRESS -> {
                    p1.getStringExtra(MqttMessageManager.EXTRA_KEY)?.let { onKeyPress(it) }
                }

                SignageJsBridge.ACTION_STOP_CAMPAIGN -> stopCurrentCampaignFromWebApp()

                LocalApiServer.ACTION_TRIGGER -> {
                    p1.getStringExtra(LocalApiServer.EXTRA_VALUE)?.let { onLocalApi(it) }
                }

                MqttMessageManager.RUN_INTERACTIVITY -> {
                    p1.getStringExtra(MqttMessageManager.EXTRA_INTERACTIVITY_ID)
                        ?.let { triggerInteractivity(it, SOURCE_ON_DEMAND) }
                }

                MqttMessageManager.SUPPRESS_KEY_TRIGGERS -> {
                    suppressKeyTriggersUntil =
                        SystemClock.elapsedRealtime() + REMOTE_TYPING_SUPPRESSION_MS
                    Log.i(TAG, "remote typing — key triggers muted for ${REMOTE_TYPING_SUPPRESSION_MS}ms")
                }

                MQTT_MESSAGE_RECEIVED_DELETE_PLAYER -> {
                    mPlaylist.clearCampaignList()
                    currentPlayingCampaignId = null
                    cancelInteractivityTimeout()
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

    /**
     * Registers the broadcast receivers once per ViewModel.
     *
     * [startSession] is called from PlayerActivity.onResume, so without this guard every resume
     * added another registration of the same receiver — LocalBroadcastManager happily keeps them
     * all and delivers to each, so one MQTT message turned into N calls to [startSignage] and one
     * remote key press into N activations. The ViewModel outlives the resumes, so the count only
     * ever grew.
     */
    private fun registerReceiver() {
        if (receiversRegistered) return
        receiversRegistered = true

        val intentFilter = IntentFilter()
        intentFilter.addAction(MQTT_MESSAGE_RECEIVED)
        intentFilter.addAction(MQTT_MESSAGE_RECEIVED_DELETE_PLAYER)
        intentFilter.addAction(DEVICE_DETAILS_CHANGED)
        intentFilter.addAction(MqttMessageManager.PLAY_ON_DEMAND)
        intentFilter.addAction(MqttMessageManager.STOP_ON_DEMAND)
        intentFilter.addAction(MqttMessageManager.INTERACTIVITY_RECEIVED)
        intentFilter.addAction(MqttMessageManager.REMOTE_KEY_PRESS)
        intentFilter.addAction(MqttMessageManager.SUPPRESS_KEY_TRIGGERS)
        intentFilter.addAction(MqttMessageManager.RUN_INTERACTIVITY)
        intentFilter.addAction(LocalApiServer.ACTION_TRIGGER)
        intentFilter.addAction(SignageJsBridge.ACTION_STOP_CAMPAIGN)
        getInstance(application).registerReceiver(appReceiver, intentFilter)

        val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
        application.registerReceiver(networkReceiver, filter)
    }

    /**
     * Vendor decoder-leak safety net (see CodecMemoryGuard): free memory checked every 15 s.
     * The restart runs at a campaign change. With one campaign there is none (it plays with no
     * timer), so the leak grew until the player was killed — every 30-40 s on a board showing
     * two 9-zone campaigns. Then the change is made here; it is also made at once when memory is
     * critical, rather than waiting for a long campaign to end.
     */
    private var codecRestartRunning = false
    private val codecMemoryWatch = viewModelScope.launch(Dispatchers.IO) {
        val guard = com.signagex.ai.data.diagnostics.CodecMemoryGuard
        while (isActive) {
            delay(15_000)
            val availableKb = guard.memAvailableKb()
            if (!guard.check(availableKb)) continue
            val noRotation = durationJob?.isActive != true
            val critical = availableKb != null && availableKb < guard.CRITICAL_MEMORY_KB
            if (currentPlayingCampaignId != null && (noRotation || critical)) {
                withContext(Dispatchers.Main) { displayNextCampaign() }
            }
        }
    }

    private fun displayNextCampaign() {
        // SGX-045: Prevent concurrent re-entry from validity listener + duration timer
        if (isDisplayingCampaign) {
            Log.w(TAG, "displayNextCampaign() already in progress, skipping")
            return
        }
        // Interactive content owns the screen until its own timer releases it. The campaign
        // scheduler's validity listener fires on its own cadence and would otherwise rotate a
        // scheduled campaign in on top of a trigger the viewer just activated.
        if (playingInteractivityId != null) {
            Log.i(TAG, "interactivity $playingInteractivityId is on screen — deferring campaign rotation")
            return
        }
        if (closedState != null) {
            Log.i(TAG, "outside working hours — not rotating campaigns")
            return
        }
        if (onDemandCampaignId != null) {
            Log.i(TAG, "on-demand $onDemandCampaignId is on screen — deferring campaign rotation")
            return
        }
        // Low on memory because the vendor decoder service leaked frame buffers: restart it
        // here, between items, then show the next one (a ~1 s pause instead of an OOM kill).
        // Checked now too, so the first campaign after a restart (often an OOM kill, which
        // leaves its decoders' buffers behind in that service) starts with the memory back.
        if (com.signagex.ai.data.diagnostics.CodecMemoryGuard.check()) {
            if (codecRestartRunning) return
            codecRestartRunning = true
            viewModelScope.launch(Dispatchers.IO) {
                val freedMb = com.signagex.ai.data.diagnostics.CodecMemoryGuard.restartIfPending()
                if (freedMb != null) {
                    // Self-healing: local debug log only, not Device Events (contract C9).
                    Log.i(TAG, "Freed $freedMb MB of memory held by the screen's video decoder, so playback " +
                        "stays smooth. Videos on screen may restart for a moment.")
                }
                withContext(Dispatchers.Main) {
                    codecRestartRunning = false
                    displayNextCampaign()
                }
            }
            return
        }
        // Queued on-demand content (mode queue / playqueue) waits for a content boundary.
        if (pendingOnDemand.startNextPlayable { id, repeat ->
                val campaign = mPlaylist.getCampaignList().firstOrNull { it.campaign_id == id }
                campaign != null && startOnDemand(campaign, repeat)
            }) return
        // The end of a campaign is the content boundary a queued `enqueue` has been waiting for.
        if (drainInteractivityQueue()) return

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
            // Its time on screen: one campaign alone plays forever (no timer); otherwise it is
            // always timed. A length that was not a whole number set no timer at all, so the
            // screen stayed on this campaign for good; 0 (a campaign saved without a length)
            // switched away at once.
            val turnSeconds = if (mPlaylist.getCampaignList().count { !it.isOnDemand } == 1) null
                else campaignSeconds(scheduledCampaign)

            Log.i(
                TAG,
                "display next campaign !!!! ${scheduledCampaign.zones.size} (ID: ${scheduledCampaign.campaign_id})"
            )
            _uiManager.postValue(
                UIManager.DisplayMedia.timed(
                    scheduledCampaign, "playbackType",
                    com.signagex.ai.data.pop.ContentPlayReport.REASON_SCHEDULED, turnSeconds,
                )
            )
            // Straight to MQTT and only when it changes (never batched by data saving): see PlaybackAnnouncer.
            playbackAnnouncer.playing(scheduledCampaign.campaign_name, scheduledCampaign.campaign_id)
            Log.d(TAG, "campaign size ${mPlaylist.getCampaignList().size}")
            setDuration(turnSeconds ?: Int.MAX_VALUE)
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
            if (!campaign.isOnDemand && isCampaignScheduled(campaign) &&
                (!downloadsDeferred || isFullyDownloaded(campaign))
            ) {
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

    private fun isFullyDownloaded(campaign: Campaign): Boolean =
        DownloadHelper.getDownloadableMedia(listOf(campaign), application).isEmpty()

    private fun isCampaignPaused(): Boolean? {
        val currentCampaign = mPlaylist.getCurrentCampaign()
        val isPaused = currentCampaign?.is_paused
        Log.d(TAG, "isCampaignPaused: $isPaused")
        return isPaused
    }


    /** The stop reason (PLAYER_STOP_REASON_CONTRACT) in plain words for the CMS events tab. */
    private fun stopReasonText(reason: String?): String = when (reason?.trim()?.lowercase()) {
        "licence_removed", "license_removed" -> "this screen's licence was removed."
        "org_expired" -> "the account's subscription has expired."
        "demo_expired" -> "the account's free trial has ended."
        "org_inactive" -> "the account is suspended."
        "org_suspended" -> "the provider account needs attention."
        null, "" -> "no reason was given."
        else -> "reason \"$reason\"."
    }

    /** How long a campaign stays on screen: its length in whole seconds, 30 when missing or 0. */
    private fun campaignSeconds(campaign: com.signagex.ai.domain.model.campaign.Campaign?): Int =
        campaign?.campaign_settings?.duration?.trim()?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 1 }
            ?.let { kotlin.math.round(it).toInt() }
            ?: DEFAULT_CAMPAIGN_SECONDS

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


    // ====================================================================== on demand

    /** The on-demand campaign holding the screen, if any. */
    @Volatile private var onDemandCampaignId: String? = null
    private var onDemandJob: Job? = null
    /** Waiting on-demand plays: (campaign id, repeat). */
    private val pendingOnDemand = ConcurrentLinkedQueue<Pair<String, Int>>()

    /**
     * Plays content published "On demand" (OnSign's "How to play it → Play On-Demand"): it is
     * never in the rotation, only here. [repeat] full plays, or with 0 until stopped or midnight.
     * [mode]: `play` interrupts and clears the queue, `queue` waits for the current item to end,
     * `playqueue` interrupts only normal loop playback and queues behind anything triggered.
     */
    fun playOnDemand(campaignId: String, repeat: Int, mode: String) {
        if (com.signagex.ai.data.kiosk.KioskCoverage.covering) {
            // It would play hidden under the kiosk: say so instead.
            logManager.addLog(
                "player_logs",
                "On-demand $campaignId not played: a kiosk campaign is showing on this screen",
                LogLevel.WARNING,
                "",
            )
            return
        }
        if (closedState != null) {
            Log.i(TAG, "on-demand $campaignId ignored — outside working hours")
            return
        }
        val campaign = mPlaylist.getCampaignList().firstOrNull { it.campaign_id == campaignId } ?: run {
            Log.w(TAG, "on-demand $campaignId is not published to this player")
            logManager.addLog("player_logs", "On-demand $campaignId skipped: not published to this player", LogLevel.WARNING, "")
            return
        }
        val busy = onDemandCampaignId != null || playingInteractivityId != null
        when (mode.trim().lowercase()) {
            MODE_QUEUE -> {
                pendingOnDemand.add(campaignId to repeat)
                if (!busy) armLoopBoundary()
                return
            }
            MODE_PLAY_QUEUE -> if (busy) { pendingOnDemand.add(campaignId to repeat); return }
            else -> pendingOnDemand.clear()
        }
        startOnDemand(campaign, repeat)
    }

    private fun startOnDemand(campaign: Campaign, repeat: Int): Boolean {
        val campaignId = campaign.campaign_id
        if (DownloadHelper.getDownloadableMedia(listOf(campaign), application).isNotEmpty()) {
            Log.w(TAG, "on-demand $campaignId still downloading — not playing yet")
            return false
        }

        cancelDuration()
        onDemandJob?.cancel()
        onDemandCampaignId = campaignId
        currentPlayingCampaignId = campaignId
        logManager.addLog("player_logs", "On-demand: playing ${campaign.campaign_name} ($campaignId), repeat $repeat", LogLevel.INFO, "")
        val oneRun = campaignSeconds(campaign) * 1000L
        val total = if (repeat <= 0) millisToMidnight() else oneRun * repeat
        _uiManager.postValue(
            UIManager.DisplayMedia.timed(
                campaign,
                "playbackType",
                com.signagex.ai.data.pop.ContentPlayReport.REASON_ON_DEMAND,
                // Until midnight: as good as always on (5-minute proof-of-play slices).
                turnSeconds = if (repeat <= 0) null else (total / 1000L).toInt(),
            )
        )
        onDemandJob = viewModelScope.launch {
            delay(total)
            finishOnDemand()
        }
        return true
    }

    /**
     * A single loop campaign plays forever with no timer (setDuration's MAX_VALUE), so a queued
     * on-demand play never reached a boundary. Give it one: the end of one run of that campaign.
     */
    private fun armLoopBoundary() {
        if (durationJob?.isActive == true) return // the loop already rotates; the queue drains there
        val onScreen = mPlaylist.getCampaignList().firstOrNull { it.campaign_id == currentPlayingCampaignId }
        val seconds = campaignSeconds(onScreen)
        durationJob = viewModelScope.launch {
            delay(seconds * 1000L)
            displayNextCampaign()
        }
    }

    fun stopOnDemand() {
        if (onDemandCampaignId == null && pendingOnDemand.isEmpty()) return
        pendingOnDemand.clear()
        finishOnDemand()
    }

    private fun finishOnDemand() {
        onDemandJob?.cancel()
        onDemandJob = null
        onDemandCampaignId = null
        currentPlayingCampaignId = null
        Handler(Looper.getMainLooper()).post { displayNextCampaign() }
    }

    private fun millisToMidnight(): Long {
        val now = java.util.Calendar.getInstance()
        val midnight = (now.clone() as java.util.Calendar).apply {
            add(java.util.Calendar.DAY_OF_YEAR, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        return (midnight.timeInMillis - now.timeInMillis).coerceAtLeast(1_000L)
    }

    // ====================================================================== configuration

    private fun routingOf(data: PlayerModel): String =
        listOf(data.paired, data.action.orEmpty(), data.reason.orEmpty(), data.player_code).joinToString("|")

    /**
     * Applies Player Configuration. Device-level settings (volume, brightness, rotation, touch
     * feedback) are skipped on Fire TV, which does not let apps change them; everything the app
     * itself controls — schedule, logo, transitions, video and web view modes, downloads — is
     * honoured everywhere.
     */
    private fun applyConfig(settings: Setting?, activity: android.app.Activity? = null) {
        PlayerConfig.update(application, settings)
        if (settings != null && !Utils.isFireTVDevice(application)) {
            PlayerSettings.applySettings(settings, activity)
            settings.screen_rotation?.takeIf { it.isNotBlank() }?.let {
                _uiManager.value = UIManager.ApplyRotation(it)
            }
        }
        configRuntime.onSettingsChanged()
        settings?.let { reportConfiguration(it) }
    }

    /** Serialises the reports, so a later one never overtakes an earlier one. */
    private val configReportLock = kotlinx.coroutines.sync.Mutex()

    /** The last report had a `pending` result (off-hours content waits for downloads). */
    @Volatile private var configReportPending = false

    /** The off-hours content URL whose failed download was last logged to the CMS. */
    @Volatile private var offHoursFailureLogged: String? = null

    /**
     * `settings_applied` for settings this screen has just applied (S29). Only applying can
     * tell some results: whether the device brightness could be written, and whether the
     * off-hours content is on disk — it is fetched now (when downloads are allowed), so a
     * closed screen can show it offline and the CMS hears "pending" or "failed" instead of a
     * blind "applied".
     */
    private fun reportConfiguration(settings: Setting) {
        if ((settings.configuration_revision ?: 0) <= 0) return
        val publish = PlayerConfig.onApplied ?: return
        viewModelScope.launch(Dispatchers.IO) {
            configReportLock.withLock {
                try {
                    val facts = com.signagex.ai.data.settings.ConfigurationReport.Facts(
                        systemBrightness = runCatching { PlayerSettings.canWriteSystemSettings() }.getOrDefault(false),
                    )
                    val schedule = settings.working_schedule
                    if (!com.signagex.ai.data.settings.ConfigurationReport.usesOffHoursContent(schedule)) {
                        configReportPending = false
                        publish(settings, facts)
                        return@withLock
                    }
                    val content = schedule?.off_hours?.content
                    val allowed = PlayerConfig.downloadsAllowed(application)
                    val hasUrl = !content?.url.isNullOrBlank()
                    val cached = com.signagex.ai.data.settings.OffHoursMedia.cachedFile(application, content) != null
                    if (hasUrl && !cached && allowed) {
                        publish(
                            settings,
                            facts.copy(
                                offHoursContent = com.signagex.ai.data.settings.ConfigurationReport.Outcome(
                                    "pending", "Downloading the off-hours content.",
                                ),
                            ),
                        )
                    }
                    val onDisk = cached || (hasUrl &&
                        com.signagex.ai.data.settings.OffHoursMedia.localFile(application, content, allowed) != null)
                    val outcome = com.signagex.ai.data.settings.ConfigurationReport
                        .offHoursContentResult(schedule, onDisk, allowed)
                    // Once per failing item, not on every publish that re-applies the settings.
                    if (outcome.status == "failed" && hasUrl) {
                        if (offHoursFailureLogged != content?.url) {
                            offHoursFailureLogged = content?.url
                            logManager.addLog("player_logs", outcome.message, LogLevel.WARNING, "")
                        }
                    } else {
                        offHoursFailureLogged = null
                    }
                    configReportPending = outcome.status == "pending"
                    publish(settings, facts.copy(offHoursContent = outcome))
                } catch (e: Exception) {
                    Log.e(TAG, "settings report failed: ${e.message}", e)
                }
            }
        }
    }

    /**
     * Downloads are allowed again (download window, network, data saving off): what waited for
     * them runs now. Only NEW downloads ever waited; cached content kept playing.
     */
    private fun onDownloadsAllowedAgain() {
        if (webAppRefreshDeferred) verifyWebAppUpdates(mPlaylist.getCampaignList())
        if (interactivityPrefetchDeferred) prefetchInteractivityMedia()
        // The closed screen is black because its content could not be fetched: show it now.
        shownOffHours?.let { state ->
            if (state.mode == WorkingHours.Mode.CONTENT &&
                com.signagex.ai.data.settings.OffHoursMedia.cachedFile(application, state.content) == null
            ) showOffHours(state, force = true)
        }
        if (configReportPending) reportConfiguration(PlayerConfig.current)
        if (com.signagex.ai.data.settings.AppUpdater.waitingForDownloads) {
            viewModelScope.launch(Dispatchers.IO) {
                com.signagex.ai.data.settings.AppUpdater.checkAndInstall(application)
            }
        }
    }

    /**
     * New device details. A settings-only change is applied in place: re-running
     * [startSignage] would restart the playlist from its first item for, say, a volume tweak.
     */
    private fun onDeviceDetailsChanged() {
        val details = mPref.getString(PREF_DEVICE_DETAILS)
        val data = try {
            Gson().fromJson(details, PlayerModel::class.java)
        } catch (e: Exception) {
            null
        } ?: return startSignage(true)

        if (routingOf(data) != lastRouting) {
            startSignage(true)
            return
        }
        Log.i(TAG, "settings changed — applying without restarting playback")
        // Read before applyConfig, which posts ApplyRotation over the current screen state.
        val wasNoContent = _uiManager.value is UIManager.NoContentScreen
        restrictionEngine.mergePlayerIdentity(
            tags = data.data?.tags,
            name = data.data?.name ?: data.player_name,
            os = data.data?.osversion ?: data.platform,
            // A picked place (Player Configuration → Location) wins over the CMS location name.
            locationName = com.signagex.ai.data.restriction.LocationRulePosition
                .name(data.settings?.manual_location, data.data?.locationName),
        )
        applyConfig(data.settings)
        // The no-content screen reads the logo and "hide helpful messages" when it is created.
        if (wasNoContent) _uiManager.value = UIManager.NoContentScreen
    }

    /** The off-hours screen last put up; not read from _uiManager, which ApplyRotation overwrites. */
    private var shownOffHours: WorkingHours.State.Closed? = null

    /**
     * [force] re-shows an identical screen: startSignage() may have replaced it (pairing, a
     * resume). The tick and settings changes pass false, so a looping off-hours video is not
     * restarted every time settings arrive.
     */
    private fun showOffHours(state: WorkingHours.State.Closed, force: Boolean = false) {
        if (!force && shownOffHours == state) return
        shownOffHours = state
        _uiManager.value = UIManager.OffHoursScreen(state)
    }

    private fun onWorkingHoursChanged(state: WorkingHours.State) {
        when (state) {
            is WorkingHours.State.Closed -> {
                logManager.addLog("player_logs", "Outside working hours — ${state.mode.wire}", LogLevel.INFO, "")
                stopCurrentCampaignGracefully()
                showOffHours(state)
                if (state.mode == WorkingHours.Mode.DISPLAY_OFF) DisplayPower.sleep(viewModelScope)
                else DisplayPower.wake(viewModelScope)
            }
            WorkingHours.State.Open -> {
                shownOffHours = null
                logManager.addLog("player_logs", "Working hours started — resuming playback", LogLevel.INFO, "")
                DisplayPower.wake(viewModelScope)
                startSignage()
            }
        }
    }

    // ====================================================================== interactivity

    /**
     * Clock-driven activations (`specific_time`, `every-hour`) and the `interactivity_timeout`
     * idle window. Built lazily so it is not constructed for a player that has no payload.
     */
    private val interactivityScheduler by lazy {
        // Clock-driven activations pass the same restriction gate as every other source: an
        // hourly trigger restricted to 09:00-17:00 used to fire at night.
        InteractivityScheduler(interactivityStore) { item, source ->
            if (interactivityStore.isAllowedNow(item, currentPlayerTags())) activate(item, source)
            else Log.i(TAG, "'${item.name}' skipped ($source): restrictions not met")
        }
    }

    /** Which action of the playing item is on screen; actions run in order. */
    private var playingActionIndex = 0

    /** Set while interactive content is on the glass, so normal playback knows to stand down. */
    @Volatile private var playingInteractivityId: String? = null
    private var interactivityEndJob: Job? = null

    /**
     * Set while the CMS is injecting remote text, so the key events that injection produces are
     * not read as triggers. See MqttMessageManager.handleSendText.
     */
    @Volatile private var suppressKeyTriggersUntil = 0L

    /** Guards against a web app calling stopCurrentCampaign() in a loop. */
    @Volatile private var lastWebAppStopAt = 0L

    /** Items activated while something else was playing, drained when the screen frees up. */
    private val interactivityQueue = ConcurrentLinkedQueue<String>()

    /**
     * A key press from the remote or a keyboard. Returns true when it activated something, so the
     * activity can stop the event from travelling further.
     */
    fun onKeyPress(key: String): Boolean {
        if (closedState != null) return false
        if (SystemClock.elapsedRealtime() < suppressKeyTriggersUntil) {
            Log.d(TAG, "ignoring key '$key' — remote typing in progress")
            return false
        }

        noteInteraction()
        val matches = interactivityStore.matchKeyPress(key, currentPlayerTags())
        if (matches.isEmpty()) return false
        matches.forEach { match ->
            Log.i(TAG, "key '$key' activated '${match.name}' (${match.id})")
            activate(match, SOURCE_KEY_PRESS)
        }
        return true
    }

    /**
     * A Local API call (`POST /trigger/{value}` on the player, see LocalApiServer): activates
     * every item whose Local API value it contains. Returns how many it activated.
     */
    fun onLocalApi(value: String): Int {
        if (closedState != null) return 0
        val matches = interactivityStore.matchLocalApi(value, currentPlayerTags())
        matches.forEach { match ->
            Log.i(TAG, "local API '$value' activated '${match.name}' (${match.id})")
            activate(match, SOURCE_LOCAL_API)
        }
        if (matches.isEmpty()) Log.i(TAG, "local API '$value' matched no interactivity")
        return matches.size
    }

    /**
     * A touch or key press happened. Restarts the `interactivity_timeout` window, so the
     * timeout item runs only once nobody has interacted for its number of seconds (OnSign's
     * "reset the experience for the next visitor").
     */
    private fun noteInteraction() {
        if (interactivityStore.idleTimeoutItem() == null) return
        interactivityScheduler.armIdleTimeout {
            val item = interactivityStore.idleTimeoutItem() ?: return@armIdleTimeout
            if (interactivityStore.isAllowedNow(item, currentPlayerTags())) activate(item, SOURCE_TIMEOUT)
        }
    }

    /**
     * A touch at screen coordinates. Returns true when it landed inside a configured control
     * region, so the activity can swallow the gesture instead of letting it reach content.
     */
    fun onTouch(touchX: Float, touchY: Float, screenWidth: Int, screenHeight: Int): Boolean {
        if (closedState != null) return false
        noteInteraction()
        val matches = interactivityStore
            .matchTouch(touchX, touchY, screenWidth, screenHeight, currentPlayerTags())
        if (matches.isEmpty()) return false
        matches.forEach { match ->
            Log.i(TAG, "touch ($touchX,$touchY) activated '${match.name}' (${match.id})")
            activate(match, SOURCE_TOUCH)
        }
        return true
    }

    /**
     * Activates an item by id — the entry point for the CMS "Run now" (`run_interactivity`).
     *
     * Runs once, now. Nothing is stored: the CMS message is fire-and-forget and is not replayed,
     * so a trigger that cannot run at the moment it arrives is reported and dropped rather than
     * held for later. Both outcomes go to the player log so "Sent" can be reconciled with what
     * the screen actually did.
     */
    fun triggerInteractivity(interactivityId: String, source: String = SOURCE_ON_DEMAND) {
        val item = interactivityStore.byId(interactivityId) ?: run {
            Log.w(TAG, "no interactivity with id '$interactivityId' in the cached payload")
            logManager.addLog(
                "player_logs",
                "Skipped $source trigger $interactivityId: not in this player's interactivity list",
                LogLevel.WARNING,
                "",
            )
            return
        }
        if (!interactivityStore.isAllowedNow(item, currentPlayerTags())) {
            Log.i(TAG, "'${item.name}' is gated off right now — ignoring $source")
            logManager.addLog(
                "player_logs",
                "Skipped $source trigger '${item.name}' ($interactivityId): restrictions not met",
                LogLevel.WARNING,
                "",
            )
            return
        }
        activate(item, source)
    }

    private fun activate(item: Interactivity, source: String) {
        // Outside working hours the screen is closed ("Stops playback"): no trigger plays over
        // it, whatever started it — a specific time, every hour, the idle timeout, Run now.
        // Someone asked explicitly (Run now, Local API): say why nothing happened.
        if (closedState != null) {
            Log.i(TAG, "'${item.name}' via $source not played: outside working hours")
            if (source == SOURCE_ON_DEMAND || source == SOURCE_LOCAL_API) {
                logManager.addLog(
                    "player_logs",
                    "Trigger '${item.name ?: item.id}' not played: the screen is outside its working hours",
                    LogLevel.WARNING,
                    "",
                )
            }
            return
        }
        // A kiosk campaign owns the screen while it shows: no trigger plays (taps and keys on the
        // kiosk belong to the kiosk), except a Local API trigger set to play on top, which shows
        // above it. Someone asked explicitly (Run now, Local API): say why nothing happened;
        // touches, keys and timers stay silent (a kiosk session is full of taps).
        if (com.signagex.ai.data.kiosk.KioskCoverage.covering && !(source == SOURCE_LOCAL_API && item.playOnTop)) {
            if (source == SOURCE_ON_DEMAND || source == SOURCE_LOCAL_API) {
                logManager.addLog(
                    "player_logs",
                    "Trigger '${item.name ?: item.id}' not played: a kiosk campaign is showing on this screen",
                    LogLevel.WARNING,
                    "",
                )
            }
            return
        }
        val trigger = interactivityStore.primaryTrigger(item) ?: run {
            Log.w(TAG, "'${item.name}' has no trigger")
            return
        }

        logManager.addLog(
            "player_logs",
            "Interactivity '${item.name}' activated by $source (${trigger.triggerType})",
            LogLevel.INFO,
            "",
        )

        // The payload uses lowercase snake_case trigger types. The previous build compared against
        // "Play" / "Enqueue" / "Stop", so nothing ever matched and every activation fell through
        // to the unknown branch.
        when (trigger.triggerType?.trim()?.lowercase()) {
            TRIGGER_PLAY -> playInteractivity(item, trigger, source, actionIndex = 0)
            TRIGGER_STOP -> stopInteractivity(item)
            // `enqueue` waits for a content boundary even when the screen is free;
            // `enqueue_and_play` takes the screen straight away if nothing else holds it.
            TRIGGER_ENQUEUE -> enqueueInteractivity(item, playIfIdle = false, source = source)
            TRIGGER_ENQUEUE_AND_PLAY -> enqueueInteractivity(item, playIfIdle = true, source = source)
            else -> Log.w(TAG, "unknown trigger_type '${trigger.triggerType}' on '${item.name}'")
        }
    }

    private fun playInteractivity(
        item: Interactivity,
        trigger: Trigger,
        source: String,
        actionIndex: Int = 0,
    ) {
        // Also reached from the queue and from an item's next action: never over a closed screen.
        if (closedState != null) return
        val content = InteractivityCampaignMapper.toCampaign(item, trigger) ?: return
        // "Target region": inside one region of the campaign on screen, else full screen.
        val onScreen = mPlaylist.getCampaignList().firstOrNull { it.campaign_id == currentPlayingCampaignId }
        val campaign = onScreen
            // Gson can leave "non-null" fields null on the host; copy() then throws. Full screen instead.
            ?.let { runCatching { InteractivityCampaignMapper.intoRegion(it, content, trigger.namedRegion) }.getOrNull() }
            ?: content.also {
                if (!trigger.namedRegion.isNullOrBlank()) {
                    Log.i(TAG, "'${item.name}': region '${trigger.namedRegion}' not on screen, playing full screen")
                }
            }

        val missing = DownloadHelper.getDownloadableMedia(listOf(campaign), application)
        if (missing.isNotEmpty()) {
            // An activation is a live gesture: covering the screen with a progress bar is worse
            // than doing nothing. Media is prefetched when the payload arrives, so this only
            // happens if that prefetch has not finished yet — kick it again and drop the trigger.
            Log.w(TAG, "'${item.name}' missing ${missing.size} file(s) — prefetching, not playing")
            prefetchInteractivityMedia()
            return
        }

        // Normal playback must not rotate to the next campaign underneath us.
        cancelDuration()
        interactivityEndJob?.cancel()
        // The idle window keeps running: it counts from the last touch / key press, which is
        // usually what started this content. Cancelling it here meant the timeout never fired.

        playingInteractivityId = item.id
        playingActionIndex = actionIndex
        if (com.signagex.ai.data.kiosk.KioskCoverage.covering && item.playOnTop && source == SOURCE_LOCAL_API) {
            Log.i(TAG, "'${item.name}' plays on top of the kiosk campaign")
            setKioskTriggerOnTop(true)
        }
        val seconds = InteractivityCampaignMapper.displayDurationSeconds(content.zones, trigger)
        _uiManager.postValue(
            UIManager.DisplayMedia.timed(
                campaign,
                InteractivityCampaignMapper.PLAYBACK_TYPE,
                playbackReasonFor(source),
                turnSeconds = seconds,
            )
        )

        interactivityEndJob = viewModelScope.launch {
            delay(seconds * 1000L)
            onInteractivityFinished(item.id, source)
        }
    }

    /**
     * Why it played, for proof-of-play reports: CMS "Run now" is on_demand, the Local API and
     * web apps are api, a person touching or pressing a key is interactivity, and clock-driven
     * activations (specific time, idle timeout) are trigger.
     */
    private fun playbackReasonFor(source: String): String = when (source) {
        SOURCE_ON_DEMAND -> com.signagex.ai.data.pop.ContentPlayReport.REASON_ON_DEMAND
        SOURCE_LOCAL_API -> com.signagex.ai.data.pop.ContentPlayReport.REASON_API
        SOURCE_KEY_PRESS, SOURCE_TOUCH, SOURCE_QUEUE -> com.signagex.ai.data.pop.ContentPlayReport.REASON_INTERACTIVITY
        else -> com.signagex.ai.data.pop.ContentPlayReport.REASON_TRIGGER
    }

    private fun onInteractivityFinished(interactivityId: String, source: String = SOURCE_QUEUE) {
        if (playingInteractivityId != interactivityId) return

        // An item's actions run one after another ("play A, then B"); a `stop` action ends the
        // chain. Only the first action used to run, whatever the CMS showed.
        val item = interactivityStore.byId(interactivityId)
        val next = item?.triggers.orEmpty().getOrNull(playingActionIndex + 1)
        if (item != null && next != null) {
            if (next.triggerType?.trim()?.lowercase() == TRIGGER_STOP) {
                stopInteractivity(item)
            } else {
                playInteractivity(item, next, source, playingActionIndex + 1)
            }
            return
        }

        playingInteractivityId = null
        setKioskTriggerOnTop(false)
        playingActionIndex = 0
        if (drainInteractivityQueue()) return
        // Back to the loop. The interactivity_timeout window is armed by the last touch or key
        // press (noteInteraction), not by the end of triggered content.
        resumeNormalPlayback()
    }

    private fun stopInteractivity(item: Interactivity) {
        Log.i(TAG, "stop trigger from '${item.name}'")
        interactivityEndJob?.cancel()
        interactivityScheduler.cancelIdleTimeout()
        interactivityQueue.clear()
        playingInteractivityId = null
        setKioskTriggerOnTop(false)
        resumeNormalPlayback()
    }

    private fun enqueueInteractivity(item: Interactivity, playIfIdle: Boolean, source: String) {
        if (playIfIdle && playingInteractivityId == null) {
            interactivityStore.primaryTrigger(item)?.let { playInteractivity(item, it, source) }
            return
        }
        interactivityQueue.add(item.id)
        Log.i(
            TAG,
            "queued '${item.name}' (${interactivityQueue.size} waiting, " +
                "playing=$playingInteractivityId)"
        )
    }

    /**
     * Plays the next queued interactivity, if any. Returns true when it took the screen.
     *
     * Called at every content boundary — the end of an interactivity and the end of a campaign —
     * because a plain `enqueue` must wait for one. Draining only when an interactivity finished
     * would strand anything queued while the normal playlist was running.
     */
    private fun drainInteractivityQueue(): Boolean {
        if (playingInteractivityId != null) return false
        val next = interactivityQueue.poll() ?: return false
        Log.i(TAG, "draining interactivity queue -> $next")
        // Play it outright: going back through activate() re-queued an `enqueue` item forever.
        val item = interactivityStore.byId(next) ?: return drainInteractivityQueue()
        val trigger = interactivityStore.primaryTrigger(item) ?: return drainInteractivityQueue()
        playInteractivity(item, trigger, SOURCE_QUEUE, actionIndex = 0)
        return playingInteractivityId != null
    }

    /**
     * A web app asking to end the content it is playing in (`signage.stopCurrentCampaign()`).
     *
     * Advisory. The page says "I am done"; the player decides what that means — finish the
     * interactivity it is part of, or move the playlist on — so a page can never take the screen
     * off air, only hand it back.
     */
    fun stopCurrentCampaignFromWebApp() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWebAppStopAt < WEB_APP_STOP_DEBOUNCE_MS) {
            Log.w(TAG, "ignoring repeated stopCurrentCampaign() within ${WEB_APP_STOP_DEBOUNCE_MS}ms")
            return
        }
        lastWebAppStopAt = now

        Handler(Looper.getMainLooper()).post {
            val interactivity = playingInteractivityId
            if (interactivity != null) {
                // Reuses the normal end-of-interactivity path, so a queued item still gets its
                // turn and `interactivity_timeout` is still honoured.
                Log.i(TAG, "web app ended interactivity $interactivity early")
                logManager.addLog(
                    "player_logs",
                    "Web app ended interactivity $interactivity early (stopCurrentCampaign)",
                    LogLevel.INFO,
                    "",
                )
                interactivityEndJob?.cancel()
                onInteractivityFinished(interactivity)
            } else {
                Log.i(TAG, "web app ended campaign $currentPlayingCampaignId early")
                logManager.addLog(
                    "player_logs",
                    "Web app ended campaign ${currentPlayingCampaignId ?: "?"} early (stopCurrentCampaign)",
                    LogLevel.INFO,
                    "",
                )
                cancelDuration()
                displayNextCampaign()
            }
        }
    }

    /**
     * Returns the screen to its scheduled playlist.
     *
     * Deliberately NOT a [startSignage] call: that re-reads the cached payload, re-registers every
     * campaign with the scheduler and re-runs the download sweep, all to show content the player
     * already holds. Resuming the rotation is enough, and it keeps the interruption short.
     */
    private fun resumeNormalPlayback() {
        if (mPlaylist.getCampaignList().isEmpty()) {
            startSignage()
            return
        }
        Handler(Looper.getMainLooper()).post { displayNextCampaign() }
    }

    private fun cancelDuration() {
        durationJob?.cancel()
    }

    /**
     * Ends whatever interactivity is on screen. Clock-driven activations stay armed: a campaign
     * becoming invalid used to cancel every specific-time and hourly trigger until the next
     * payload or a restart.
     */
    private fun cancelInteractivityTimeout() {
        interactivityEndJob?.cancel()
        interactivityEndJob = null
        interactivityQueue.clear()
        playingInteractivityId = null
        setKioskTriggerOnTop(false)
        playingActionIndex = 0
        interactivityScheduler.cancelIdleTimeout()
    }

    /**
     * Re-reads the payload and re-arms everything that depends on it. Called at session start and
     * whenever MQTT delivers a new one.
     */
    private fun refreshInteractivity() {
        interactivityStore.invalidate()
        val items = interactivityStore.all()
        if (items.isEmpty()) {
            interactivityScheduler.cancelAll()
            return
        }
        Log.i(TAG, "interactivity: ${items.size} item(s) configured")
        interactivityScheduler.reschedule()
        prefetchInteractivityMedia()
    }

    /**
     * Downloads interactivity media ahead of any trigger.
     *
     * Interactive content has to appear the instant somebody touches the screen, so it cannot wait
     * on a download at activation time — and the activation path has no progress UI to show while
     * it would.
     */
    private fun prefetchInteractivityMedia() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Connectivity: new downloads wait until they are allowed (onDownloadsAllowedAgain).
                if (!PlayerConfig.downloadsAllowed(application)) {
                    interactivityPrefetchDeferred = true
                    Log.i(TAG, "interactivity prefetch waits — downloads not allowed now")
                    return@launch
                }
                interactivityPrefetchDeferred = false
                val campaigns = interactivityStore.all().mapNotNull { item ->
                    interactivityStore.primaryTrigger(item)
                        // A `stop` trigger carries no content by design — mapping it would only
                        // log a warning about zones it was never meant to have.
                        ?.takeIf { !it.content.isNullOrEmpty() }
                        ?.let { InteractivityCampaignMapper.toCampaign(item, it) }
                }
                if (campaigns.isEmpty()) return@launch

                val missing = DownloadHelper.getDownloadableMedia(campaigns, application)
                if (missing.isEmpty()) return@launch

                Log.i(TAG, "prefetching ${missing.size} interactivity file(s)")
                DownloadManagerHelper.enqueueDownloads(application, missing) { completed, total ->
                    Log.d(TAG, "interactivity prefetch: $completed/$total")
                }
            } catch (e: Exception) {
                Log.e(TAG, "interactivity prefetch failed: ${e.message}", e)
            }
        }
    }

    private fun currentPlayerTags(): List<String>? =
        mPlaylist.getCampaignList().flatMap { it.player_tags.orEmpty() }.distinct()
            .takeIf { it.isNotEmpty() }
}
