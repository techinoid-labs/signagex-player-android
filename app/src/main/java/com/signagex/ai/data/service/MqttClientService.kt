package com.signagex.ai.data.service

import com.signagex.ai.data.settings.AppUpdater
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat.Builder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.signagex.ai.PlayerInformation
import com.signagex.ai.R
import com.signagex.ai.ResourceUsageCollector
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.mqtt.MqttMessageManager
import com.signagex.ai.data.pop.ProofScreenshotManager
import com.signagex.ai.data.projection.MediaProjectionApi
import com.signagex.ai.data.receiver.AccountRemovedBroadcaster
import com.signagex.ai.data.receiver.AccountRemovedBroadcaster.AccountReceiver
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.screencapture.ScreenCaptureManager
import com.signagex.ai.data.state.ContentSyncAck
import com.signagex.ai.data.state.PlayerStateStore
import com.signagex.ai.domain.PlayerModel
import com.signagex.ai.ui.player.PlayerViewModel.Companion.MQTT_MESSAGE_RECEIVED
import com.signagex.ai.ui.player.PlayerViewModel.Companion.MQTT_MESSAGE_RECEIVED_DELETE_PLAYER
import com.signagex.ai.utils.LogEntry
import com.signagex.ai.utils.LogQueueManager
import com.signagex.ai.utils.Utils
import com.signagex.ai.utils.Utils.isInternetAvailable
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import org.eclipse.paho.client.mqttv3.MqttException
import org.json.JSONObject
import retrofit2.Response
import javax.inject.Inject

