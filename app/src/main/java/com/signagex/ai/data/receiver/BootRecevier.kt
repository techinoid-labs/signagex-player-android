package com.signagex.ai.data.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.signagex.ai.ui.activity.LandingActivity


class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.e(TAG, "----BootReceiver---")

        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.e(TAG, "----BOOT_COMPLETED---")
            val intent2 = Intent(context, LandingActivity::class.java)
            intent2.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent2)
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}

