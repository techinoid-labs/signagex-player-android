package com.signagex.ai.data.mqtt

import org.json.JSONObject

/**
 * The presence messages on `{code}/player_status` (retained): `online` on connect and every
 * [BEAT_MS] after, and the `offline` Last Will. Each names its MQTT connection ([session]) so
 * the backend can tell an older connection's Last Will — the broker publishes it when that
 * connection finally dies, often after the screen has already reconnected — from a real
 * `offline` (backend 713acf20: an offline from another session than the newest online is
 * ignored). Same payloads as the Linux player.
 */
object PresenceStatus {

    /** The `online` beat. The backend treats a screen beating faster than 90 s as a 30 s beater. */
    const val BEAT_MS = 30_000L

    /** A fresh id for one MQTT connection. */
    fun newSession(): String =
        java.util.UUID.randomUUID().toString().replace("-", "").take(16)

    fun online(session: String, nowMs: Long): JSONObject =
        JSONObject().put("status", "online").put("session", session).put("ts", nowMs)

    fun offlineWill(session: String, connectedAtMs: Long): JSONObject =
        JSONObject().put("status", "offline").put("session", session).put("connected_at", connectedAtMs)
}