@AndroidEntryPoint
class MqttClientService @Inject constructor() : Service(), AccountReceiver,
    MediaProjectionApi.IScreenCapture {
    private val TAG = "MqttClientService"
    private lateinit var playerInformation: PlayerInformation

    @Inject
    lateinit var mqttClientHelper: MqttClientHelper

    @Inject
    lateinit var mPref: SharedPrefsHelper

    @Inject
    lateinit var appSdkController: com.signagex.ai.data.appsdk.AppSdkController

    @Inject
    lateinit var pluginRunner: com.signagex.ai.data.appsdk.PluginRunner

    @Inject
    lateinit var kioskManager: com.signagex.ai.data.kiosk.KioskCampaignManager

    @Inject
    lateinit var logManager: LogQueueManager

    @Inject
    lateinit var proofScreenshotManager: ProofScreenshotManager

    @Inject
    lateinit var nowPlayingReporter: com.signagex.ai.data.nowplaying.NowPlayingReporter

    @Inject
    lateinit var playbackAnnouncer: com.signagex.ai.data.nowplaying.PlaybackAnnouncer

    private var logSendingJob: Job? = null

    private var resourceUsageCollector: ResourceUsageCollector? = null

    private lateinit var screenCaptureManager: ScreenCaptureManager
    private lateinit var mqttMessageManager: MqttMessageManager
    private lateinit var playerStateStore: PlayerStateStore
    private var playerStateReceiver: BroadcastReceiver? = null
    private var contentAppliedReceiver: BroadcastReceiver? = null

    private var mediaProjectionApi: MediaProjectionApi? = null

    private var result_code: Int = -1
    private lateinit var data: Intent

    // SGX-FTV: the consent token handed over by PlayerActivity can build exactly ONE
    // MediaProjection. Once used (or once the projection has been stopped) a fresh token
    // has to be requested before remote view can start again.
    private var projectionTokenUsed = false
    private var remoteViewJob: Job? = null

    private val messagePublisher = MutableSharedFlow<Pair<Bitmap, Long>>(
        replay = 0, // Similar to PublishSubject with no replay
        extraBufferCapacity = 1, // Buffer size to allow the latest value to be emitted immediately
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )


    private val CHANNEL_ID = "ForegroundServiceChannel"

    companion object {
        /** A retained reboot this soon after start is a replay, not a new request. */
        private const val RETAINED_REBOOT_GRACE_MS = 5 * 60_000L

        /**
         * How often the `online` status is repeated while connected: ~30 s, so the backend counts
         * this screen as a fast beater and notices a silent one within 3 minutes (713acf20).
         */
        private const val PRESENCE_BEAT_MS = com.signagex.ai.data.mqtt.PresenceStatus.BEAT_MS

        /** Data savings mode: how often queued logs are uploaded. */
        private const val DATA_SAVING_LOG_INTERVAL_MS = 15 * 60_000L

        /** When the recovery watchdog last restarted the player (wall clock, kept across restarts). */
        private const val RECOVERY_PREFS = "mqtt_client"
        private const val KEY_RECOVERY_RESTART_AT = "recovery_restart_at"
        /** First auto-update check, once the session has settled. */
        private const val APP_UPDATE_FIRST_CHECK_MS = 2 * 60_000L
        private const val APP_UPDATE_INTERVAL_MS = 6 * 60 * 60_000L
        private const val AUTO_UPDATE_ON_CHECK_DELAY_MS = 30_000L

        // SGX-010: Replace deprecated ActivityManager.getRunningServices() with a simple AtomicBoolean flag
        private val running = java.util.concurrent.atomic.AtomicBoolean(false)

        var mediaProjectionApiPermissions = false

        /**
         * SGX-FTV: LocalBroadcast asking PlayerActivity for a fresh MediaProjection
         * consent token. A Service cannot call startActivityForResult() itself, and the
         * token is single-use, so every start_remote_view without a usable token goes
         * through the activity.
         */
        const val ACTION_REQUEST_PROJECTION = "com.signagex.ai.action.REQUEST_PROJECTION"

        /**
         * SGX-057: how often the player re-asks `POST player/connection`.
         *
         * The backend treats this poll as the entire stop/resume mechanism — there is no push
         * on restore — so this interval IS the recovery latency a screen has after an admin
         * restores its licence. One minute keeps that human-scale without being heavier than
         * the telemetry the player already publishes over MQTT on a similar cadence. It is a
         * single constant on purpose: the backend team may ask for a different cadence.
         */
        private const val CONNECTION_POLL_INTERVAL_MS = 60_000L

        /** Ceiling for the failure backoff, so a long outage still retries every minute. */
        private const val CONNECTION_POLL_MAX_BACKOFF_MS = 40_000L

        fun isRunning(): Boolean = running.get()

        fun isAccessibilityServiceEnabled(
            context: Context,
        ): Boolean {
            val expected = ComponentName(context.packageName, GestureDispatchService::class.java.name)

            // Primary check: read the persisted Settings.Secure list. This is the
            // source of truth and stays reliable on custom AOSP / OEM ROMs (e.g. the
            // RK3588 players) where getEnabledAccessibilityServiceList() can return a
            // stale or empty list right after the user toggles the service on.
            val enabledSetting = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
            if (!enabledSetting.isNullOrEmpty()) {
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledSetting)
                for (entry in splitter) {
                    // unflattenFromString expands the short ".Class" form to a fully
                    // qualified name, so both storage formats are matched correctly.
                    val component = ComponentName.unflattenFromString(entry)
                    if (component != null &&
                        component.packageName == expected.packageName &&
                        component.className == expected.className
                    ) {
                        return true
                    }
                }
            }

            // Fallback: AccessibilityManager query, for the rare ROM where the
            // Settings.Secure value is unavailable.
            val am = context.getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
            val enabledServices =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            for (enabledService in enabledServices) {
                val enabledServiceInfo = enabledService.resolveInfo.serviceInfo
                if (enabledServiceInfo.packageName == expected.packageName &&
                    enabledServiceInfo.name == expected.className
                ) {
                    return true
                }
            }
            return false
        }
    }

    private val asyncScope = CoroutineScope(IO + Job())

    /** SGX-057: the `player/connection` poll loop. Cancelled in onDestroy. */
    private var connectionPollJob: Job? = null

    /**
     * The player code the MQTT session was built for. Guards against a second
     * MqttAndroidClient: the poll sees the same code on every tick, and connecting again
     * would leave two clients subscribed to one topic, each handling every message.
     */
    @Volatile
    private var mqttSessionCode: String? = null

    /** Last [behaviourSignature] acted on. Null until the first response arrives. */
    @Volatile
    private var lastBehaviourSignature: String? = null


    override fun onCreate() {
        super.onCreate()
        running.set(true)
        startForegroundService()

        mqttMessageManager = MqttMessageManager(this).also { manager ->
            manager.log = { line -> logManager.addLog("player_logs", line, com.signagex.ai.utils.LogLevel.INFO, "") }
            manager.syncAck = { ack -> publishSyncAck(ack) }
        }
        playerInformation = PlayerInformation(this)
        com.signagex.ai.data.settings.PlayerConfig.onUpdate = ::reportConfiguration
        com.signagex.ai.data.settings.PlayerConfig.onApplied = ::publishConfigurationResult
        // Trigger and Interactivity → Local API (127.0.0.1:5544); see LocalApiServer.
        com.signagex.ai.data.interactivity.LocalApiServer.attributes =
            object : com.signagex.ai.data.interactivity.LocalApiServer.Attributes {
                override fun all() = appSdkController.attributeValues()
                override fun set(changes: Map<String, Any?>) {
                    // Store writes and app pushes belong on the main thread, like app calls.
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        appSdkController.applyExternalAttributes(changes, source = "local_api")
                    }
                }
            }
        com.signagex.ai.data.interactivity.LocalApiServer.start(this)
        resourceUsageCollector = ResourceUsageCollector(this)
        playerStateStore = PlayerStateStore(this)

        screenCaptureManager = ScreenCaptureManager(this)
        // Proof-of-play screenshot timer survives reboots until its `until`.
        proofScreenshotManager.restoreSchedule()
        // Player plugins: `player_attribute` restrictions read this screen's attributes, and
        // the last plugin list starts again now (MQTT re-delivers it once connected).
        com.signagex.ai.data.restriction.RestrictionEngine.attributeSource = { appSdkController.attributeValues() }
        // A place picked in Player Configuration → Location replaces the device's own (S01).
        com.signagex.ai.data.restriction.RestrictionEngine.locationSource = {
            com.signagex.ai.data.restriction.LocationRulePosition.coordinates(
                com.signagex.ai.data.settings.PlayerConfig.current.manual_location,
            ) { appSdkController.currentCoordinates() }
        }
        pluginRunner.restore()
        // Kiosk campaigns: the cached schedule runs now, before MQTT reconnects.
        kioskManager.restore()
        registerPlayerStateReceiver()
        registerContentAppliedReceiver()
        createSession()
    }

    /**
     * SGX-050: publishes `player_state` when the content timestamps change.
     *
     * PlayerStateStore fires a LocalBroadcast rather than publishing directly — the writers
     * are a Fragment and the MQTT message parser, neither of which has a connected client or
     * the player topic. This service has both, so all state publishing funnels through here.
     */
    private fun registerPlayerStateReceiver() {
        playerStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                publishPlayerState()
            }
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(
            playerStateReceiver!!,
            IntentFilter(PlayerStateStore.ACTION_PLAYER_STATE_CHANGED),
        )
    }

    /** Publishes `content_synced` for every push the finished playback pass applied. */
    private fun registerContentAppliedReceiver() {
        contentAppliedReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val error = intent?.getStringExtra(ContentSyncAck.EXTRA_ERROR)
                ContentSyncAck.drain(error).forEach { publishSyncAck(it) }
            }
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(
            contentAppliedReceiver!!,
            IntentFilter(ContentSyncAck.ACTION_CONTENT_APPLIED),
        )
    }

    // Never retained: the CMS keeps its playback message retained on this same topic, and a
    // retained acknowledgement would replace it, leaving the screen nothing to play after its
    // next reconnect.
    private fun publishSyncAck(ack: JSONObject) {
        val topic = mPref.getString(PREF_DEVICE_CODE)
        if (topic.isNullOrEmpty()) return
        Log.i(TAG, "content_synced: $ack")
        mqttClientHelper.publish(topic, ack.toString(), retained = false)
    }

    private fun publishPlayerState() {
        val topic = mPref.getString(PREF_DEVICE_CODE)
        if (topic.isNullOrEmpty()) {
            // Normal during first-boot pairing: the state is already persisted and will ride
            // along in the player_details snapshot once a topic exists.
            Log.i(TAG, "No player topic yet — player_state will follow with player_details")
            return
        }

        // LocalBroadcast delivers on the main thread, and building the payload reads
        // SharedPreferences and does a LocationManager binder call. Neither is slow, but
        // neither belongs on the UI thread of a player rendering video.
        asyncScope.launch {
            try {
                val payload = playerInformation.collectPlayerState().toString()
                Log.i(TAG, "publishPlayerState: $payload")
                mqttClientHelper.publish(topic, payload)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to publish player_state", e)
            }
        }
    }

    val accountReceiver = object : AccountRemovedBroadcaster.AccountReceiver {
        override fun onAccountRemoved() {
            Log.d(TAG, "onAccountRemoved !!!!")
            // Handle account removed
        }
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val topic = mPref.getString(PREF_DEVICE_CODE)
        Log.d(TAG, "Topic is: $topic")

        // SGX-026: Guard against starting timers before the player code is available.
        // The race condition: createSession() is async — if it hasn't returned yet,
        // topic will be "" (empty string default), causing IllegalArgumentException every 5 min.
        // Timers are started in subscribeToPlayerCodeTopic() after session is confirmed.
        if (!topic.isNullOrEmpty()) {
            // SGX-032: Interval is in milliseconds — 10_000 = 10 seconds. Was "10" (10ms), causing
            // the log queue to be polled 100x/sec, draining logs before they could accumulate.
            startLogSendingTimerCoroutine(topic, 30_000L)
            startSendingResourceUsagePeriodically(topic)
        } else {
            Log.w(TAG, "Device code not yet available — periodic tasks will start after session is established")
        }

        intent?.let {
            if (it.hasExtra("data") && it.hasExtra("result_code")) {
                if (!it.hasExtra("just_start")) {
                    Log.d(TAG, "data received")
                    result_code = it.getIntExtra("result_code", -1)
                    data = intent.getParcelableExtra("data")!!
                    projectionTokenUsed = false

                    // SGX-FTV: consent was requested *because* the dashboard asked for
                    // remote view — start streaming as soon as the fresh token lands.
                    if (it.getBooleanExtra("start_remote_view", false)) {
                        Handler(Looper.getMainLooper()).post { startMediaProjection() }
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        remoteControl.close()
        stopRemoteView()
        super.onDestroy()
        running.set(false)
        if (::screenCaptureManager.isInitialized) screenCaptureManager.stop()
        connectionPollJob?.cancel()
        connectionPollJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        try {
            stopLogSendingTimerCoroutine()
            mediaProjectionApi?.stop()
        } catch (e: Exception) {
            Log.i(TAG, "Error stopping log sending timer: ${e.message}", e)
        }
        try {
            resourceUsageCollector?.cleanup()
        } catch (e: Exception) {
            Log.i(TAG, "Error cleaning up resource collector: ${e.message}", e)
        }
        try {
            playerStateReceiver?.let {
                LocalBroadcastManager.getInstance(this).unregisterReceiver(it)
            }
            playerStateReceiver = null
            contentAppliedReceiver?.let {
                LocalBroadcastManager.getInstance(this).unregisterReceiver(it)
            }
            contentAppliedReceiver = null
        } catch (e: Exception) {
            Log.i(TAG, "Error unregistering player state receiver: ${e.message}", e)
        }
    }

    // SGX-015: Remove the recursive self-start that caused MqttClientService to start itself again.
    // Only create the notification channel and call startForeground().
    private fun startForegroundService(capturingScreen: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "SignageX.AI", IMPORTANCE_DEFAULT
            ).apply {
                description = "Notification channel for SignageX"
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }

        val notification = Builder(this, CHANNEL_ID).setContentTitle("SignageX Service")
            .setContentText("SignageX is running in the foreground").setSmallIcon(R.drawable.logo)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            val baseType = if (Build.VERSION.SDK_INT >= 34)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            val projectionType = if (capturingScreen)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            startForeground(1, notification, baseType or projectionType)
        } else {
            startForeground(1, notification)
        }
    }

    /** When we last opened an MQTT connection ourselves; see [com.signagex.ai.data.mqtt.MqttLossLog]. */
    private var ownConnectStartedAt = 0L
    private val connectionLossDeduper = com.signagex.ai.data.mqtt.MqttLossLog.Deduper()

    private fun createMqttConnection(topic: String) {
        ownConnectStartedAt = android.os.SystemClock.elapsedRealtime()
        startMqttRecoveryWatchdog()
        mqttClientHelper.connect(onConnected = {
            Log.i(TAG, "mqtt connection build successfully.")
            logManager.addLog("player_logs", "MQTT connected to broker", com.signagex.ai.utils.LogLevel.INFO, "")
            subscribeToPlayerCodeTopic(topic)
            // After every (re)connect: what is playing, once more (contract C2).
            playbackAnnouncer.reannounce()
            asyncScope.launch { remoteControl.announce() }
            asyncScope.launch(IO) { com.signagex.ai.data.diagnostics.IncidentReporter.flush(topic, mqttClientHelper) }
        }, onConnectionLost = { cause ->
            Log.i(TAG, "Connection lost: $cause")
            val throwable = cause as? Throwable
            val now = android.os.SystemClock.elapsedRealtime()
            val message = com.signagex.ai.data.mqtt.MqttLossLog.message(throwable)
            if (connectionLossDeduper.shouldLog(message, now)) {
                val level = com.signagex.ai.data.mqtt.MqttLossLog.level(
                    throwable,
                    msSinceOwnConnect = if (ownConnectStartedAt > 0) now - ownConnectStartedAt else null,
                )
                logManager.addLog("player_logs", message, level, "")
            }
        }, onMessageReceived = { topic_, message ->
            if (topic_ == "$topic/remote/v2/command") {
                try { remoteControl.receive(JSONObject(message), false) } catch (_: Exception) {}
            } else if (topic_ == "$topic/plugins") {
                try {
                    val json = JSONObject(message)
                    if (json.optString("action") == com.signagex.ai.data.appsdk.PluginRunner.ACTION_PUBLISH) {
                        pluginRunner.onPublish(json)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Unreadable player plugin list", e)
                }
            } else if (topic_ == "$topic/kiosk") {
                // Kiosk campaigns: the whole lineup for this screen, retained (KioskCampaignManager).
                kioskManager.handleMessage(message)
            } else if (topic_ == "$topic/attrs") {
                try {
                    val json = JSONObject(message)
                    if (json.optString("action") == "update_player_attributes") appSdkController.applyCmsAttributes(json)
                } catch (e: Exception) {
                    Log.e(TAG, "Unreadable player attributes from the CMS", e)
                }
            } else parseMessage(message)
        }, topic)
    }

    private fun parseMessage(message: String) {
        try {
            val jsonObject = JSONObject(message)
            val action = jsonObject.optString("action")
            if (action == "android_ota_v1") {
                val code = mPref.getString(PREF_DEVICE_CODE) ?: return
                asyncScope.launch(IO) {
                    AppUpdater.receive(applicationContext, jsonObject, code, deviceIdentity) {
                        publishPlayerInformation(code)
                    }
                }
                return
            }
            // All remote input/capture now requires a signed, expiring v2 session.
            if (action.lowercase() in setOf("start_remote_view", "stop_remote_view", "high_res", "low_res", "click", "scroll", "long_press", "send_text", "press_back", "press_home", "screen_rotate", "remote_v2", "image", "remote_ack", "remote_summary")) return
            // Our own acknowledgement, handed back because we subscribe to this topic.
            if (action == ContentSyncAck.ACTION) return
            // The CMS opened the Playing Loop: say what is on screen right now.
            if (action == com.signagex.ai.data.nowplaying.NowPlaying.ACTION_REQUEST) {
                nowPlayingReporter.republish()
                return
            }
            if (action == ContentSyncAck.PUBLISH_CAMPAIGN) ContentSyncAck.expect(jsonObject)
            // The CMS's answer to a pairing: stop announcing at once, not at the next poll.
            if (action == "action_setup_player" && jsonObject.optBoolean("paired", false)) {
                onPairingState(paired = true, action = action)
            }
            if (jsonObject.has("action")) handleInstantActions(jsonObject)
            mqttMessageManager.parse(message)
            if (action in ContentSyncAck.ACK_ON_RECEIPT) {
                publishSyncAck(ContentSyncAck.build(jsonObject))
            }
        } catch (e: Exception) {
            Log.e(TAG, "parseMessage: ", e)
        }
    }

    private fun handleInstantActions(jsonObject: JSONObject) {
        val actionType = mqttMessageManager.handleActions(jsonObject)

        when (actionType) {
            is MqttMessageManager.MqttInstantAction.NoActionRequired -> {}
            is MqttMessageManager.MqttInstantAction.RemoteViewQuality -> {
                screenCaptureManager.mode = actionType.mode
                Log.i(TAG, "Remote view mode: ${actionType.mode} (max edge ${actionType.mode.maxEdge}, JPEG ${actionType.mode.jpegQuality})")
            }
            is MqttMessageManager.MqttInstantAction.StartRemoteView -> startRemoveView()
            is MqttMessageManager.MqttInstantAction.StopRemoteView -> stopRemoteView()
            is MqttMessageManager.MqttInstantAction.DeletePlayer -> deletePlayer(actionType.retained)
            is MqttMessageManager.MqttInstantAction.Reboot -> rebootFromCms(actionType.retained)
            is MqttMessageManager.MqttInstantAction.SendLogs -> uploadDiagnosticLog()
            is MqttMessageManager.MqttInstantAction.CaptureProofScreenshot ->
                proofScreenshotManager.captureOnRequest(actionType.requestId, actionType.campaignId)
            is MqttMessageManager.MqttInstantAction.ProofScreenshotSchedule ->
                proofScreenshotManager.applySchedule(
                    actionType.intervalMinutes, actionType.until, actionType.campaignId,
                )
        }
    }

    private val deviceIdentity by lazy { com.signagex.ai.data.remote.RemoteCrypto(this) }
    private val remoteControl by lazy {
        com.signagex.ai.data.remote.RemoteControl(this, mqttClientHelper, deviceIdentity,
            { mPref.getString(PREF_DEVICE_CODE) }) { enabled, high ->
            screenCaptureManager.mode = if (high) com.signagex.ai.data.screencapture.RemoteViewMode.HIGH else com.signagex.ai.data.screencapture.RemoteViewMode.LOW
            if (enabled) startRemoveView() else stopRemoteView()
        }
    }

    private var rootCaptureFailed = false
    private var remoteViewRequested = false

    private fun stopRemoteView() {
        remoteViewRequested = false
        screenCaptureManager.stop()
        remoteViewJob?.cancel()
        remoteViewJob = null
        mediaProjectionApi?.stop()
        mediaProjectionApi = null
        projectionTokenUsed = true
        mediaProjectionApiPermissions = false
    }

    private fun subscribeToPlayerCodeTopic(topic: String) {
        mPref.putString(PREF_DEVICE_CODE, topic)
        mqttClientHelper.subscribe(topic, onSuccess = {
            // SGX-050: refresh the IP-derived location fallback off the publish path. The
            // lookup is a blocking HTTP call, and a stale-but-cached fix already went out
            // with the snapshot below; a fresh one is published as player_state when it
            // differs from what the CMS last saw.
            refreshLocationFallback(topic)
            publishPlayerInformation(topic)
            kioskManager.start(topic)
            // SGX-026: Start periodic tasks HERE — only after we have a confirmed valid player code.
            // This is the guaranteed post-session-creation point, avoiding the race with onStartCommand().
            startLogSendingTimerCoroutine(topic, 10_000L)
            startSendingResourceUsagePeriodically(topic)
            startContentSyncLoop(topic)
            startPresenceBeat()
            startAppUpdateLoop()
        }, onFailed = {
            Log.d(TAG, "Failed to subscribe to topic: $topic")
        })
    }

    /**
     * SGX-050: resolves the IP-based location fallback in the background.
     *
     * Only publishes when the resolver actually produced a fix — on a device with a real
     * GPS/network fix, or with the lookup disabled, this is a no-op and the snapshot's
     * location stands.
     */
    private fun refreshLocationFallback(topic: String) {
        asyncScope.launch {
            try {
                val fix = playerInformation.refreshIpGeolocation() ?: return@launch
                Log.i(TAG, "Location fallback refreshed (${fix.source})")
                val state = playerInformation.collectPlayerState()
                // Only when the position changed, and only while connected (contract C11): a
                // reconnect with the same cached fix used to send it again every time.
                val position = com.signagex.ai.data.state.PositionReport.position(state)
                if (!com.signagex.ai.data.state.PositionReport.shouldReport(mqttClientHelper.isConnected(), position, lastReportedPosition)) {
                    Log.d(TAG, "position unchanged or not connected; player_state not sent")
                    return@launch
                }
                mqttClientHelper.publish(topic, state.toString())
                lastReportedPosition = position
            } catch (e: Exception) {
                Log.e(TAG, "Failed to refresh location fallback", e)
            }
        }
    }

    /** The position last sent as `player_state` by [refreshLocationFallback] (this process). */
    @Volatile private var lastReportedPosition: Pair<Double, Double>? = null

    /** Cached: `su` takes seconds on some boxes, and root does not come and go. */
    private val rooted by lazy { com.signagex.ai.data.ShellExecutor.run("id") }
    private var lastReportedRevision = 0
    private var lastReportText: String? = null
    private val reportLock = Any()

    /** Last seen value of "Automatically apply available app updates". */
    private var autoUpdateOn: Boolean? = null

    private fun reportConfiguration(setting: com.signagex.ai.domain.Setting) {
        // Switching auto-update ON checks for a newer release now (30 s later), instead of
        // waiting up to six hours for the periodic check — so the switch visibly does something.
        val updatesOn = setting.apply_app_updates == true
        if (updatesOn && autoUpdateOn == false) {
            asyncScope.launch {
                delay(AUTO_UPDATE_ON_CHECK_DELAY_MS)
                com.signagex.ai.data.settings.AppUpdater.checkAndInstall(applicationContext)
            }
        }
        autoUpdateOn = updatesOn
    }

    /**
     * `settings_applied` for a configuration revision the player screen has applied, so Player
     * Configuration can show "Settings applied" or what this screen could not do (see
     * ConfigurationReport). Sent again for the same revision only when a result changed (the
     * off-hours content finished downloading). Fire-and-forget, never retained.
     */
    private fun publishConfigurationResult(
        setting: com.signagex.ai.domain.Setting,
        facts: com.signagex.ai.data.settings.ConfigurationReport.Facts,
    ) {
        val revision = setting.configuration_revision?.takeIf { it > 0 } ?: return
        asyncScope.launch(IO) {
            val topic = mPref.getString(PREF_DEVICE_CODE).orEmpty()
            if (topic.isEmpty() || !mqttClientHelper.isConnected()) return@launch
            val message = com.signagex.ai.data.settings.ConfigurationReport
                .applied(setting, Utils.isFireTVDevice(application), rooted, facts) ?: return@launch
            val text = message.toString()
            synchronized(reportLock) {
                if (revision < lastReportedRevision) return@launch
                if (revision == lastReportedRevision && text == lastReportText) return@launch
                lastReportedRevision = revision
                lastReportText = text
            }
            mqttClientHelper.publish(topic, text, retained = false)
            Log.i(TAG, "settings_applied: revision $revision")
        }
    }

    private fun publishPlayerInformation(topic: String) {
        val playerInfoJson = playerInformation.collectPlayerInformation()
        try {
            playerInfoJson.put(
                "capabilities",
                com.signagex.ai.data.settings.ConfigurationReport.capabilities(Utils.isFireTVDevice(application), rooted).put("android_ota", AppUpdater.report(this, topic, rooted, deviceIdentity)),
            )
        } catch (e: Exception) {
            Log.w(TAG, "capabilities not added: ${e.message}")
        }
        Log.i(TAG, "publishPlayerInformation: $playerInfoJson")
        mqttClientHelper.publish(topic, playerInfoJson.toString(), onSuccess = {
            Log.i(TAG, "Successfully published player information to topic: $topic")
        }, onFailed = {
            Log.d(TAG, "Failed to publish player information to topic: $topic")
        })
    }

    /** Try real root capture once, then use the existing Android consent flow on failure. */
    private fun startRemoveView() {
        remoteViewRequested = true
        if (screenCaptureManager.isRunning || (mediaProjectionApi != null && remoteViewJob?.isActive == true)) return
        if (rootCaptureFailed) {
            requestProjectionFallback()
            return
        }
        screenCaptureManager.setOnScreenshotCapturedListener(object : ScreenCaptureManager.IScreenshotListener {
            override fun onCaptured(base64: String, capturedAt: Long) {
                remoteControl.frame(base64, capturedAt)
            }
        })
        screenCaptureManager.start(1000) { reason ->
            withContext(Dispatchers.Main) {
                rootCaptureFailed = true
                Log.w(TAG, "Remote view: $reason; falling back to MediaProjection")
                logManager.addLog("player_logs", "Remote view: $reason; requesting Android screen capture",
                    com.signagex.ai.utils.LogLevel.WARNING, "")
                requestProjectionFallback()
            }
        }
    }

    private fun requestProjectionFallback() {
        if (!remoteViewRequested) return
        if (::data.isInitialized && result_code == Activity.RESULT_OK && !projectionTokenUsed) {
            startMediaProjection()
        } else {
                // First run, or the previous projection was stopped: no usable token left.
                if (!Utils.isProjectMediaPreGranted(this@MqttClientService) &&
                    !isAccessibilityServiceEnabled(this@MqttClientService)
                ) {
                    // Nothing on this device can confirm the consent dialog for us. Ask
                    // anyway (someone with the TV remote can press "Start now" once, which
                    // also sets the app-op for good) but tell the CMS what is happening —
                    // PlayerActivity dismisses the dialog if nobody acts.
                    logManager.addLog(
                        "player_logs",
                        "Remote view: screen-capture consent needs confirmation on the player " +
                                "screen (press Start now on the TV), or provision the device over " +
                                "ADB: pm grant $packageName android.permission.WRITE_SECURE_SETTINGS",
                        com.signagex.ai.utils.LogLevel.WARNING,
                        "",
                    )
                }
                Log.i(TAG, "remote view: requesting a fresh screen-capture token")
                LocalBroadcastManager.getInstance(this@MqttClientService)
                    .sendBroadcast(Intent(ACTION_REQUEST_PROJECTION))
        }
    }

    private fun startMediaProjection() {
        if (!remoteViewRequested) return
        if (!::data.isInitialized || result_code != Activity.RESULT_OK) {
            Log.w(TAG, "startMediaProjection: no screen-capture token available")
            return
        }

        try {
            screenCaptureManager.stop()
            // Never stack two projections (or two collectors) on top of each other.
            remoteViewJob?.cancel()
            remoteViewJob = null
            mediaProjectionApi?.stop()

            // Android 14+ requires the projection type only after user consent.
            startForegroundService(capturingScreen = true)
            mediaProjectionApi = MediaProjectionApi(this, data, result_code)
            mediaProjectionApi?.setOnStoppedListener {
                asyncScope.launch(Dispatchers.Main) {
                    remoteViewJob?.cancel(); remoteViewJob = null
                    mediaProjectionApi = null; projectionTokenUsed = true
                    mediaProjectionApiPermissions = false
                    remoteControl.stop("capture_permission_revoked")
                }
            }
            mediaProjectionApi?.setNewScreenListener(this)
            mediaProjectionApi?.start()

            projectionTokenUsed = true
            mediaProjectionApiPermissions = true
            Log.i(TAG, "remote view: media projection started")
        } catch (e: Throwable) {
            Log.e(TAG, "startMediaProjection failed", e)
            mediaProjectionApi = null
            mediaProjectionApiPermissions = false
            projectionTokenUsed = true
            return
        }

        remoteViewJob = asyncScope.launch {
            getBitmapFlow().collect { (bitmap, capturedAt) ->
                Log.i(TAG, "bitmap received --- $bitmap")
                try {
                    screenCaptureManager.convertBitmapToBase64(bitmap)?.let { image ->
                        remoteControl.frame(image, capturedAt, rootCapture = false)
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    private fun getBitmapFlow(): Flow<Pair<Bitmap, Long>> {
        // A fresh capture every two seconds also proves unchanged content is alive.
        // Avoid retaining a full-resolution comparison bitmap for the entire session.
        return messagePublisher.sample(2000).flowOn(IO)
    }


    private fun clearAppCache() {
        try {
            val dir = application.cacheDir
            dir?.deleteRecursively()
            Log.d(TAG, "App cache cleared")
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }


    /** When this service started, to tell a replayed (retained) reboot from a fresh one. */
    private val serviceStartedAt = android.os.SystemClock.elapsedRealtime()

    /**
     * CMS "Reboot Player" (`action_reboot`). Logs first, like the Linux player, then reboots
     * through root; without root the device cannot reboot, so the player app restarts instead
     * and says so (it used to do nothing at all, silently).
     *
     * The command is retained on the broker, so it is delivered again when the player comes
     * back. A retained copy that arrives soon after start is the reboot just carried out, or
     * one sent while the screen was off; acting on it would reboot in a loop.
     */
    private fun rebootFromCms(retained: Boolean) {
        val topic = mPref.getString(PREF_DEVICE_CODE) ?: return
        if (retained && android.os.SystemClock.elapsedRealtime() - serviceStartedAt < RETAINED_REBOOT_GRACE_MS) {
            Log.i(TAG, "ignoring the broker's retained reboot right after start")
            return
        }
        asyncScope.launch {
            publishPlayerLog(topic, "Action Reboot", com.signagex.ai.utils.LogLevel.INFO)
            delay(1_500)
            if (com.signagex.ai.data.PlayerSettings.rebootPlayer()) return@launch
            publishPlayerLog(
                topic,
                "Reboot: this device has no root access, restarting the player app instead",
                com.signagex.ai.utils.LogLevel.WARNING,
            )
            delay(1_500)
            com.signagex.ai.data.settings.PlayerConfigRuntime.restartApp(application)
        }
    }

    /** CMS "Request debug log" (`action_send_logs`): upload the log, then say how it went. */
    private fun uploadDiagnosticLog() {
        val topic = mPref.getString(PREF_DEVICE_CODE) ?: return
        asyncScope.launch {
            val mac = runCatching {
                JSONObject(mPref.getString(PREF_DEVICE_DETAILS).orEmpty())
                    .optJSONObject("data")?.optString("macAddress")
            }.getOrNull().orEmpty()
            val result = com.signagex.ai.data.diagnostics.DiagnosticLogUploader.upload(topic, mac)
            if (result.ok) {
                publishPlayerLog(topic, "Diagnostic log uploaded", com.signagex.ai.utils.LogLevel.INFO)
            } else {
                publishPlayerLog(topic, "Diagnostic upload failed: ${result.message}", com.signagex.ai.utils.LogLevel.ERROR)
            }
        }
    }

    /** One `player_logs` line, published now rather than queued. */
    private fun publishPlayerLog(topic: String, message: String, level: com.signagex.ai.utils.LogLevel) {
        sendLogToMqtt(
            topic,
            com.signagex.ai.utils.LogEntry(
                action = "player_logs",
                log = message,
                name = "Player ${android.os.Build.MODEL}",
                type = level,
                date_time = logManager.getCurrentDateTime(),
                sender = "android",
            ),
        )
    }

    private fun deletePlayer(retained: Boolean = false) {
        // The CMS leaves action_delete retained, so every re-subscribe replays it; applying it
        // reconnects, which replayed it again (about every 2.5 s while unpaired). Applied once
        // until the screen is paired again; a live delete always applies (PairingAnnounce).
        val deletedSincePaired = mPref.getBoolean(com.signagex.ai.data.mqtt.PairingAnnounce.PREF_DELETED_SINCE_PAIRED, false)
        if (!com.signagex.ai.data.mqtt.PairingAnnounce.applyDelete(retained, deletedSincePaired)) {
            Log.i(TAG, "ignoring the broker's retained delete: already removed, not paired since")
            return
        }
        remoteControl.stop("unpaired")
        val topic = mPref.getString(PREF_DEVICE_CODE) ?: return
        mPref.putBoolean(com.signagex.ai.data.mqtt.PairingAnnounce.PREF_DELETED_SINCE_PAIRED, true)
        mPref.putString(PREF_DEVICE_PLAYLIST, "")
        mPref.putString(com.signagex.ai.data.state.HeldPlaylist.PREF_HELD_PLAYLIST, "")
        mPref.putString(com.signagex.ai.data.state.PlaylistOwner.PREF_PLAYLIST_OWNER, "")
        // The old owner's triggers, plugins and attributes go too: a transfer re-pairs this
        // screen as a new player in another organisation, and its Local API / key / timed
        // triggers and plugin readings must not carry over (the Linux player clears them too).
        mPref.putString(SharedPrefsHelper.PREF_DEVICE_INTERACTIVITY, "")
        LocalBroadcastManager.getInstance(application)
            .sendBroadcast(android.content.Intent(com.signagex.ai.data.mqtt.MqttMessageManager.INTERACTIVITY_RECEIVED))
        runCatching { pluginRunner.clearAll() }.onFailure { Log.e(TAG, "clearing plugins failed", it) }
        runCatching { appSdkController.clearAttributes() }.onFailure { Log.e(TAG, "clearing attributes failed", it) }
        // SGX-050: the content timestamps describe a playlist this player no longer has;
        // keeping them would make a freshly re-paired player look already synced.
        playerStateStore.clear()

        sendBroadCastDeletePlayer()

        mqttClientHelper.unsubscribe(topic, onSuccess = {
            mqttClientHelper.disconnect(onDisconnected = {
                Log.i(TAG, "client disconnected successfully")
                // The MQTT session and the last-seen response belong to the player that was
                // just deleted. Clearing them lets the restarted poll rebuild both instead of
                // deciding nothing changed and skipping the re-registration.
                mqttSessionCode = null
                lastBehaviourSignature = null
                createSession()
            }, onFailed = {
                Log.i(TAG, "failed to disconnect client")
            })
        }, onFailed = {
            Log.i(TAG, "failed to unsubscribe")
        })
    }

    private var resourceUsageJob: Job? = null
    private var contentSyncJob: Job? = null
    private var appUpdateJob: Job? = null

    /**
     * Connectivity → "Content update interval": every N minutes ask the backend to re-send
     * this screen's playback (`request_playback`). MQTT pushes stay realtime; this only repairs
     * a push the screen missed. The re-send is marked `resend: true`, and MqttMessageManager
     * ignores it when the playlist is unchanged, so playback is not restarted.
     */
    private var presenceJob: Job? = null

    /** True while the last word from the backend was "not paired, show the code". */
    @Volatile private var awaitingPairing = false
    private var pairingAnnounceJob: Job? = null

    /**
     * Keeps `player_details` coming while the screen waits to be paired (see [com.signagex.ai.data.mqtt.PairingAnnounce]).
     * It goes out once on subscribe and is not retained, so without this a code typed into the
     * CMS later than ~15 s after the screen connected found nothing to pair with. Paired again:
     * the "removed" marker is cleared, so a later delete is applied.
     */
    private fun onPairingState(paired: Boolean, action: String?) {
        val removedMarker = com.signagex.ai.data.mqtt.PairingAnnounce.PREF_DELETED_SINCE_PAIRED
        if (paired && mPref.getBoolean(removedMarker, false)) mPref.putBoolean(removedMarker, false)
        awaitingPairing = com.signagex.ai.data.mqtt.PairingAnnounce.awaitingPairing(paired, action)
        if (!awaitingPairing) {
            pairingAnnounceJob?.cancel()
            pairingAnnounceJob = null
            return
        }
        if (pairingAnnounceJob?.isActive == true) return
        pairingAnnounceJob = asyncScope.launch(IO) {
            while (isActive && awaitingPairing) {
                delay(com.signagex.ai.data.mqtt.PairingAnnounce.INTERVAL_MS)
                if (!awaitingPairing) break
                val topic = mPref.getString(PREF_DEVICE_CODE)
                if (topic.isNullOrBlank() || !mqttClientHelper.isConnected()) continue
                try {
                    publishPlayerInformation(topic)
                } catch (e: Exception) {
                    Log.w(TAG, "pairing announce failed: ${e.message}")
                }
            }
        }
    }

    /**
     * Repeats the retained `online` status while connected, as the Linux player does. It was
     * sent once per connection, so a CMS that missed that one message (it was restarting, or
     * the write failed) showed the screen offline for as long as the connection lasted. The
     * topic is read each time: a re-pair changes it.
     */
    private fun startPresenceBeat() {
        if (presenceJob?.isActive == true) return
        presenceJob = asyncScope.launch {
            while (isActive) {
                delay(PRESENCE_BEAT_MS)
                val topic = mPref.getString(PREF_DEVICE_CODE)
                if (topic.isNullOrBlank() || !mqttClientHelper.isConnected()) continue
                try {
                    mqttClientHelper.publish("$topic/player_status", mqttClientHelper.onlineStatus())
                } catch (e: Exception) {
                    Log.w(TAG, "presence beat failed: ${e.message}")
                }
            }
        }
    }

    private var recoveryJob: Job? = null

    /**
     * The presence watchdog's last resort (MqttRecoveryPolicy, contract C1): every 30 s while MQTT
     * is down, stop waiting for a connect attempt stuck for 3 min, and restart the player app once
     * MQTT has been down 5 min while the backend still answers over HTTPS, at most once per 30 min
     * (kept across restarts). Never while a customer is in a kiosk session. Lines go to the local
     * log only (Request debug log), not to Device Events.
     */
    private fun startMqttRecoveryWatchdog() {
        if (recoveryJob?.isActive == true) return
        recoveryJob = asyncScope.launch {
            var downSince: Long? = null
            while (isActive) {
                delay(com.signagex.ai.data.mqtt.MqttRecoveryPolicy.TICK_MS)
                // Unpaired or deleted on purpose: nothing to recover.
                if (mqttSessionCode == null || mqttClientHelper.isConnected()) {
                    downSince = null
                    continue
                }
                val now = android.os.SystemClock.elapsedRealtime()
                val since = downSince ?: now.also { downSince = it }
                if (com.signagex.ai.data.mqtt.MqttRecoveryPolicy.connectIsStuck(now, mqttClientHelper.connectingSince())) {
                    Log.w(TAG, "recovery watchdog: MQTT connect stuck for 3 min; no longer waiting for it")
                    mqttClientHelper.restartStuckConnect()
                }
                val prefs = getSharedPreferences(RECOVERY_PREFS, MODE_PRIVATE)
                val wallNow = System.currentTimeMillis()
                val sinceLast = prefs.getLong(KEY_RECOVERY_RESTART_AT, 0L).takeIf { it > 0L }?.let { wallNow - it }
                if (!com.signagex.ai.data.mqtt.MqttRecoveryPolicy.restartDue(now - since, sinceLast)) continue
                if (kioskManager.pageState == com.signagex.ai.data.kiosk.KioskPageState.SESSION) {
                    Log.i(TAG, "recovery watchdog: restart due, waiting for the kiosk session to end")
                    continue
                }
                val reachable = serverAnswers()
                if (!com.signagex.ai.data.mqtt.MqttRecoveryPolicy.shouldRestart(now - since, sinceLast, reachable)) continue
                if (mqttClientHelper.isConnected()) continue
                // commit, not apply: the process is killed right after, and the 30 min gap must hold.
                prefs.edit().putLong(KEY_RECOVERY_RESTART_AT, wallNow).commit()
                Log.w(TAG, "recovery watchdog: MQTT down ${(now - since) / 1000}s while the server answers; restarting the player")
                com.signagex.ai.data.settings.PlayerConfigRuntime.restartApp(application)
            }
        }
    }

    /** Whether the backend answers over HTTPS at all (any HTTP status counts). */
    private fun serverAnswers(): Boolean = try {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .sslSocketFactory(com.signagex.ai.utils.TlsCompat.socketFactory, com.signagex.ai.utils.TlsCompat.trustManager)
            .build()
            .newCall(okhttp3.Request.Builder().url(com.signagex.ai.BuildConfig.BASE_URL).get().build())
            .execute()
            .use { true }
    } catch (e: Exception) {
        Log.i(TAG, "recovery watchdog: server not reachable (${e.message})")
        false
    }

    private fun startContentSyncLoop(topic: String) {
        if (contentSyncJob?.isActive == true) return
        contentSyncJob = asyncScope.launch {
            // Re-read every 30 s rather than sleeping a whole interval, so changing the
            // interval in the CMS takes effect at once instead of after the old one ran out.
            var lastRequestAt = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                delay(30_000L)
                val seconds = com.signagex.ai.data.settings.PlayerConfig.syncIntervalSeconds ?: continue
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastRequestAt < seconds * 1000L || !mqttClientHelper.isConnected()) continue
                lastRequestAt = now
                try {
                    val request = JSONObject().put("action", "request_playback").put("sender", "android")
                    mqttClientHelper.publish(topic, request.toString(), retained = false)
                    Log.i(TAG, "content sync: requested playback (${seconds}s interval)")
                } catch (e: Exception) {
                    Log.w(TAG, "content sync request failed: ${e.message}")
                }
            }
        }
    }

    /** Settings → "Automatically apply available app updates": shortly after start, then every few hours. */
    private fun startAppUpdateLoop() {
        if (appUpdateJob?.isActive == true) return
        appUpdateJob = asyncScope.launch {
            delay(APP_UPDATE_FIRST_CHECK_MS)
            while (isActive) {
                com.signagex.ai.data.settings.AppUpdater.checkAndInstall(applicationContext)
                delay(APP_UPDATE_INTERVAL_MS)
            }
        }
    }

    private fun startLogSendingTimerCoroutine(topic: String, interval: Long = 5000L) {
        // SGX-027: Guard against duplicate timers — cancel existing before starting new.
        if (logSendingJob?.isActive == true) {
            Log.d(TAG, "Log sending timer already running, skipping duplicate start")
            return
        }
        logSendingJob?.cancel()
        logSendingJob = CoroutineScope(IO).launch {
            var lastSentAt = 0L
            while (isActive) {
                // Connectivity → data savings mode: logs go out in one batch every 15 minutes
                // instead of every few seconds (at once when it is turned off). While offline
                // they wait in the queue for the next flush instead of being dropped.
                val now = android.os.SystemClock.elapsedRealtime()
                if (com.signagex.ai.utils.LogFlushPolicy.shouldFlush(
                        connected = mqttClientHelper.isConnected(),
                        dataSaving = com.signagex.ai.data.settings.PlayerConfig.dataSaving,
                        msSinceLastFlush = now - lastSentAt,
                        intervalMs = DATA_SAVING_LOG_INTERVAL_MS,
                    )
                ) {
                    sendPendingLogsToMqtt(topic)
                    lastSentAt = now
                }
                delay(interval)
            }
        }
    }

    private fun stopLogSendingTimerCoroutine() {
        logSendingJob?.cancel()
        logSendingJob = null
    }

    private fun sendPendingLogsToMqtt(topic: String) {
        com.signagex.ai.data.diagnostics.IncidentReporter.flush(topic, mqttClientHelper)
        com.signagex.ai.data.diagnostics.ConnectivityHistory.flush(topic, mqttClientHelper)
        val logs = logManager.retrieveLogs()
        if (logs.isNotEmpty()) logs.forEach { log -> sendLogToMqtt(topic, log) }
    }


    private fun startSendingResourceUsagePeriodically(topic: String) {
        // SGX-027: Guard against duplicate timers on repeated onStartCommand() calls.
        if (resourceUsageJob?.isActive == true) {
            Log.d(TAG, "Resource usage timer already running, skipping duplicate start")
            return
        }
        resourceUsageJob?.cancel()
        resourceUsageJob = asyncScope.launch {
            try {
                while (isActive) {
                    try {
                        if (com.signagex.ai.data.settings.PlayerConfig.dataSaving) {
                            Log.d(TAG, "data savings mode — resource usage not reported")
                        } else if (mqttClientHelper.isConnected()) {
                            sendResourceUsageToMqtt(topic)
                            Log.i(TAG, "Resources send successfully to $topic")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in resource usage collection cycle: ${e.message}", e)
                    }
                    delay(5 * 60 * 1000L)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Fatal error in resource usage periodic task: ${e.message}", e)
            }
        }
    }

    private fun sendResourceUsageToMqtt(topic: String) {
        sendResourceUsage(
            topic = topic,
            context = application, // ensure `context` is accessible here
        )
    }

    fun sendResourceUsage(
        topic: String, context: Context,
    ) {
        try {
            val resourceUsageJson = try {
                resourceUsageCollector?.collectUsageJson(application, mqttClientHelper)
            } catch (e: Exception) {
                Log.e(TAG, "Error collecting resource usage data: ${e.message}", e)
                return
            }

            try {
                resourceUsageJson?.let { mqttClientHelper.publish(topic, resourceUsageJson) }
                Log.d(TAG, "Resource usage sent to MQTT successfully")
            } catch (e: MqttException) {
                Log.e(TAG, "MQTT exception while publishing resource usage", e)
            } catch (e: Exception) {
                Log.e(TAG, "Error publishing resource usage to MQTT: ${e.message}", e)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in sendResourceUsage: ${e.message}", e)
        }
    }


    private fun sendLogToMqtt(topic: String, log: LogEntry) {
        // Built with JSONObject, NOT string interpolation: a log line containing a double
        // quote, a backslash or a newline (exception text, campaign names, ADB hints) used to
        // produce malformed JSON that the CMS could not parse — the log was silently lost.
        val logJson = JSONObject().apply {
            put("action", log.action)
            put("log", log.log)
            put("name", log.name)
            put("type", log.type.toString())
            put("date_time", log.date_time)
            put("sender", "android")
        }.toString()

        try {
            mqttClientHelper.publish(topic, logJson)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to publish log to MQTT", e)
        }
    }

    /**
     * SGX-057: rebuilt for every poll, because the MAC list is what identifies this player to
     * the backend and a box can change interfaces (Wi-Fi to Ethernet) while running.
     *
     * Two things changed when this went from a one-shot call to a once-a-minute one: it reuses
     * the service's [playerInformation] instead of constructing a new one each time, and the
     * MAC list is logged at DEBUG rather than INFO — printing the device's hardware addresses
     * into logcat every single minute, forever, is noise nobody asked for.
     */
    private fun createRequestBody(): RequestBody {
        val jsonArray = playerInformation.getListOfMacAddresses()
        val jsonString = jsonArray.toString()

        Log.d(TAG, "mac-address: $jsonString")

        return RequestBody.create(
            "application/json; charset=utf-8".toMediaType(), jsonString
        )
    }

    private suspend fun sendPlayerInformationRequest(requestBody: RequestBody): Response<JsonObject>? {
        return withContext(IO) {
            try {
                if (isInternetAvailable(application)) {
                    Repository.apiService.sendPlayerInformation(requestBody).execute()
                } else {
                    Log.e(TAG, "No internet connection")
                    null
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error sending request: ${e.message}")
                null
            }
        }
    }

    /**
     * SGX-057: polls `POST player/connection` for the life of the service.
     *
     * It used to run once and `return@launch` on the first successful response, which made two
     * documented behaviours impossible. A stop only ever reached a screen that happened to
     * restart afterwards, and a screen that had stopped could never come back on its own —
     * the backend's whole restore path is "the stop simply stops being sent and the next poll
     * returns a paired response", and there was no next poll.
     *
     * The loop is deliberately boring about what it does with a response: see
     * [applyConnectionResponse]. A poll that brings back what the player already knows must
     * cost nothing visible on the glass.
     */
    private fun createSession() {
        connectionPollJob?.cancel()
        connectionPollJob = asyncScope.launch {
            var consecutiveFailures = 0

            while (isActive) {
                val rawResponse = withContext(IO) {
                    sendPlayerInformationRequest(createRequestBody())?.body()?.toString()
                }

                if (rawResponse == null) {
                    // No network, a timeout, or a 5xx. Back off, but never give up: the
                    // player must keep asking so it can be stopped and restored while
                    // nobody is standing in front of it.
                    consecutiveFailures++
                    val backoff = minOf(
                        5_000L shl (consecutiveFailures - 1).coerceAtMost(3),
                        CONNECTION_POLL_MAX_BACKOFF_MS,
                    )
                    Log.w(
                        TAG,
                        "player/connection poll failed (#$consecutiveFailures) — " +
                            "retrying in ${backoff / 1000}s",
                    )
                    delay(backoff)
                    continue
                }

                if (consecutiveFailures > 0) {
                    Log.i(TAG, "player/connection recovered after $consecutiveFailures failure(s)")
                    consecutiveFailures = 0
                }

                applyConnectionResponse(rawResponse)
                delay(CONNECTION_POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * Acts on one `player/connection` response — and, far more often, decides not to.
     *
     * Every minute this sees a response that says exactly what the last one said. Handing that
     * to [sendBroadCast] would restart playback from the first campaign every single minute,
     * because PlayerViewModel.startSignage() resets the playing-campaign pointer, re-registers
     * every campaign with the scheduler and re-displays. So the broadcast is gated on
     * [behaviourSignature]: only a response that changes what the player should DO is allowed
     * to interrupt what it is doing.
     */
    private fun applyConnectionResponse(rawResponse: String) {
        val player = try {
            Gson().fromJson(rawResponse, PlayerModel::class.java)
        } catch (e: Exception) {
            // A malformed body must not poison the cached details or the UI — the next poll
            // is a minute away and the player keeps playing meanwhile.
            Log.e(TAG, "player/connection returned an unparseable body — ignoring this poll", e)
            return
        }

        val code = player.player_code.orEmpty()
        if (code.isNotEmpty() && code != mqttSessionCode) {
            mqttSessionCode = code
            createMqttConnection(code)
        }
        onPairingState(player.paired, player.action)

        // The cached snapshot stays fresh even when nothing behavioural moved: the exit
        // dialog renders organisation details straight out of it. A pref write notifies
        // nobody, so this on its own never touches playback.
        if (rawResponse != mPref.getString(PREF_DEVICE_DETAILS)) {
            mPref.putString(PREF_DEVICE_DETAILS, rawResponse)
        }

        val signature = behaviourSignature(player)
        if (signature == lastBehaviourSignature) {
            Log.d(TAG, "player/connection unchanged — playback left alone")
            return
        }

        Log.i(TAG, "player/connection changed: [$lastBehaviourSignature] -> [$signature]")
        lastBehaviourSignature = signature
        // Kept current here too: the player screen may not be open (launch on boot off), and
        // data saving, the sync interval and auto-update are all read from this service.
        com.signagex.ai.data.settings.PlayerConfig.update(this, player.settings)
        LocalBroadcastManager.getInstance(this)
            .sendBroadcast(Intent(com.signagex.ai.ui.player.PlayerViewModel.DEVICE_DETAILS_CHANGED))
    }

    /**
     * The parts of a `player/connection` response that change what the player DOES.
     *
     * Everything else in the body — organisation details, the player record, anything the CMS
     * adds later — is cached but must not be able to interrupt playback. `paired`, `action`
     * and `reason` together decide which screen is on; `player_code` changing means a
     * different device identity; `settings` carries volume, brightness and rotation, which
     * have to be applied when they move.
     */
    private fun behaviourSignature(player: PlayerModel): String = listOf(
        player.paired.toString(),
        player.action.orEmpty(),
        player.reason.orEmpty(),
        player.player_code.orEmpty(),
        player.settings?.toString().orEmpty(),
    ).joinToString("|")

    private fun sendBroadCast() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun sendBroadCastDeletePlayer() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED_DELETE_PLAYER)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    override fun onAccountRemoved() {
        Log.d(TAG, "onAccountRemoved !!!!")
    }

    override fun onScreenCaptured(bitmap: Bitmap?) {
        bitmap?.let { messagePublisher.tryEmit(Pair(bitmap, System.currentTimeMillis())) }

    }

}









