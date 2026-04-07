package com.signagex.ai.networks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.util.Log
import com.signagex.ai.ui.player.PlayerViewModel


class NetworkReceiver(private val playerViewModel: PlayerViewModel) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        Log.d("NetworkReceiver", "OnReceive called")
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val networkInfo = connectivityManager.activeNetworkInfo
        Log.d("NetworkReceiver", "NetworkInfo: $networkInfo")

        if (networkInfo != null && networkInfo.isConnected) {
            Log.d("NetworkReceiver", "Internet is connected")
            playerViewModel.startSignage()
            Log.d("NetworkReceiver", "Triggering UI update for internet connected")

        } else {
            Log.d("NetworkReceiver", "Internet is disconnected")
            Log.d("NetworkReceiver", "Triggering UI update for internet disconnected")
            playerViewModel._uiManager.postValue(PlayerViewModel.UIManager.ConnectingScreen)
        }
    }
}
