package com.signagex.ai.data.settings

import android.content.Context
import android.util.Log
import com.signagex.ai.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Settings → "Automatically apply available app updates".
 *
 * Asks `player-releases/latest?platform=android`, and when it names a newer version than this
 * build, downloads the APK, checks it against the published sha256 and installs it silently
 * with `pm install` through root. Installing kills this process; BootReceiver reopens the
 * player on MY_PACKAGE_REPLACED. Without root a silent install is impossible, so nothing is
 * downloaded.
 *
 * Opting a screen in is the rollout control: publishing a release only reaches the screens
 * whose Player Configuration has this switched on.
 */
object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val PLATFORM = "android"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    /** "1.0.13" vs "1.0.9" → positive. Non-numeric parts compare as 0. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").split('.', '-', '+').map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").split('.', '-', '+').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    suspend fun checkAndInstall(context: Context): Unit = withContext(Dispatchers.IO) {
        if (PlayerConfig.current.apply_app_updates != true) return@withContext
        try {
            val latest = fetchLatest() ?: return@withContext
            val version = latest.optString("version")
            if (version.isBlank() || compareVersions(version, BuildConfig.VERSION_NAME) <= 0) {
                Log.d(TAG, "up to date (${BuildConfig.VERSION_NAME}, latest $version)")
                return@withContext
            }
            if (!hasRoot()) {
                Log.i(TAG, "update $version available, but silent install needs root")
                return@withContext
            }
            val apk = download(context, latest.optString("downloadUrl"), latest.optString("sha256")) ?: return@withContext
            Log.i(TAG, "installing $version over ${BuildConfig.VERSION_NAME}")
            install(context, apk)
        } catch (e: Exception) {
            Log.w(TAG, "update check failed: ${e.message}")
        }
    }

    private fun fetchLatest(): JSONObject? {
        val url = "${BuildConfig.BASE_URL}player-releases/latest?platform=$PLATFORM"
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            // 404: no Android release has been published yet.
            if (!response.isSuccessful) {
                Log.i(TAG, "no release available (HTTP ${response.code})")
                return null
            }
            return JSONObject(response.body?.string() ?: return null)
        }
    }

    private fun download(context: Context, url: String, sha256: String): File? {
        if (!url.startsWith("http")) return null
        val target = File(context.cacheDir, "update.apk")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.byteStream()?.use { input -> target.outputStream().use { input.copyTo(it) } }
                ?: return null
        }
        if (sha256.isNotBlank() && !sha256.equals(sha256Of(target), ignoreCase = true)) {
            Log.e(TAG, "downloaded APK does not match the published sha256 — not installing")
            target.delete()
            return null
        }
        return target
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hasRoot(): Boolean = com.signagex.ai.data.ShellExecutor.run("id")

    private fun install(context: Context, apk: File) {
        // pm cannot read app-private storage, so the file is staged in /data/local/tmp.
        val staged = "/data/local/tmp/signagex-update.apk"
        val process = Runtime.getRuntime().exec("su")
        DataOutputStream(process.outputStream).use { shell ->
            shell.writeBytes("cp '${apk.absolutePath}' $staged && chmod 644 $staged\n")
            shell.writeBytes("pm install -r $staged\n")
            shell.writeBytes("rm -f $staged\n")
            shell.writeBytes("exit\n")
            shell.flush()
        }
        process.waitFor()
    }
}
