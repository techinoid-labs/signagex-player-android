package com.signagex.ai.networks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.util.Log
import com.signagex.ai.ui.player.PlayerViewModel


/**
 * What the screen does when the device's network goes or comes back.
 *
 * Before, losing the network always replaced what was playing with the full-screen "connecting"
 * page, and getting it back always restarted playback from the start. A screen with content on it
 * went dark for as long as the network was down (and an offline boot never showed its content:
 * registering this receiver delivers the current "no network" state right after playback starts).
 * Now it plays on offline, as the Linux, Windows and Tizen players do; MQTT reconnects by itself
 * and anything published meanwhile arrives then.
 */
object ConnectivityUi {
    /**
     * Network lost: the "connecting" page only when there is nothing to play. A screen stopped by
     * the CMS keeps its stopped page (contract C4).
     */
    fun showConnecting(paired: Boolean, hasPlaylist: Boolean, stopped: Boolean = false): Boolean =
        !stopped && (!paired || !hasPlaylist)

    /**
     * Network back: start playback when the "connecting" page is what the screen shows, or when
     * nothing could be playing anyway (not paired, no playlist: as before). A screen playing its
     * content is left alone instead of restarting from the first item.
     */
    fun restartPlayback(showingConnecting: Boolean, paired: Boolean, hasPlaylist: Boolean, stopped: Boolean = false): Boolean =
        !stopped && (showingConnecting || !paired || !hasPlaylist)
}

class NetworkReceiver(private val playerViewModel: PlayerViewModel) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val networkInfo = connectivityManager.activeNetworkInfo

        if (networkInfo != null && networkInfo.isConnected) {
            if (ConnectivityUi.restartPlayback(
                    playerViewModel.isShowingConnecting(),
                    playerViewModel.isPaired(),
                    playerViewModel.hasCachedPlaylist(),
                    // Stopped by the CMS: stays stopped; the player/connection poll resumes it.
                    stopped = playerViewModel.isShowingStopped(),
                )
            ) {
                Log.i(TAG, "network back: starting playback")
                playerViewModel.startSignage()
            } else {
                Log.i(TAG, "network back: playback left alone")
            }
        } else if (ConnectivityUi.showConnecting(playerViewModel.isPaired(), playerViewModel.hasCachedPlaylist(), playerViewModel.isShowingStopped())) {
            Log.i(TAG, "network lost with nothing to play: showing the connecting page")
            playerViewModel.showConnectingScreen()
        } else {
            Log.i(TAG, "network lost: playing on with the content on the screen")
        }
    }

    private companion object {
        const val TAG = "NetworkReceiver"
    }
}
