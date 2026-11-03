package com.signagex.ai.data.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.ui.activity.LandingActivity


class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.e(TAG, "----BootReceiver---")

        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // Installing an update killed the player; a signage screen must come straight back.
            Log.i(TAG, "player updated — relaunching")
            startPlayer(context)
            return
        }

        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.e(TAG, "----BOOT_COMPLETED---")
            com.signagex.ai.data.diagnostics.ConnectivityHistory.bootCompleted()

            // SGX-046: Start MQTT service directly on boot for reliable connectivity.
            // Previously only LandingActivity was started — if its flow was slow or interrupted,
            // the MQTT service would never start and the device stayed offline.
            try {
                val serviceIntent = Intent(context, MqttClientService::class.java)
                serviceIntent.putExtra("just_start", true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
                Log.i(TAG, "MqttClientService started from BootReceiver")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start MqttClientService from BootReceiver", e)
            }

            // Settings → "Automatically start app when device is booting up". The service above
            // still starts either way, so the CMS can reach, update and reboot the screen.
            if (!com.signagex.ai.data.settings.PlayerConfig.launchOnBoot(context)) {
                Log.i(TAG, "launch on boot disabled in Player Configuration — not opening the player")
                return
            }
            val intent2 = Intent(context, LandingActivity::class.java)
            intent2.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent2)
        }
    }

    private fun startPlayer(context: Context) {
        try {
            val serviceIntent = Intent(context, MqttClientService::class.java).putExtra("just_start", true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(serviceIntent)
            else context.startService(serviceIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MqttClientService after update", e)
        }
        context.startActivity(
            Intent(context, LandingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
