package com.signagex.ai.data.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.signagex.ai.data.service.MqttClientService
import com.signagex.ai.ui.activity.LandingActivity
import java.io.DataOutputStream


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

            // SGX-047: Enable ADB over TCP on port 5555 if device is rooted.
            // After reboot, ADB TCP port is disabled by default — this re-enables it.
            enableAdbOverTcp()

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

    /**
     * SGX-047: Enable ADB over TCP on port 5555 using root shell.
     * Runs on a background thread to avoid blocking the BroadcastReceiver.
     * Only executes if the device has root access (su binary available).
     */
    private fun enableAdbOverTcp() {
        Thread {
            var process: Process? = null
            var outputStream: DataOutputStream? = null
            try {
                process = Runtime.getRuntime().exec("su")
                outputStream = DataOutputStream(process.outputStream)
                outputStream.writeBytes("setprop service.adb.tcp.port 5555\n")
                outputStream.writeBytes("stop adbd\n")
                outputStream.writeBytes("start adbd\n")
                outputStream.writeBytes("exit\n")
                outputStream.flush()
                process.waitFor()
                if (process.exitValue() == 0) {
                    Log.i(TAG, "ADB over TCP enabled on port 5555 (rooted device)")
                } else {
                    Log.w(TAG, "ADB over TCP command failed with exit code: ${process.exitValue()}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Device is not rooted or ADB TCP enable failed: ${e.message}")
            } finally {
                try { outputStream?.close() } catch (_: Exception) {}
                try { process?.inputStream?.close() } catch (_: Exception) {}
                try { process?.errorStream?.close() } catch (_: Exception) {}
                try { process?.outputStream?.close() } catch (_: Exception) {}
            }
        }.start()
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
