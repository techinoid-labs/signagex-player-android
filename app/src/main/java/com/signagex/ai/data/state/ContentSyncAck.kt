package com.signagex.ai.data.state

import android.content.Context
import android.content.Intent
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import org.json.JSONObject

/**
 * `content_synced`: tells the CMS a push has been applied, so it can show the screen as
 * Synced / Syncing / Sync Issue. See docs/PLAYER_SYNC_CONTRACT.md on the backend.
 *
 * A `publish_campaign` is only applied once its files are downloaded and the new schedule
 * is live, which happens in the player UI, long after the MQTT service received it. So the
 * service records each push here with [expect], the UI reports the end of the pass with
 * [applied] or [failed], and the service — the one component with a connected client and
 * the player topic — publishes the acknowledgements, exactly like [PlayerStateStore].
 *
 * A pass always applies the newest playlist, so finishing one acknowledges every push still
 * waiting, including ones a newer push superseded mid-download.
 */
object ContentSyncAck {

    const val ACTION = "content_synced"

    /** LocalBroadcast: a playback pass finished; [EXTRA_ERROR] is set when it failed. */
    const val ACTION_CONTENT_APPLIED = "com.signagex.ai.action.CONTENT_APPLIED"
    const val EXTRA_ERROR = "error"

    /** Pushes acknowledged once their playback pass finishes. */
    const val PUBLISH_CAMPAIGN = "publish_campaign"

    /**
     * Pushes acknowledged as soon as they are handled. This player has no removal handling
     * of its own (a removal carries no playlist, so MqttMessageManager ignores it), so there
     * is nothing further to wait for. Triggers are read from prefs on every use, so storing
     * the list is what makes it active.
     */
    val ACK_ON_RECEIPT = setOf(
        "remove_campaign",
        "remove_playlist",
        "remove_content",
        "remove_composition",
        "remove_web_app_instance",
        "create_interactivity",
    )

    private const val MAX_ERROR_LENGTH = 500

    private data class Push(val receivedAction: String, val syncId: String?)

    private val pending = mutableListOf<Push>()

    // Reported as errors; a later successful pass acknowledges them again as ok.
    private val failedPushes = mutableListOf<Push>()

    // Pushes of a publish held by the download policy (HeldPlaylist): no playback pass may
    // acknowledge them until the publish is applied.
    private val heldPushes = mutableListOf<Push>()

    @Synchronized
    fun expect(push: JSONObject) {
        pending += Push(push.optString("action"), push.syncId())
    }

    /**
     * The publish just received is held: its push (and any it superseded) waits for [releaseHeld].
     *
     * Returns a `held` acknowledgement for each push that was not already held, to publish now, so
     * the CMS shows the screen as Syncing (not Sync Issue after 20 s) while it waits for its
     * download rules. The `ok` follows from the pass that applies the publish. A push already
     * reported held (an older held publish, replaced by this one) is not reported again.
     */
    @Synchronized
    fun holdPending(): List<JSONObject> {
        val campaigns = pending.filter { it.receivedAction == PUBLISH_CAMPAIGN }
        heldPushes += campaigns
        pending.removeAll(campaigns)
        return campaigns.map { build(it.receivedAction, it.syncId, null, STATUS_HELD) }
    }

    /** The held publish is applied now, or a newer one replaced it: the next pass acknowledges them. */
    @Synchronized
    fun releaseHeld() {
        pending += heldPushes
        heldPushes.clear()
    }

    /**
     * The publish just received was skipped as unchanged (a re-send, or the broker's retained copy
     * replayed on reconnect, of the playlist already playing): no playback pass will follow for
     * it, so it must not stay waiting and be acknowledged by an unrelated later pass.
     *
     * Returns the `ok` acknowledgement to publish now, or null when the CMS should not be told
     * "ok" for it yet:
     * - a pass is still applying an earlier push of this content: that pass acknowledges it too;
     * - a newer publish is held (downloads not allowed): the screen is not on the latest content,
     *   so it is dropped; the held publish is acknowledged when it is applied;
     * - the last pass failed: it joins the failed pushes, acknowledged ok by the next good pass.
     */
    @Synchronized
    fun unchanged(): JSONObject? {
        val index = pending.indexOfLast { it.receivedAction == PUBLISH_CAMPAIGN }
        if (index < 0) return null
        val passUnderWay = pending.withIndex().any { (i, p) -> i != index && p.receivedAction == PUBLISH_CAMPAIGN }
        if (passUnderWay) return null
        val push = pending.removeAt(index)
        if (heldPushes.isNotEmpty()) return null
        if (failedPushes.isNotEmpty()) {
            failedPushes += push
            return null
        }
        return build(push.receivedAction, push.syncId, null)
    }

    /** The last playback pass failed and no good pass has followed yet. */
    @Synchronized
    fun lastPassFailed(): Boolean = failedPushes.isNotEmpty()

    /**
     * The publish just received equals what the screen shows and supersedes a held one (see
     * PlaylistReplay.dropsHeld): the held publish is discarded, never applied. Its pushes and this
     * one are settled the way [unchanged] settles a skipped push: acknowledged ok now, or left to
     * a pass still under way, or added to the failed pushes when the last pass failed.
     */
    @Synchronized
    fun supersedeHeld(): List<JSONObject> {
        val held = heldPushes.toList()
        heldPushes.clear()
        val index = pending.indexOfLast { it.receivedAction == PUBLISH_CAMPAIGN }
        if (index < 0) {
            pending += held
            return emptyList()
        }
        val passUnderWay = pending.withIndex().any { (i, p) -> i != index && p.receivedAction == PUBLISH_CAMPAIGN }
        if (passUnderWay) {
            pending += held
            return emptyList()
        }
        val settled = held + pending.removeAt(index)
        if (failedPushes.isNotEmpty()) {
            failedPushes += settled
            return emptyList()
        }
        return settled.map { build(it.receivedAction, it.syncId, null) }
    }

    fun applied(context: Context) = broadcast(context, null)

    fun failed(context: Context, error: String) = broadcast(context, error)

    /** The acknowledgements to publish for a finished pass. */
    @Synchronized
    fun drain(error: String?): List<JSONObject> {
        val acks = if (error == null) {
            (failedPushes + pending).map { build(it.receivedAction, it.syncId, null) }
                .also { failedPushes.clear() }
        } else {
            pending.map { build(it.receivedAction, it.syncId, error) }
                .also { failedPushes += pending }
        }
        pending.clear()
        return acks
    }

    fun build(push: JSONObject): JSONObject = build(push.optString("action"), push.syncId(), null)

    /** `content_synced` status: received, applied once the download rules allow (backend c4e387d2). */
    const val STATUS_HELD = "held"

    private fun build(receivedAction: String, syncId: String?, error: String?, status: String? = null) =
        JSONObject().apply {
            put("action", ACTION)
            // Never "online"/"offline": the CMS reads those as a heartbeat.
            put("status", status ?: if (error == null) "ok" else "error")
            put("received_action", receivedAction)
            syncId?.let { put("sync_id", it) }
            error?.let { put("error", it.take(MAX_ERROR_LENGTH)) }
            put("sender", "android")
        }

    private fun JSONObject.syncId(): String? =
        if (isNull("sync_id")) null else optString("sync_id").ifEmpty { null }

    private fun broadcast(context: Context, error: String?) {
        val intent = Intent(ACTION_CONTENT_APPLIED)
        error?.let { intent.putExtra(EXTRA_ERROR, it) }
        LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
    }
}
