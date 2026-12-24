package com.signagex.ai.ui.player

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.R
import com.signagex.ai.data.PlayerSettings
import com.signagex.ai.data.pop.ContentPlayReport
import com.signagex.ai.data.pop.UserInteractionMonitor
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.data.state.PlayerStateStore
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.playlist.ZoneManager.createLayout
import com.signagex.ai.ui.fragments.connection.ConnectingFragment
import com.signagex.ai.ui.fragments.download.DownloadFragment
import com.signagex.ai.ui.fragments.download.DownloadFragment.OnDownloadsCompleteListener
import com.signagex.ai.ui.fragments.nocontent.NoContentFragment
import com.signagex.ai.ui.fragments.paring.ParingFragment.Companion.newInstance
import com.signagex.ai.ui.fragments.stopped.StoppedFragment
import com.signagex.ai.ui.fragments.zone.CompositionFragment
import com.signagex.ai.ui.fragments.zone.ZoneFragment
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ApplyRotation
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ConnectingScreen
import com.signagex.ai.data.nowplaying.NowPlaying
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.DisplayMedia
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.DownloadingScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.NoContentScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.OffHoursScreen
import com.signagex.ai.ui.fragments.offhours.OffHoursFragment
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ShowParingScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.StoppedScreen
import com.signagex.ai.utils.LocationPermissionHelper
import com.signagex.ai.utils.SecureSettingsHelper
import com.signagex.ai.utils.TouchCircleView
import com.signagex.ai.utils.Utils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class PlayerActivity : AppCompatActivity() {
    /** `now_playing`: what this activity puts on screen, reported to the CMS as it happens. */
    @javax.inject.Inject
    lateinit var nowPlayingReporter: com.signagex.ai.data.nowplaying.NowPlayingReporter

    @javax.inject.Inject
    lateinit var playbackAnnouncer: com.signagex.ai.data.nowplaying.PlaybackAnnouncer

    /** Kiosk campaigns: the schedule and page state (shared with MqttClientService). */
    @javax.inject.Inject
    lateinit var kioskManager: com.signagex.ai.data.kiosk.KioskCampaignManager

    @javax.inject.Inject
    lateinit var ttsEngine: com.signagex.ai.data.tts.PlayerTtsEngine

    /** The kiosk page over signage, and the on-screen approval prompt. */
    private var kioskSurface: com.signagex.ai.ui.kiosk.KioskSurface? = null

    private lateinit var frameLayout: FrameLayout
    private lateinit var windowManager: WindowManager

    private lateinit var touchCircleView: TouchCircleView
    private lateinit var playerViewModel: PlayerViewModel

    private lateinit var sharedPrefsHelper: SharedPrefsHelper

    /** Confirmation shown instead of closing the player outright. See [ExitConfirmationDialog]. */
    private lateinit var exitConfirmationDialog: ExitConfirmationDialog

    private val TAG = "PlayerActivity"

    private val REQUEST_CODE_CAPTURE_PERMISSION = 1001

    companion object {
        /** Keys a kiosk page never gets (media transport, sent by remotes and HDMI-CEC). */
        private val KIOSK_IGNORED_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_HEADSETHOOK,
        )

        /** Resolution threshold (px) at which the composition renderer is used instead of zone fragments.
         * Campaigns at exactly 625x625 use a different layout path (single CompositionFragment per zone). */
        private const val COMPOSITION_RESOLUTION_THRESHOLD = 625

        /** SGX-FTV: shared across activity instances so one request = one consent dialog. */
        private const val CONSENT_REQUEST_DEBOUNCE_MS = 5_000L

        /** How long a screen-capture consent dialog may stay on a signage screen. */
        private const val CONSENT_TIMEOUT_MS = 45_000L

        /**
         * SGX-050: how long the location permission dialog may cover the playlist. Shorter
         * than the consent timeout — this prompt is optional, the player works without it.
         */
        private const val LOCATION_PERMISSION_TIMEOUT_MS = 30_000L

        @Volatile
        private var lastConsentRequestAt = 0L

        /**
         * Until when a consent dialog is (or may still be) on screen. The CMS re-sends
         * start_remote_view every ~10 s while it waits; relaunching the dialog for each one
         * stacked dialogs and re-armed the watchdog, so the prompt covered the playlist for
         * minutes (Amino H200, 2026-12-16). Shared across instances, with a safety expiry in
         * case the dialog's result never arrives.
         */
        @Volatile
        private var consentOpenUntil = 0L
    }

    private lateinit var mMainUI: ConstraintLayout

    /** Holds the last picture over newly published content until it has drawn (no dark gap). */
    private var handoverOverlay: ScreenHandoverOverlay? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Never restore saved fragments. Zone fragments live in containers created per campaign
        // (ZoneManager.createLayout), so after a process death — an in-place update relaunching
        // the player, a low-memory kill — the framework restored a ZoneFragment into a container
        // that did not exist yet and crashed ("No view found for id 0x1"). Everything on screen
        // is rebuilt from the view model on resume anyway.
        super.onCreate(null)
        setContentView(R.layout.activity_main)

        // Keep the display awake (and turn it on) while the player is showing. Signage
        // devices must not sleep — some boxes (e.g. this Android 5.1 unit) ship with an
        // ultra-short screen_off_timeout, so without this the screen goes black a moment
        // after the pairing/content screen appears. FLAG_TURN_SCREEN_ON also wakes the
        // display if it was already asleep. The server's keep_screen_powered_on setting
        // (applyScreenPowerMode) can still override KEEP_SCREEN_ON to NEVER later.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )

        frameLayout = findViewById(R.id.frameLayout)
        mMainUI = findViewById(R.id.constraintLayout)
        handoverOverlay = ScreenHandoverOverlay(
            overlay = findViewById(R.id.handoverOverlay),
            backgroundColor = androidx.core.content.ContextCompat.getColor(this, R.color.background_color),
        )

        touchCircleView = findViewById(R.id.touchCircleView)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        PlayerSettings.init(applicationContext, touchCircleView)
        // No WRITE_SETTINGS prompt here any more: it covered the content on every launch of a
        // box nobody stands in front of. PlayerSettings grants it through root when it can and
        // otherwise sets brightness on this window, which needs no permission.

        acquireLocationPermission()

        sharedPrefsHelper = SharedPrefsHelper(this)

        // Back is one D-pad press away on every remote, and finishing the player takes the
        // screen off air until somebody walks up to it. Confirm first, and show whose
        // content is on the screen (the organisation from the CMS response) while asking.
        exitConfirmationDialog = ExitConfirmationDialog(
            activity = this,
            prefs = sharedPrefsHelper,
            onExitConfirmed = {
                Log.i(TAG, "exit confirmed — closing the player")
                finishAndRemoveTask()
            },
        )
        // While a kiosk campaign covers the screen, Back (a remote's, a keyboard's or remote
        // view's) goes one screen back inside the kiosk instead of offering to exit.
        onBackPressedDispatcher.addCallback(this) {
            val intoKiosk = com.signagex.ai.data.kiosk.KioskCoverage.covering && kioskManager.requestBack()
            if (!intoKiosk) exitConfirmationDialog.show()
        }

        kioskSurface = com.signagex.ai.ui.kiosk.KioskSurface(
            layer = findViewById(R.id.kioskLayer),
            approvalLayer = findViewById(R.id.kioskApprovalLayer),
            kiosk = kioskManager,
            tts = ttsEngine,
        )

        playerViewModel = ViewModelProvider(this).get(PlayerViewModel::class.java)

        // A Local API trigger set to play on top shows above the kiosk until it ends.
        playerViewModel.kioskTriggerOnTop().observe(this) { onTop ->
            kioskSurface?.setBlocked(com.signagex.ai.ui.kiosk.KioskSurface.BLOCK_TRIGGER, onTop == true)
        }

        playerViewModel.uiObserver().observe(this) { uiState ->
            if (uiState !is ApplyRotation) {
                com.signagex.ai.data.diagnostics.IncidentReporter.campaignId =
                    (uiState as? DisplayMedia)?.campaign?.campaign_id
            }
            // A publish holds the last picture until its layout has drawn (ScreenHandoverOverlay).
            // Only the layout that publish produces is held; any other screen (a download in
            // progress, a trigger, on-demand content, no content...) lets the picture go, so a
            // held picture never covers content that must be seen.
            var holdPicture = false
            if (uiState !is ApplyRotation) {
                val publishWantsHold = playerViewModel.takeHandoverRequest()
                holdPicture = publishWantsHold && uiState is DisplayMedia &&
                    !com.signagex.ai.data.kiosk.KioskCoverage.covering
                if (!holdPicture) handoverOverlay?.release()
            }
            // A stopped (licence/account) or never-paired player shows its own screen, and
            // off-hours shows the closed screen: never a kiosk over them.
            if (uiState !is ApplyRotation) {
                kioskSurface?.setBlocked(
                    com.signagex.ai.ui.kiosk.KioskSurface.BLOCK_SCREEN,
                    uiState is ShowParingScreen || uiState is StoppedScreen || uiState is OffHoursScreen,
                )
            }
            // Nothing plays on these screens: the next campaign is announced again (PlaybackAnnouncer).
            if (uiState is ShowParingScreen || uiState is StoppedScreen || uiState is NoContentScreen || uiState is OffHoursScreen) {
                playbackAnnouncer.nothingPlaying()
            }
            when (uiState) {
                is ShowParingScreen -> displayFullScreenFragment(newInstance(uiState.message))
                is StoppedScreen -> displayFullScreenFragment(
                    StoppedFragment.newInstance(uiState.reason, uiState.playerCode)
                )
                is NoContentScreen -> {
                    displayFullScreenFragment(NoContentFragment())
                    nowPlayingReporter.screenShown(NowPlaying.KEY_NO_CONTENT, NowPlaying.REASON_NO_CONTENT)
                }
                is ConnectingScreen -> displayFullScreenFragment(ConnectingFragment())
                is ApplyRotation -> handleRotation(uiState.rotation)
                is DownloadingScreen -> downloadingScreen(uiState.mediaList)
                is DisplayMedia -> displayMedia(uiState.campaign, uiState.playbackReason, uiState.turnSeconds, uiState.turnEndsAtMs, holdPicture)
                is OffHoursScreen -> {
                    displayFullScreenFragment(OffHoursFragment.newInstance(uiState.state))
                    nowPlayingReporter.screenShown(NowPlaying.KEY_OFF_HOURS, NowPlaying.REASON_OFF_HOURS)
                }
            }
        }


        // SGX-FTV: the service asks here whenever it needs a fresh screen-capture token —
        // it cannot call startActivityForResult() itself.
        LocalBroadcastManager.getInstance(this).registerReceiver(
            projectionRequestReceiver,
            IntentFilter(MqttClientService.ACTION_REQUEST_PROJECTION),
        )

        // Grant screen capture once through root so remote view never shows the
        // "Start recording or casting?" prompt; done before the consent check below runs.
        Thread({ Utils.ensureProjectMediaGranted(applicationContext) }, "project-media-grant").start()

        Handler(Looper.getMainLooper()).postDelayed(kotlinx.coroutines.Runnable {
            // Only ask for consent when the dialog can be confirmed WITHOUT a human:
            // either the PROJECT_MEDIA app-op is pre-granted (no dialog at all) or the
            // accessibility service is live and can click "Start now". Otherwise the
            // dialog would sit on top of the playlist forever — Fire TV has no touch.
            val canAutoConfirmConsent = Utils.isProjectMediaPreGranted(this) ||
                    MqttClientService.isAccessibilityServiceEnabled(this) ||
                    // WRITE_SECURE_SETTINGS means App.onCreate() has just switched the
                    // accessibility service on; give the platform a moment to bind it.
                    SecureSettingsHelper.hasWriteSecureSettings(this)

            if (canAutoConfirmConsent && MqttClientService.isRunning()) {
                if (!MqttClientService.mediaProjectionApiPermissions) startProjection()
            } else {
                Log.i(TAG, "skipping screen-capture consent: no way to auto-confirm it")
            }
        }, 3000)
    }

    /** SGX-FTV: MqttClientService → "give me a token so remote view can start". */
    private val projectionRequestReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // The task can hold more than one PlayerActivity instance (rotation /
            // re-launch), so several receivers may see the same broadcast. Debounce
            // across instances — two consent activities for one request is wasteful and
            // leaves a second dialog for the accessibility service to clean up.
            val now = SystemClock.elapsedRealtime()
            if (now - lastConsentRequestAt < CONSENT_REQUEST_DEBOUNCE_MS) {
                Log.d(TAG, "screen-capture consent request already in flight — ignoring")
                return
            }
            lastConsentRequestAt = now

            Log.i(TAG, "screen-capture token requested by service")
            requestedForRemoteView = true
            startProjection(force = true)
        }
    }

    /** True while the pending consent request came from a start_remote_view command. */
    private var requestedForRemoteView = false

    private val consentWatchdog = Handler(Looper.getMainLooper())
    private var consentPending = false

    private val locationPermissionWatchdog = Handler(Looper.getMainLooper())
    private var locationPermissionPending = false

    override fun onDestroy() {
        handoverOverlay?.destroy()
        handoverOverlay = null
        kioskSurface?.release()
        kioskSurface = null
        exitConfirmationDialog.dismiss()
        if (consentPending) consentOpenUntil = 0L
        consentWatchdog.removeCallbacksAndMessages(null)
        locationPermissionWatchdog.removeCallbacksAndMessages(null)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(projectionRequestReceiver)
        super.onDestroy()
    }

    /**
     * True when the only reason we were paused is one of our own system dialogs (screen-capture
     * consent, location permission) sitting on top. Those are dialogs, so the player stays
     * visible and only gets onPause: the zones keep playing underneath (they only stop in
     * onStop). Reloading the campaign when the dialog closes just restarted the content from
     * the beginning, and the cut-short items were reported as completed plays.
     */
    private var pausedForOwnDialog = false

    override fun onPause() {
        com.signagex.ai.data.remote.RemoteRecovery.playerForeground = false
        if (consentPending || locationPermissionPending) pausedForOwnDialog = true
        super.onPause()
    }

    override fun onStop() {
        // Fully hidden after all (a full-screen consent screen on some ROMs, or the user left
        // the app): the zones have stopped, so the next resume must rebuild them.
        pausedForOwnDialog = false
        handoverOverlay?.clear()
        super.onStop()
    }

    override fun onResume() {
        com.signagex.ai.data.remote.RemoteRecovery.playerForeground = true
        setFullScreenMode()
        if (pausedForOwnDialog) {
            pausedForOwnDialog = false
            Log.d(TAG, "back from our own dialog — playback left running")
        } else {
            // SGX-012: Pass 'this' so applySettings can call applyScreenPowerMode with an Activity reference
            playerViewModel.startSession(activity = this)
        }
        super.onResume()
    }

    /**
     * SGX-050: obtains the location runtime permission.
     *
     * Runs from the Activity because that is the only context that can show the system dialog
     * at all — MqttClientService, which actually consumes the location, cannot. The helper
     * prefers a silent root grant and refuses to raise an unanswerable dialog on a device with
     * no input, so this is safe to call on every launch.
     */
    private fun acquireLocationPermission() {
        if (LocationPermissionHelper.isGranted(this)) return

        lifecycleScope.launch {
            if (LocationPermissionHelper.ensureGrantedSilently(this@PlayerActivity)) {
                // A silent grant means the location became resolvable without the CMS being
                // told; push the new state rather than waiting for the next reconnect.
                PlayerStateStore.requestPublish(this@PlayerActivity)
                return@launch
            }

            if (LocationPermissionHelper.requestFromUserIfPossible(this@PlayerActivity)) {
                armLocationPermissionWatchdog()
            }
        }
    }

    /**
     * Reclaims the screen if nobody answers the location permission dialog.
     *
     * Same reasoning as the screen-capture consent watchdog — the touchscreen check that let
     * the dialog through is only a heuristic, and a panel-less box that reports
     * FEATURE_TOUCHSCREEN would otherwise have the playlist covered by a prompt forever — but
     * NOT the same mechanism. `finishActivity(requestCode)` cannot reach this dialog:
     * requestPermissions() launches it with the framework's own "who" token
     * (`@android:requestPermissions:`), while finishActivity() matches on the activity's
     * embedded id, so the two never pair up. Bringing the player back to the front is the
     * reliable move; the abandoned dialog is left behind it, and its result — if it ever
     * arrives — is still handled in onRequestPermissionsResult.
     *
     * Uses its own Handler because the projection path clears its watchdog with
     * removeCallbacksAndMessages(null), which would take this callback with it.
     */
    private fun armLocationPermissionWatchdog() {
        locationPermissionPending = true
        locationPermissionWatchdog.removeCallbacksAndMessages(null)
        locationPermissionWatchdog.postDelayed({
            if (locationPermissionPending) {
                Log.w(TAG, "location permission dialog unanswered — reclaiming the screen")
                locationPermissionPending = false
                startActivity(
                    Intent(this, PlayerActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                )
            }
        }, LOCATION_PERMISSION_TIMEOUT_MS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != LocationPermissionHelper.REQUEST_CODE) return

        locationPermissionPending = false
        locationPermissionWatchdog.removeCallbacksAndMessages(null)

        if (LocationPermissionHelper.isGranted(this)) {
            Log.i(TAG, "location permission granted — republishing player state")
            PlayerStateStore.requestPublish(this)
        } else {
            // Not an error: the player falls back to the IP-derived estimate, and the helper
            // will not prompt again.
            Log.i(TAG, "location permission denied — falling back to IP geolocation")
        }
    }

    private fun startProjection(force: Boolean = false) {
        if (!force && MqttClientService.mediaProjectionApiPermissions) {
            Log.d(TAG, "media projection is already running ....!")
            return
        }
        if (SystemClock.elapsedRealtime() < consentOpenUntil) {
            // One dialog at a time, and its 45 s timer is not restarted by repeat requests.
            // requestedForRemoteView was already set by the caller, so a "Start now" on the
            // dialog that is showing still starts remote view.
            Log.d(TAG, "screen-capture consent dialog already showing — repeat request ignored")
            return
        }
        try {
            val mProjectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(
                mProjectionManager.createScreenCaptureIntent(), REQUEST_CODE_CAPTURE_PERMISSION
            )
            consentOpenUntil = SystemClock.elapsedRealtime() + CONSENT_TIMEOUT_MS + 5_000L

            // SGX-FTV: on an unprovisioned player nothing can confirm the dialog for us, and
            // a consent dialog parked on top of the playlist is worse than no remote view.
            // Someone with the TV remote can still press "Start now" (which also ticks the
            // app-op, so it is a one-time thing) — but if nobody does, dismiss it.
            consentPending = true
            consentWatchdog.removeCallbacksAndMessages(null)
            consentWatchdog.postDelayed({
                if (consentPending) {
                    Log.w(TAG, "screen-capture consent not confirmed — dismissing the dialog")
                    finishActivity(REQUEST_CODE_CAPTURE_PERMISSION)
                    consentPending = false
                    consentOpenUntil = 0L
                    requestedForRemoteView = false
                }
            }, CONSENT_TIMEOUT_MS)
        } catch (e: Exception) {
            // Some TV ROMs ship no consent activity at all — never crash the player over it.
            Log.e(TAG, "screen-capture consent could not be requested", e)
            requestedForRemoteView = false
            consentPending = false
            consentOpenUntil = 0L
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CODE_CAPTURE_PERMISSION) return

        consentPending = false
        consentOpenUntil = 0L
        consentWatchdog.removeCallbacksAndMessages(null)

        if (resultCode == Activity.RESULT_OK && data != null) {
            Log.i(TAG, "screen-capture consent granted (remoteView=$requestedForRemoteView)")
            val intent = Intent(this, MqttClientService::class.java)
            intent.putExtra("data", data)
            intent.putExtra("result_code", resultCode)
            if (requestedForRemoteView) intent.putExtra("start_remote_view", true)
            startService(intent)
        } else {
            Log.w(TAG, "screen-capture consent denied (resultCode=$resultCode)")
        }
        requestedForRemoteView = false
    }

    private fun removeAllFragments(fragmentManager: FragmentManager) {
        val fragmentTransaction = fragmentManager.beginTransaction()
        val fragments = fragmentManager.fragments

        for (fragment in fragments) if (fragment != null) fragmentTransaction.remove(fragment)
        fragmentTransaction.commitAllowingStateLoss()
    }


    private var currentCampaignId: String? = null
    private var currentCampaignResolution: Resolution = Resolution(1280, 720)
    private var currentPlaybackReason: String = ContentPlayReport.REASON_SCHEDULED
    /** The layout's time on screen and when it runs out (see [PlayerViewModel.UIManager.DisplayMedia]). */
    private var currentTurnSeconds: Int? = null
    private var currentTurnEndsAtMs: Long? = null

    private fun displayMedia(
        campaign: Campaign,
        playbackReason: String = ContentPlayReport.REASON_SCHEDULED,
        turnSeconds: Int? = null,
        turnEndsAtMs: Long? = null,
        holdPicture: Boolean = false,
    ) {
        // Captured before anything is removed: the old content stays on screen as a picture
        // until the new layout's web pages / videos have drawn (6 s at most).
        if (holdPicture) handoverOverlay?.hold(frameLayout)
        currentCampaignId = campaign.campaign_id
        currentPlaybackReason = playbackReason
        currentTurnSeconds = turnSeconds
        currentTurnEndsAtMs = turnEndsAtMs
        currentCampaignResolution = campaign.resolution
        // Two displays can land back to back (a playlist push right after start-up). The zone
        // fragments of the first were still pending when the second removed their container,
        // and the framework then crashed attaching them ("No view found for id 0x1"). Settle
        // every pending transaction and remove the old fragments synchronously first.
        supportFragmentManager.executePendingTransactions()
        supportFragmentManager.beginTransaction().apply {
            supportFragmentManager.fragments.forEach { remove(it) }
        }.commitNowAllowingStateLoss()
        frameLayout.removeAllViews()

        // SGX-017: COMPOSITION_RESOLUTION_THRESHOLD (625px) gates the composition renderer.
        // Campaigns at exactly 625x625 use CompositionFragment; all others use ZoneFragment.
        val isComposition = campaign.resolution.height == COMPOSITION_RESOLUTION_THRESHOLD &&
            campaign.resolution.width == COMPOSITION_RESOLUTION_THRESHOLD
        // The first zone's ZoneFragment reports its items; a composition has none to report.
        nowPlayingReporter.layoutShown(
            campaign, playbackReason,
            mainZoneReports = !isComposition && campaign.zones.firstOrNull()?.mediaItems?.isNotEmpty() == true,
        )
        if (isComposition) {
            frameLayout.setBackgroundColor(android.graphics.Color.parseColor("#ffffff"))

            for (index in campaign.zones.indices) {
                val zone = campaign.zones[index]
                val layout = createLayout(zone, campaign.resolution, frameLayout)

                frameLayout.addView(layout)
                loadCompositionFragment(zone, layout.id)
            }
        } else {
            // Zones are stored in the layout's canvas; `resolution` is landscape-shaped even for
            // portrait layouts, which pushed their zones aside and off the bottom of the screen.
            val zoneCanvas = com.signagex.ai.playlist.ZoneCanvas.resolve(
                campaign.canvas, campaign.resolution, campaign.zones,
            )
            Log.d(
                "PlayerActivity",
                "campaign ${campaign.campaign_id}: zones scaled from ${zoneCanvas.width}x${zoneCanvas.height} " +
                    "(canvas=${campaign.canvas?.let { "${it.width}x${it.height}" }}, " +
                    "resolution=${campaign.resolution.width}x${campaign.resolution.height})",
            )
            for (index in campaign.zones.indices) {
                val zone = campaign.zones[index]
                val layout = createLayout(zone, zoneCanvas, frameLayout)

                frameLayout.addView(layout)
                loadZoneFragment(
                    ZoneFragment.newInstance(
                        zone, campaign.campaign_id, campaign.resolution, playbackReason,
                        mainZone = index == 0,
                        turnSeconds = turnSeconds,
                        turnEndsAtMs = turnEndsAtMs,
                    ),
                    layout.id
                )
            }
        }
    }


    /**
     * Interactivity's touch entry point.
     *
     * This is `dispatchTouchEvent`, not `onTouchEvent`, because the activity's `onTouchEvent` only
     * runs for gestures no view consumed — content fragments (a WebView above all) swallow most of
     * them, so touch regions laid over real content were unreachable. Dispatch sees every gesture
     * before the hierarchy does.
     *
     * A gesture that activates a region is consumed, so it does not also reach the content
     * underneath. Everything else is passed straight through, which keeps interactive web apps
     * working exactly as before.
     */
    private var tapStartX = 0f
    private var tapStartY = 0f
    private var tapCandidate = false
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!::playerViewModel.isInitialized) return super.dispatchTouchEvent(event)
        touchCircleView.onTouchFeedback(event)
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapStartX = event.x; tapStartY = event.y; tapCandidate = true
                // Proof of play: the item on screen right now was touched (`user_touched`).
                UserInteractionMonitor.onInteraction()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tapCandidate = false
            MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(event.x - tapStartX) > slop || kotlin.math.abs(event.y - tapStartY) > slop) tapCandidate = false
            MotionEvent.ACTION_UP -> {
                val tapped = tapCandidate && event.eventTime - event.downTime < 600 && kotlin.math.abs(event.x - tapStartX) <= slop && kotlin.math.abs(event.y - tapStartY) <= slop
                tapCandidate = false
                // Over a kiosk, touch regions would steal the kiosk's taps: they belong to the page.
                if (tapped && !com.signagex.ai.data.kiosk.KioskCoverage.covering &&
                    playerViewModel.onTouch(event.x, event.y, frameLayout.width, frameLayout.height)) {
                    // The child saw DOWN: cancel it before consuming the completed tap.
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * Interactivity's key entry point.
     *
     * Key handling used to sit on [TouchCircleView.onKeyDown], which required that view to hold
     * focus — but it is `GONE` unless the CMS enables the touch-feedback overlay, and a GONE view
     * never receives focus or keys. Key triggers therefore could not fire at all. The activity's
     * dispatch always runs, whatever has focus.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::playerViewModel.isInitialized) return super.dispatchKeyEvent(event)

        // Media keys never reach a kiosk page. Some screens send them by themselves over HDMI-CEC:
        // when the player starts speaking (read-aloud) the TV answers with "play" and never sends
        // the release, so Android repeats MEDIA_PLAY_PAUSE ~20 times a second — and the page counts
        // every key as customer activity, so its session never timed out (seen on the RK3588 box).
        if (com.signagex.ai.data.kiosk.KioskCoverage.covering && event.keyCode in KIOSK_IGNORED_KEYS) return true

        // A kiosk owns the keys while it shows: a barcode scanner types into the page, and key
        // triggers must not swallow those characters.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            !com.signagex.ai.data.kiosk.KioskCoverage.covering) {
            val key = KeyEvent.keyCodeToString(event.keyCode)
                .removePrefix("KEYCODE_")
                .lowercase()
            if (playerViewModel.onKeyPress(key)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun loadZoneFragment(zone: CampaignZone, id: Int) {
        Log.d("PlayerActivity", "loadZoneFragment: ${zone.width}")
        val campaignId = currentCampaignId.orEmpty()
        val fragment = ZoneFragment.newInstance(
            zone, campaignId, currentCampaignResolution, currentPlaybackReason,
            turnSeconds = currentTurnSeconds,
            turnEndsAtMs = currentTurnEndsAtMs,
        )
        loadZoneFragment(fragment, id)
    }

    private fun loadCompositionFragment(zone: CampaignZone, id: Int) {
        Log.d("PlayerActivity", "loadZoneFragment: ${zone.width}")
        val fragment = CompositionFragment.newInstance(zone)
        loadFragment(fragment, id)
    }

    private fun loadZoneFragment(fragment: ZoneFragment, container: Int) {
        val transaction = supportFragmentManager.beginTransaction()
        transaction.replace(container, fragment)
        transaction.commitAllowingStateLoss()
    }

    private fun loadFragment(fragment: Fragment, container: Int) {
        val transaction = supportFragmentManager.beginTransaction()
        transaction.replace(container, fragment)
        transaction.commitAllowingStateLoss()
    }

    private fun handleRotation(rotation: String) {
        val rot = if (rotation == "landscape") "0" else rotation
        PlayerSettings.rotateView(rot.toInt(), mMainUI, windowManager)
    }

    private fun downloadingScreen(mediaItems: List<String>) {
        val existingFragment =
            supportFragmentManager.findFragmentById(R.id.frameLayout) as? DownloadFragment

        if (existingFragment != null && existingFragment.isAdded &&
            existingFragment.hasDownloads(mediaItems)) {
            return
        } else {
            // A changed playlist gets its own progress, timeout and completion state.
            // Downloads shared with the previous playlist remain managed in the background.
            val fragment = DownloadFragment.newInstance(mediaItems.map { it })

            fragment.setListener(object : OnDownloadsCompleteListener {
                override fun onDownloadsComplete() = playerViewModel.onDownloadPassComplete()
            })

            displayFullScreenFragment(fragment)
        }
    }

    private fun displayFullScreenFragment(fragment: Fragment) {
        removeAllFragments(supportFragmentManager)

        val transaction = supportFragmentManager.beginTransaction()
        transaction.replace(R.id.frameLayout, fragment)
        transaction.commitNow()
    }

    private fun setFullScreenMode() {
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

}
