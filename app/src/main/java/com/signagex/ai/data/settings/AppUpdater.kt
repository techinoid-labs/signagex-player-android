package com.signagex.ai.data.settings

import android.content.Context
import android.util.Log
import com.signagex.ai.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import android.content.pm.PackageManager
import android.util.Base64
import com.signagex.ai.data.remote.RemoteCrypto
import com.signagex.ai.data.ShellExecutor
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicBoolean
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

    /** An automatic update was found but held by the download policy (S26-S28). */
    @Volatile var waitingForDownloads = false

    private val client by lazy {
        OkHttpClient.Builder()
            .followSslRedirects(false)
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

    private val busy = AtomicBoolean(false)
    private fun prefs(context: Context) = context.getSharedPreferences("direct_ota", Context.MODE_PRIVATE)

    // Read the package that Android actually installed. Kotlin can inline an older
    // BuildConfig.VERSION_NAME across incremental release builds.
    private fun installedVersion(context: Context): String =
        checkNotNull(context.packageManager.getPackageInfo(context.packageName, 0).versionName)

    fun report(context: Context, code: String, rooted: Boolean, identity: RemoteCrypto): JSONObject {
        val state = prefs(context)
        val version = installedVersion(context)
        val phase = if (state.getString("target", "") == version) "updated" else state.getString("phase", "")
        val data = JSONObject().put("protocol", "android_ota_v1").put("version", version).put("player", code)
            .put("supported", rooted && BuildConfig.REMOTE_VIEW_PUBLIC_KEY.isNotBlank())
            .put("job", state.getString("job", "")).put("phase", phase).toString()
        return JSONObject().put("data", data).put("signature", identity.sign(data)).put("key", identity.publicKey())
    }

    fun receive(context: Context, envelope: JSONObject, code: String, identity: RemoteCrypto, notify: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        var accepted = false
        val state = prefs(context)
        try {
            val data = envelope.getString("data")
            require(data.length <= 8192)
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(BuildConfig.REMOTE_VIEW_PUBLIC_KEY, Base64.DEFAULT))))
            verifier.update(data.toByteArray(Charsets.UTF_8))
            require(verifier.verify(Base64.decode(envelope.getString("signature"), Base64.DEFAULT)))
            val release = JSONObject(data)
            val issued = release.getLong("issued")
            require(release.getString("protocol") == "android_ota_v1" && release.getString("player") == code)
            require(release.getString("key") == identity.publicKey())
            require(issued in (System.currentTimeMillis() - 60000)..(System.currentTimeMillis() + 5000))
            require(issued > state.getLong("issued", 0))
            val version = release.getString("version")
            require(compareVersions(version, installedVersion(context)) > 0 && hasRoot())
            check(state.edit().putLong("issued", issued).putString("job", release.getString("job"))
                .putString("target", version).putString("phase", "downloading").commit())
            accepted = true
            notify()
            applyRelease(context, release) {
                check(state.edit().putString("phase", "installing").commit())
                notify()
            }
        } catch (e: Exception) {
            if (accepted) {
                state.edit().putString("phase", "failed").commit()
                notify()
            }
            Log.w(TAG, "OTA command rejected or failed: ${e.javaClass.simpleName}")
        } finally {
            busy.set(false)
        }
    }

    suspend fun checkAndInstall(context: Context): Unit = withContext(Dispatchers.IO) {
        if (PlayerConfig.current.apply_app_updates != true || !busy.compareAndSet(false, true)) return@withContext
        try {
            val release = fetchLatest() ?: return@withContext
            val latest = release.getString("version")
            val installed = installedVersion(context)
            val newer = compareVersions(latest, installed) > 0
            Log.i(TAG, "auto-update check: latest $latest, installed $installed${if (newer) " — updating" else " — up to date"}")
            if (!newer || !hasRoot()) return@withContext
            // Connectivity: new downloads only when allowed (download window, network, data
            // saving). The update waits; the player checks again once downloads are allowed.
            if (!PlayerConfig.downloadsAllowed(context)) {
                waitingForDownloads = true
                Log.i(TAG, "update $latest waits: downloads are not allowed now")
                return@withContext
            }
            waitingForDownloads = false
            applyRelease(context, release)
        } catch (e: Exception) {
            Log.w(TAG, "Automatic update failed: ${e.javaClass.simpleName}")
        } finally {
            busy.set(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyRelease(context: Context, release: JSONObject, onVerified: () -> Unit = {}) {
        val url = release.getString("downloadUrl")
        val digest = release.getString("sha256")
        require(url.startsWith("https://") && digest.matches(Regex("[a-fA-F0-9]{64}")))
        val apk = File(context.cacheDir, "direct-ota.apk")
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.isSuccessful)
                val body = checkNotNull(response.body)
                val limit = 256L * 1024 * 1024
                require(body.contentLength() <= limit)
                body.byteStream().use { input -> apk.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= limit)
                        output.write(buffer, 0, count)
                    }
                } }
            }
            require(digest.equals(sha256Of(apk), true))
            val pm = context.packageManager
            val candidate = requireNotNull(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES))
            val current = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            require(candidate.packageName == current.packageName && candidate.versionCode > current.versionCode)
            require(candidate.versionName == release.getString("version"))
            val signers = current.signatures.orEmpty().toSet()
            require(signers.isNotEmpty() && signers == candidate.signatures.orEmpty().toSet())
            onVerified()
            // pm on older Rockchip firmware reads APKs from a shell-accessible directory.
            val stage = "/data/local/tmp/signagex-${java.util.UUID.randomUUID()}"
            check(ShellExecutor.run("umask 077; mkdir '$stage' && (cp '${apk.path}' '$stage/update.apk' && chmod 755 '$stage' && chmod 644 '$stage/update.apk' && pm install -r '$stage/update.apk'); result=\$?; rm -f '$stage/update.apk'; rmdir '$stage'; exit \$result"))
        } finally {
            apk.delete()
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

    private fun hasRoot() = ShellExecutor.run("test \"$(id -u)\" = 0")
}
