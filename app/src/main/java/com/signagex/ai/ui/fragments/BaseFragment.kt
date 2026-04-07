package com.signagex.ai.ui.fragments

import android.os.Bundle
import android.view.View
import androidx.annotation.CallSuper
import androidx.fragment.app.Fragment
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.playlist.IPlaylistController
import com.signagex.ai.playlist.CampaignCycler
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.utils.LogQueueManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
abstract class BaseFragment : Fragment() {
    @Inject
    lateinit var logManager: LogQueueManager

    @Inject
    lateinit var mPref: SharedPrefsHelper

    @Inject
    lateinit var mPlaylist: CampaignCycler

    var media: MediaItem? = null

    private var playlistController: IPlaylistController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (arguments != null) media = requireArguments()[EXTRA_MEDIA] as MediaItem?

    }

    @CallSuper
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
    }

    fun addPlaylistController(controller: IPlaylistController?) {
        playlistController = controller
    }

    fun playNextMedia() {
        media?.let { playlistController?.nextMedia() }
    }

    companion object {
        const val EXTRA_MEDIA = " "
    }
}
