package com.signagex.ai.data.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.signagex.ai.data.downloader.DownloadManagerHelper

/**
 * SGX-057: promotes finished downloads no matter what is on screen.
 *
 * `DownloadFragment` already listens for `ACTION_DOWNLOAD_COMPLETE`, but that receiver dies
 * with the fragment — and the fragment is torn down the moment playback starts. Anything that
 * finished downloading after that point kept its `.part` name, so the renderer could not find
 * the file and drew an empty zone while the campaign happily "played". Declared in the
 * manifest, this one survives the fragment, the activity and the process.
 *
 * The sweep is driven by the system DownloadManager's own rows, so this receiver does not
 * need to know which download the broadcast is about.
 */
class DownloadCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        if (intent?.action != android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE) return

        try {
            val promoted = DownloadManagerHelper.sweepCompletedDownloads(ctx)
            if (promoted > 0) {
                Log.i(TAG, "Promoted $promoted completed download(s) outside the download screen")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling download completion: ${e.message}", e)
        }
    }

    private companion object {
        const val TAG = "DownloadCompleteReceiver"
    }
}
