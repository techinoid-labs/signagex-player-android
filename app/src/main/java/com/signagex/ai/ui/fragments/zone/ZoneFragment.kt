package com.signagex.ai.ui.fragments.zone

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.signagex.ai.FragmentFactory
import com.signagex.ai.FragmentFactory.MEDIA_TYPE_CAMPAIGN
import com.signagex.ai.FragmentFactory.NESTED_CAMPAIGN
import com.signagex.ai.R
import com.signagex.ai.adslot.playback.AdSlotPlayDecision
import com.signagex.ai.adslot.playback.AdSlotPlaybackCoordinator
import com.signagex.ai.adslot.playback.ResolvedAdPlay
import com.signagex.ai.adslot.pop.ProofOfPlayRepository
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.playlist.IPlaylistController
import com.signagex.ai.playlist.MediaPlaylist
import com.signagex.ai.playlist.ZoneManager.nestedFrameLayout
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.ui.player.PlayerActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class ZoneFragment : Fragment(), IPlaylistController {

    @Inject lateinit var adSlotCoordinator: AdSlotPlaybackCoordinator
    @Inject lateinit var proofOfPlayRepository: ProofOfPlayRepository

    private lateinit var mainFrameLayout: FrameLayout
    private lateinit var mMediaPlaylist: MediaPlaylist

    private var durationJob: Job? = null
    private lateinit var mParentCampaign: CampaignZone
    private var layoutCampaignId: String? = null
    private var pendingAdPlay: ResolvedAdPlay? = null
    private var mCampaignResolution: Resolution = Resolution(1280, 720)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_zone, container, false)
        mainFrameLayout = view.findViewById(R.id.mainFrameLayout)

        mMediaPlaylist = MediaPlaylist()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        layoutCampaignId = requireArguments().getString(ARG_CAMPAIGN_ID)
        mCampaignResolution = requireArguments().getSerializable(ARG_CAMPAIGN_RESOLUTION) as? Resolution
            ?: Resolution(1280, 720)
        val campaignZone = requireArguments()[ARG_MESSAGE] as CampaignZone?

        campaignZone?.let { handeZone(it) }
    }

    override fun onStop() {
        super.onStop()
        durationJob?.cancel()
        removeAllFragments(childFragmentManager)
    }

    private fun handeZone(campaignZone: CampaignZone) {

        if (campaignZone.mediaItems.isEmpty()) {
            Log.w(TAG, "empty media items")
            return
        }
        this.mParentCampaign = campaignZone
        mMediaPlaylist.initMediaPlaylist(campaignZone.mediaItems)

        Log.d(TAG, "zoneFragment handle zone ${mMediaPlaylist.getMediaItemSize()}")

        playNextMedia(campaignZone)
    }

    private fun playNextMedia(parentCampaign: CampaignZone) {
        val playlistSize = mMediaPlaylist.getMediaItemSize()
        if (playlistSize == 0) {
            Log.w(TAG, "empty playlist, nothing to play")
            return
        }

        var skippedCount = 0
        while (skippedCount < playlistSize) {
            val mediaItem = mMediaPlaylist.getNextMedia()
            removeAllFragments(childFragmentManager)
            pendingAdPlay = null

            if (mediaItem.mediaType == NESTED_CAMPAIGN || mediaItem.mediaType == MEDIA_TYPE_CAMPAIGN) {
                handleNestedZones(mediaItem.zones.orEmpty(), parentCampaign)
                return
            }

            val zoneName = "Zone ${parentCampaign.id}"
            when (
                val decision = adSlotCoordinator.prepare(
                    media = mediaItem,
                    zoneId = parentCampaign.id,
                    layoutCampaignId = layoutCampaignId,
                    zoneName = zoneName,
                )
            ) {
                is AdSlotPlayDecision.Skipped -> {
                    Log.d(TAG, "ad slot skipped (${mediaItem.id}), trying next item")
                    skippedCount++
                }
                is AdSlotPlayDecision.Allowed -> {
                    val play = decision.play
                    pendingAdPlay = play
                    loadFragment(play.resolvedMedia)
                    val duration = if (playlistSize == 1) {
                        Int.MAX_VALUE
                    } else {
                        play.durationSeconds
                    }
                    setDuration(duration, parentCampaign)
                    return
                }
                is AdSlotPlayDecision.NotAdSlot -> {
                    loadFragment(mediaItem)
                    val duration = if (playlistSize == 1) {
                        Int.MAX_VALUE
                    } else {
                        mediaItem.settings?.duration ?: 10
                    }
                    setDuration(duration, parentCampaign)
                    return
                }
            }
        }

        Log.w(TAG, "all media skipped or unavailable in zone ${parentCampaign.id}")
    }

    private fun setDuration(duration: Int, parentCampaign: CampaignZone) {
        durationJob?.cancel()

        // Int.MAX_VALUE means "play forever" (single-item playlist).
        // No timer needed — just keep the current content displayed.
        if (duration == Int.MAX_VALUE) return

        durationJob = CoroutineScope(Dispatchers.IO).launch {
            delay(duration * 1000L)
            Log.d(TAG, "display next frame !!!!")
            withContext(Dispatchers.Main) {
                pendingAdPlay?.let { proofOfPlayRepository.recordCompletedPlay(it) }
                pendingAdPlay = null
                playNextMedia(parentCampaign = parentCampaign)
            }
        }
    }

    private fun loadFragment(mediaItem: MediaItem) {
        val fragment = FragmentFactory.create(mediaItem)

        fragment?.let { displayFragment(fragment) }
        Log.d(TAG, "media path ${mediaItem.mediaUrl}")

    }

    private fun displayFragment(fragment: BaseFragment) {
        fragment.addPlaylistController(this)
        childFragmentManager.beginTransaction().replace(R.id.mainFrameLayout, fragment).commit()
    }

    /**
     * SGX-041: Stagger nested zone creation to prevent simultaneous MediaCodec allocation.
     * Previously all zones were created at once → 3+ ExoPlayers initialized simultaneously → OOM.
     * Now we create zones one at a time with 500ms delay between each, giving the system
     * time to stabilize memory after each MediaCodec allocation.
     */
    private fun handleNestedZones(nestedZones: List<CampaignZone>, parentCampaign: CampaignZone) {
        if (nestedZones.isEmpty()) {
            Log.w(TAG, "nested zones empty found !!")
            return
        }

        // Derive the nested campaign's canvas dimensions from the bounding box of all its zones
        val nestedCampaignWidth = nestedZones.maxOf { it.x + it.width }
        val nestedCampaignHeight = nestedZones.maxOf { it.y + it.height }

        Log.d(TAG, "handleNestedZones: ${nestedZones.size} zones, " +
                "nested canvas=${nestedCampaignWidth}x${nestedCampaignHeight}, " +
                "parent campaign res=${mCampaignResolution.width}x${mCampaignResolution.height}")

        // SGX-041: Sort zones — non-video first (images/webviews are lighter on memory),
        // then videos last (they allocate MediaCodec decoders).
        val sortedZones = nestedZones.sortedBy { zone ->
            val hasVideo = zone.mediaItems.any { item ->
                item.mediaType == "video" || item.mediaType == "video/mp4" ||
                item.mediaType == "video/mov" || item.mediaType == "video/mkv"
            }
            if (hasVideo) 1 else 0  // Non-video first
        }

        // Create zone layouts immediately (they're just FrameLayouts — no memory cost)
        val zoneLayouts = sortedZones.map { zone ->
            val zoneLayout = nestedFrameLayout(
                parentCampaign,
                zone,
                requireContext(),
                mCampaignResolution,
                nestedCampaignWidth,
                nestedCampaignHeight,
            )
            mainFrameLayout.addView(zoneLayout)
            Pair(zone, zoneLayout.id)
        }

        // SGX-041: Stagger fragment loading with 500ms delay between each
        val staggerDelay = 500L
        zoneLayouts.forEachIndexed { index, (zone, layoutId) ->
            val delayMs = index * staggerDelay
            if (delayMs == 0L) {
                // First zone loads immediately
                (activity as? PlayerActivity)?.loadZoneFragment(zone, layoutId)
                Log.d(TAG, "Loaded nested zone ${zone.id} immediately (${zone.mediaItems.firstOrNull()?.mediaType ?: "empty"})")
            } else {
                // Subsequent zones are delayed
                CoroutineScope(Dispatchers.Main).launch {
                    delay(delayMs)
                    if (isAdded && activity != null) {
                        (activity as? PlayerActivity)?.loadZoneFragment(zone, layoutId)
                        Log.d(TAG, "Loaded nested zone ${zone.id} after ${delayMs}ms delay (${zone.mediaItems.firstOrNull()?.mediaType ?: "empty"})")
                    }
                }
            }
        }
    }

    private fun removeAllFragments(fragmentManager: FragmentManager) {
        val fragment = fragmentManager.findFragmentById(R.id.mainFrameLayout)
        val fragmentTransaction = fragmentManager.beginTransaction()

        if (fragment != null) fragmentTransaction.remove(fragment)
        fragmentTransaction.commitAllowingStateLoss()
    }

    companion object {
        private const val ARG_MESSAGE = "message"
        private const val ARG_CAMPAIGN_ID = "campaign_id"
        private const val ARG_CAMPAIGN_RESOLUTION = "campaign_resolution"
        const val TAG = "ZoneFragment"

        fun newInstance(
            campaignZone: CampaignZone,
            campaignId: String,
            campaignResolution: Resolution? = null,
        ): ZoneFragment {
            val fragment = ZoneFragment()
            val args = Bundle()
            args.putSerializable(ARG_MESSAGE, campaignZone)
            args.putString(ARG_CAMPAIGN_ID, campaignId)
            campaignResolution?.let { args.putSerializable(ARG_CAMPAIGN_RESOLUTION, it) }
            fragment.arguments = args
            return fragment
        }
    }

    override fun nextMedia() {
        Log.d(TAG, "use this method when any error or exception occurs in the fragment")
        pendingAdPlay?.let { play ->
            proofOfPlayRepository.recordFailedPlay(play, errorMessage = "playback_interrupted")
            pendingAdPlay = null
        }
    }
}
