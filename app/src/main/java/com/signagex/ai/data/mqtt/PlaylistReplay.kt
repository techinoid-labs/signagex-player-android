package com.signagex.ai.data.mqtt

import org.json.JSONObject

/**
 * When a `publish_campaign` is NOT a change and must not restart playback.
 *
 * The CMS keeps its `publish_campaign` retained on `{code}`, so the broker hands it over again on
 * every (re)connect. Before, the player's own retained player_details / player_logs replaced it
 * on the broker, so this rarely happened; now that they are not retained (see [MqttRetainPolicy])
 * it happens on every reconnect, and applying it restarted every zone from its first item.
 *
 * Skipped (playback continues): a backend re-send (`resend: true`) or a broker replay (tagged
 * [MqttMessageManager.RETAINED_FLAG] by MqttClientHelper) whose campaigns equal the cached ones.
 * Applied as before: any real publish, and a replay that differs (the screen missed it while
 * offline).
 */
object PlaylistReplay {

    fun skipUnchanged(resend: Boolean, retained: Boolean, samePlaylist: Boolean): Boolean =
        (resend || retained) && samePlaylist

    /** Same campaigns as the cached payload — the envelope (ids, timestamps, flags) may differ. */
    fun samePlaylist(cached: String?, data: JSONObject): Boolean {
        if (cached.isNullOrEmpty()) return false
        return try {
            val old = JSONObject(cached).optJSONObject("data") ?: return false
            old.optJSONArray("playerCampaigns")?.toString() == data.optJSONArray("playerCampaigns")?.toString()
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * Which of this player's own MQTT messages are published retained.
 *
 * A broker keeps ONE retained message per topic. The bare `{code}` topic is where the CMS keeps its
 * retained `publish_campaign` (and `action_delete` after unpairing), which is how a screen gets
 * its content back after a reconnect. Publishing player_details, player_logs, resource_usage or
 * player_state retained there replaced it, so a reinstalled screen came back to nothing and an
 * unpaired one never saw its delete.
 *
 * Retained only where it must be, as on the Windows and Tizen players: `{code}/player_status`
 * presence (the CMS reads the last one; the Last Will is set retained separately) and callers that
 * ask explicitly (the remote view v2 device key on `{code}/remote/v2/hello`).
 */
object MqttRetainPolicy {
    fun retain(topic: String, explicit: Boolean?): Boolean =
        explicit ?: topic.endsWith("/player_status")
}
