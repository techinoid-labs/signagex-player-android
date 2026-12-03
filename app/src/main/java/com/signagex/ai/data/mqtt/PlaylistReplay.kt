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
 * Skipped (playback continues): any publish whose campaigns equal the cached ones — a backend
 * re-send (`resend: true`), a broker replay (tagged [MqttMessageManager.RETAINED_FLAG] by
 * MqttClientHelper), or a plain republish of identical content (a live Photo Wall re-published at
 * an event boundary would otherwise reload its page). Same rule as Windows, Tizen and Chrome.
 * Applied: anything that differs from what the screen holds, and a plain republish while the
 * screen is not complete (last pass failed, or files missing) — republishing is how someone
 * retries a screen whose download failed, so it must still start a pass then.
 */
object PlaylistReplay {

    fun skipUnchanged(
        resend: Boolean,
        retained: Boolean,
        samePlaylist: Boolean,
        screenComplete: () -> Boolean,
    ): Boolean = samePlaylist && (resend || retained || screenComplete())

    /**
     * A NEW publish (not a re-send or broker replay) equal to what the screen shows, while a
     * different publish is held under data saving: the held one is superseded and must be dropped,
     * or it would be applied later over the content the CMS last sent. Re-sends and replays leave
     * the held publish alone — they repeat old state, they don't replace the newer held one.
     */
    fun dropsHeld(resend: Boolean, retained: Boolean, heldWaiting: Boolean): Boolean =
        heldWaiting && !resend && !retained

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
