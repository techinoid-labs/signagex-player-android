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
import com.signagex.ai.R
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.playlist.IPlaylistController
import com.signagex.ai.playlist.MediaPlaylist
import com.signagex.ai.ui.fragments.BaseFragment
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job

@AndroidEntryPoint
class CompositionFragment : Fragment(), IPlaylistController {

    private lateinit var mainFrameLayout: FrameLayout
    private lateinit var mMediaPlaylist: MediaPlaylist

    private var durationJob: Job? = null
    private lateinit var mParentCampaign: CampaignZone

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_zone, container, false)
        mainFrameLayout = view.findViewById(R.id.mainFrameLayout)

        mainFrameLayout.setBackgroundColor(android.graphics.Color.parseColor("#ffffff"))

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
    }

    private fun handeZone(campaignZone: CampaignZone) {
        Log.d(TAG, "handle zone $campaignZone")

        this.mParentCampaign = campaignZone
        mMediaPlaylist.initMediaPlaylist(campaignZone.mediaItems)
        val mediaItem = mMediaPlaylist.getNextMedia()
        loadFragment(mediaItem)
    }

    private fun loadFragment(mediaItem: MediaItem) {
        val fragment = FragmentFactory.create(mediaItem)
        Log.d(TAG, "loadFragment: ${mediaItem.mediaType}")
        fragment?.let { displayFragment(fragment) }
    }

    private fun displayFragment(fragment: BaseFragment) {
        fragment.addPlaylistController(this)
        childFragmentManager.beginTransaction().replace(R.id.mainFrameLayout, fragment).commit()
    }

    private fun removeAllFragments(fragmentManager: FragmentManager) {
        val fragment = fragmentManager.findFragmentById(R.id.mainFrameLayout)
        val fragmentTransaction = fragmentManager.beginTransaction()

        if (fragment != null) fragmentTransaction.remove(fragment)
        fragmentTransaction.commitAllowingStateLoss()
    }

    companion object {
        private const val ARG_MESSAGE = "message"
        const val TAG = "CompositionFragment"

        fun newInstance(campaignZone: CampaignZone): CompositionFragment {
            val fragment = CompositionFragment()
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
