package com.signagex.ai.utils

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * SGX-050: One place for every timestamp that leaves the player.
 *
 * The old code did `put("last_seen", Date(...))` — org.json has no Date support, so it
 * fell back to Date.toString() and shipped "Thu Aug 27 16:19:46 GMT+05:00 2026", which is
 * locale- and timezone-dependent and not parseable by any standard backend deserializer.
 *
 * Every NEW timestamp field uses [iso] (ISO-8601, UTC, millisecond precision). The legacy
 * `last_seen` key is deliberately left untouched so a backend that already parses the old
 * format does not break; `last_seen_at` carries the same instant in the correct format.
 */
object TimeFormats {

    private val isoFormat: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    /** ISO-8601 UTC, e.g. `2026-08-27T11:19:46.123Z`. */
    fun iso(epochMillis: Long): String = isoFormat.format(Date(epochMillis))

    /** ISO-8601 UTC for [epochMillis], or null when the timestamp was never set. */
    fun isoOrNull(epochMillis: Long?): String? =
        if (epochMillis == null || epochMillis <= 0L) null else iso(epochMillis)

    fun nowIso(): String = iso(System.currentTimeMillis())
}
