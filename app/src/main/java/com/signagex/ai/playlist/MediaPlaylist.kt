package com.signagex.ai.playlist

import com.signagex.ai.domain.model.common.MediaItem

class MediaPlaylist {
    private var mediaPointer = -1

    private val TAG = "MediaPlaylist"

    private val mediaPlaylist = mutableListOf<(MediaItem)>()

    // Rewind all pointers to initial position (-1)
    fun initMediaPlaylist(mediaItems: List<MediaItem>) {
        mediaPlaylist.clear()
        mediaPlaylist.addAll(mediaItems)
        mediaPointer = -1
    }

    fun getMediaItemSize(): Int {
        return mediaPlaylist.size
    }


    fun getNextMedia(): MediaItem {
        mediaPointer = getMediaPointer()
        return mediaPlaylist[mediaPointer]
    }

    private fun getMediaPointer(): Int {
        return (mediaPointer + 1) % mediaPlaylist.size
    }
}

