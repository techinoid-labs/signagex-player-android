package com.signagex.ai.data.remote

import android.content.Context
import android.content.Intent
import com.signagex.ai.data.screencapture.CaptureProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object RemoteRecovery {
    @Volatile var playerForeground = false
    val deviceBootId: String? by lazy { try { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().takeIf { it.length in 20..64 } } catch (_: Exception) { null } }
    fun command(action: String): String = when (action) {
        "resume_player" -> "am start -n com.signagex.ai/.ui.player.PlayerActivity"
        // Detach a root-owned job before stopping our own process. No user text enters these commands.
        "restart_player" -> "(sleep 2; am force-stop com.signagex.ai; am start -n com.signagex.ai/.ui.player.PlayerActivity) >/dev/null 2>&1 &"
        "reboot_device" -> "(sleep 2; reboot) >/dev/null 2>&1 &"
        else -> error("unsupported_recovery")
    }
    suspend fun execute(context: Context, action: String, rooted: Boolean): String {
        if (rooted) {
            return try {
                val exit = CaptureProcess.run(ProcessBuilder("su", "-c", command(action)).start(), 2500)
                if (exit == 0) "scheduled" else "permission_required"
            } catch (_: Exception) { "recovery_unconfirmed" }
        }
        if (action != "resume_player") return "permission_required"
        return withContext(Dispatchers.Main) {
            try {
                context.startActivity(Intent(context, com.signagex.ai.ui.player.PlayerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                "scheduled"
            } catch (_: Exception) { "permission_required" }
        }
    }
}
