package com.signagex.ai.ui.player

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.signagex.ai.R
import com.signagex.ai.data.PlayerSettings
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.interactivity.InteractivityHandler
import com.signagex.ai.playlist.ZoneManager.createLayout
import com.signagex.ai.ui.fragments.connection.ConnectingFragment
import com.signagex.ai.ui.fragments.download.DownloadFragment
import com.signagex.ai.ui.fragments.download.DownloadFragment.OnDownloadsCompleteListener
import com.signagex.ai.ui.fragments.nocontent.NoContentFragment
import com.signagex.ai.ui.fragments.paring.ParingFragment.Companion.newInstance
import com.signagex.ai.ui.fragments.zone.CompositionFragment
import com.signagex.ai.ui.fragments.zone.ZoneFragment
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ApplyRotation
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ConnectingScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.DisplayMedia
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.DownloadingScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.NoContentScreen
import com.signagex.ai.ui.player.PlayerViewModel.UIManager.ShowParingScreen
import com.signagex.ai.utils.TouchCircleView
import com.signagex.ai.utils.Utils
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class PlayerActivity : AppCompatActivity() {
    private lateinit var frameLayout: FrameLayout
    private lateinit var windowManager: WindowManager

    private lateinit var touchCircleView: TouchCircleView
    private lateinit var playerViewModel: PlayerViewModel

    private lateinit var interactivityHandler: InteractivityHandler
    private lateinit var sharedPrefsHelper: SharedPrefsHelper

    private val TAG = "PlayerActivity"

    private val REQUEST_CODE_CAPTURE_PERMISSION = 1001

    companion object {
        /** Resolution threshold (px) at which the composition renderer is used instead of zone fragments.
         * Campaigns at exactly 625x625 use a different layout path (single CompositionFragment per zone). */
        private const val COMPOSITION_RESOLUTION_THRESHOLD = 625
    }

    private lateinit var mMainUI: ConstraintLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        frameLayout = findViewById(R.id.frameLayout)
        mMainUI = findViewById(R.id.constraintLayout)

        touchCircleView = findViewById(R.id.touchCircleView)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        PlayerSettings.init(applicationContext, touchCircleView)
       if (!Utils.isFireTVDevice(this)) PlayerSettings.checkAndRequestWriteSettingsPermission(this)

        sharedPrefsHelper = SharedPrefsHelper(this)
        interactivityHandler = InteractivityHandler(this, sharedPrefsHelper, touchCircleView)

        playerViewModel = ViewModelProvider(this).get(PlayerViewModel::class.java)

        playerViewModel.uiObserver().observe(this) { uiState ->
            when (uiState) {
                is ShowParingScreen -> displayFullScreenFragment(newInstance(uiState.message))
                is NoContentScreen -> displayFullScreenFragment(NoContentFragment())
                is ConnectingScreen -> displayFullScreenFragment(ConnectingFragment())
                is ApplyRotation -> handleRotation(uiState.rotation)
                is DownloadingScreen -> downloadingScreen(uiState.mediaList)
                is DisplayMedia -> displayMedia(uiState.campaign)
            }
        }


        Handler(Looper.getMainLooper()).postDelayed(kotlinx.coroutines.Runnable {
            if (MqttClientService.isAccessibilityServiceEnabled(this) &&
                MqttClientService.isRunning()
            ) {
                if (!MqttClientService.mediaProjectionApiPermissions) startProjection()
            }
        }, 3000)
    }

    override fun onResume() {
        setFullScreenMode()
        // SGX-012: Pass 'this' so applySettings can call applyScreenPowerMode with an Activity reference
        playerViewModel.startSession(activity = this)
        super.onResume()
    }

    private fun startProjection() {
        if (MqttClientService.mediaProjectionApiPermissions) {
            Log.d(TAG, "media projection is already running ....!")
        } else {
            val mProjectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(
                mProjectionManager.createScreenCaptureIntent(), REQUEST_CODE_CAPTURE_PERMISSION
            )
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_CAPTURE_PERMISSION && resultCode == Activity.RESULT_OK) {
            val intent = Intent(this, MqttClientService::class.java)
            intent.putExtra("data", data)
            intent.putExtra("result_code", resultCode)
            startService(intent)
        }
    }

    private fun removeAllFragments(fragmentManager: FragmentManager) {
        val fragmentTransaction = fragmentManager.beginTransaction()
        val fragments = fragmentManager.fragments

        for (fragment in fragments) if (fragment != null) fragmentTransaction.remove(fragment)
        fragmentTransaction.commitAllowingStateLoss()
    }


    private var currentCampaignId: String? = null
    private var currentCampaignResolution: Resolution = Resolution(1280, 720)

    private fun displayMedia(campaign: Campaign) {
        currentCampaignId = campaign.campaign_id
        currentCampaignResolution = campaign.resolution
        removeAllFragments(supportFragmentManager)
        frameLayout.removeAllViews()

        // SGX-017: COMPOSITION_RESOLUTION_THRESHOLD (625px) gates the composition renderer.
        // Campaigns at exactly 625x625 use CompositionFragment; all others use ZoneFragment.
        if (campaign.resolution.height == COMPOSITION_RESOLUTION_THRESHOLD &&
            campaign.resolution.width == COMPOSITION_RESOLUTION_THRESHOLD) {
            frameLayout.setBackgroundColor(android.graphics.Color.parseColor("#ffffff"))

            for (index in campaign.zones.indices) {
                val zone = campaign.zones[index]
                val layout = createLayout(zone, campaign.resolution, this)

                frameLayout.addView(layout)
                loadCompositionFragment(zone, layout.id)
            }
        } else {
            for (index in campaign.zones.indices) {
                val zone = campaign.zones[index]
                val layout = createLayout(zone, campaign.resolution, this)

                frameLayout.addView(layout)
                loadZoneFragment(
                    ZoneFragment.newInstance(zone, campaign.campaign_id, campaign.resolution),
                    layout.id
                )
            }
        }
    }


    override fun onTouchEvent(event: MotionEvent): Boolean {
        interactivityHandler.onTouchEvent(event)
        touchCircleView.onTouchEvent(event)
        return super.onTouchEvent(event)
    }

    fun loadZoneFragment(zone: CampaignZone, id: Int) {
        Log.d("PlayerActivity", "loadZoneFragment: ${zone.width}")
        val campaignId = currentCampaignId.orEmpty()
        val fragment = ZoneFragment.newInstance(zone, campaignId, currentCampaignResolution)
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

        if (existingFragment != null && existingFragment.isAdded) {
            Log.d(TAG, "DownloadFragment already exists, adding new downloads")
            existingFragment.addNewDownloads(mediaItems)
        } else {
            val fragment = DownloadFragment.newInstance(mediaItems.map { it })

            fragment.setListener(object : OnDownloadsCompleteListener {
                override fun onDownloadsComplete() = playerViewModel.startSignage()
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

    @androidx.media3.common.util.UnstableApi
    override fun onDestroy() {
        super.onDestroy()
        // SGX-040: Release all pooled ExoPlayers when activity is destroyed
        // to prevent hardware MediaCodec leaks
        com.signagex.ai.ui.fragments.exoplayer.ExoPlayerPool.releaseAll()
        Log.d("PlayerActivity", "onDestroy — ExoPlayerPool released")
    }

}
