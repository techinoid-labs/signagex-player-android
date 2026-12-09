package com.signagex.ai.data.downloader

import java.net.URLDecoder

/**
 * The Device Events line for a file a download pass could not fetch (December contract C5): it
 * names the file and says what happens next, as on Linux and Windows. Android plays media only
 * from its own copies, so a missing file is not streamed meanwhile: the line says so. Android
 * receives playlists inside `publish_campaign`, so every line uses the campaign wording.
 */
object DownloadFailureLine {

    /** At most this many lines per pass, so one broken campaign cannot flood Device Events. */
    const val MAX_LINES = 10

    private val UUID_PREFIXES =
        Regex("^(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}[-_]?)+")

    /** The last segment of [url], decoded, without the id prefixes storage adds; null if empty. */
    fun readableName(url: String): String? {
        val last = url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
        val decoded = try {
            URLDecoder.decode(last.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            last
        }
        return decoded.replaceFirst(UUID_PREFIXES, "").trim().ifEmpty { null }
    }

    fun campaign(url: String): String =
        "A file could not be downloaded: ${quoted(url)}. The screen cannot play it meanwhile and " +
            "tries the download again at the next update."

    private fun quoted(url: String): String = readableName(url)?.let { "\"$it\"" } ?: "a media file"
}
