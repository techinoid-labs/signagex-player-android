package com.signagex.ai.data.mqtt

import com.signagex.ai.utils.LogLevel

/**
 * How an MQTT connection loss is written to the player log the CMS shows.
 *
 * Every loss used to go out as ERROR with the raw cause, so the reconnect that pairing itself
 * causes ("MQTT connection lost: null", once per client) put a red error count on a brand-new
 * screen. A loss with no cause is Paho reporting a closed connection, and a loss right after we
 * opened a new connection ourselves (pairing, a new player code) is expected: both are warnings.
 * Only an unexpected loss with a real cause is an error. ConnectivityHistory records every loss
 * separately, so nothing is hidden by logging these lower.
 */
object MqttLossLog {
    /** A loss this soon after we started a connection ourselves is part of that reconnect. */
    const val OWN_RECONNECT_WINDOW_MS = 15_000L

    /** The same loss reported again within this window (a second client, a retry) is dropped. */
    const val DUPLICATE_WINDOW_MS = 5_000L

    fun level(cause: Throwable?, msSinceOwnConnect: Long?): LogLevel = when {
        cause == null -> LogLevel.WARNING
        msSinceOwnConnect != null && msSinceOwnConnect in 0..OWN_RECONNECT_WINDOW_MS -> LogLevel.WARNING
        else -> LogLevel.ERROR
    }

    fun message(cause: Throwable?): String {
        val reason = cause?.message?.takeIf { it.isNotBlank() }
            ?: cause?.javaClass?.simpleName
            ?: "connection closed"
        // Plain words first; the technical cause stays in brackets for support.
        return "Lost connection to the SignageX server ($reason). Reconnecting automatically."
    }

    /** Drops a repeat of the same message inside [DUPLICATE_WINDOW_MS]. Not thread-safe by design: called from one callback. */
    class Deduper {
        private var lastMessage: String? = null
        private var lastAt = Long.MIN_VALUE

        fun shouldLog(message: String, nowMs: Long): Boolean {
            val repeat = message == lastMessage && nowMs - lastAt in 0 until DUPLICATE_WINDOW_MS
            if (!repeat) {
                lastMessage = message
                lastAt = nowMs
            }
            return !repeat
        }
    }
}
