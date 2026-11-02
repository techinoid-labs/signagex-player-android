package com.signagex.ai.data.settings

import android.content.Context
import android.util.Log
import com.signagex.ai.domain.OffHoursContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Local copy of the content shown outside working hours.
 *
 * Off-hours often means the shop's network is off too, so the item is downloaded once and
 * played from disk; a stale copy is replaced only when the CMS points at a different item.
 */
object OffHoursMedia {
    private const val TAG = "OffHoursMedia"
    private const val DIR = "offhours"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    fun isVideo(content: OffHoursContent?): Boolean =
        content?.kind?.startsWith("video", ignoreCase = true) == true

    private fun fileFor(context: Context, content: OffHoursContent): File {
        val ext = content.url?.substringBefore('?')?.substringAfterLast('.', "")
            ?.takeIf { it.length in 2..5 } ?: if (isVideo(content)) "mp4" else "img"
        val id = (content.id ?: content.url.hashCode().toString()).replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(File(context.filesDir, DIR), "$id.$ext")
    }

    /** The local file, downloading it first if needed. Null when it cannot be had right now. */
    suspend fun localFile(context: Context, content: OffHoursContent?): File? = withContext(Dispatchers.IO) {
        val url = content?.url?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return@withContext null
        val target = fileFor(context, content)
        if (target.exists() && target.length() > 0) return@withContext target

        target.parentFile?.let { dir ->
            dir.mkdirs()
            // One item at a time: drop copies of whatever was configured before.
            dir.listFiles()?.filter { it != target }?.forEach { it.delete() }
        }
        val partial = File(target.path + ".part")
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "download failed: HTTP ${response.code}")
                    return@withContext null
                }
                response.body?.byteStream()?.use { input ->
                    partial.outputStream().use { input.copyTo(it) }
                } ?: return@withContext null
            }
            if (!partial.renameTo(target)) return@withContext null
            Log.i(TAG, "off-hours content cached (${target.length()} bytes)")
            target
        } catch (e: Exception) {
            Log.w(TAG, "download failed: ${e.message}")
            partial.delete()
            null
        }
    }
}
