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
import com.signagex.ai.domain.model.campaign.CampaignZone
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

@AndroidEntryPoint
class ZoneFragment : Fragment(), IPlaylistController {

    private lateinit var mainFrameLayout: FrameLayout
    private lateinit var mMediaPlaylist: MediaPlaylist

    private var durationJob: Job? = null
    private lateinit var mParentCampaign: CampaignZone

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
        val mediaItem = mMediaPlaylist.getNextMedia()
        removeAllFragments(childFragmentManager)

        if (mediaItem.mediaType == NESTED_CAMPAIGN || mediaItem.mediaType == MEDIA_TYPE_CAMPAIGN) {
            handleNestedZones(mediaItem.zones, parentCampaign)
        } else {
            loadFragment(mediaItem)
            if (mMediaPlaylist.getMediaItemSize() == 1) {
                setDuration(Int.MAX_VALUE)
            } else {
                setDuration(mediaItem.settings.duration)
            }
        }

    }

    private fun setDuration(duration: Int) {
        durationJob?.cancel()

        durationJob = CoroutineScope(Dispatchers.IO).launch {
            delay(duration * 1000L)
            Log.d(TAG, "display next frame !!!!")
            withContext(Dispatchers.Main) { playNextMedia(parentCampaign = mParentCampaign) }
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

    private fun handleNestedZones(nestedZones: List<CampaignZone>, parentCampaign: CampaignZone) {
        if (nestedZones == null || nestedZones.isEmpty()) {
            Log.w(TAG, "nested zones empty found !!")
            return
        }

        for (zone in nestedZones) {
            val zoneLayout = nestedFrameLayout(parentCampaign, zone, requireContext())
            mainFrameLayout.addView(zoneLayout)

            (activity as PlayerActivity).loadZoneFragment(zone, zoneLayout.id)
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
        const val TAG = "ZoneFragment"

        fun newInstance(campaignZone: CampaignZone): ZoneFragment {
            val fragment = ZoneFragment()
            val args = Bundle()
            args.putSerializable(ARG_MESSAGE, campaignZone)
            fragment.arguments = args
            return fragment
        }
    }

    override fun nextMedia() {
        Log.d(TAG, "use this method when any error or exception occurs in the fragment")
    }
}
