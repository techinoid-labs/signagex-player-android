package com.signagex.ai.data.appsdk

import androidx.localbroadcastmanager.content.LocalBroadcastManager
import android.content.Intent
import android.content.Context
import android.util.Log
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.model.LocationFix
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.info.IpGeolocationResolver
import com.signagex.ai.info.LocationInfoCollector
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The player side of the web app JavaScript API: one per player, shared by every open
 * [SignageXHost].
 *
 * It answers `hello` with what the player knows, carries out calls from pages, and pushes
 * attribute changes to every open app. See the "Web app JavaScript API: player implementation
 * guide" for the protocol; section numbers below refer to it.
 */
@Singleton
class AppSdkController @Inject constructor(
    private val context: Context,
    private val attributeStore: PlayerAttributeStore,
    private val appEventPublisher: AppEventPublisher,
    private val mqttClientHelper: MqttClientHelper,
    private val mPref: SharedPrefsHelper,
) {
    private val hosts = CopyOnWriteArraySet<SignageXHost>()
    private val locationCollector by lazy { LocationInfoCollector(context) }
    private val ipGeolocation by lazy { IpGeolocationResolver(context) }

    /** getGeoLocation touches system services; keep it off the main thread. */
    private val background = Executors.newSingleThreadExecutor()

    fun register(host: SignageXHost) {
        hosts.add(host)
    }

    fun unregister(host: SignageXHost) {
        hosts.remove(host)
    }

    // ---- hello → welcome (§3) ----

    /** Built on the WebView binder thread from in-memory and on-disk state only: no network. */
    fun welcomeFor(host: SignageXHost): JSONObject {
        val state = JSONObject().put("visible", host.visible)
        host.size?.let { state.put("size", sizeJson(it)) }
        host.playbackInfo?.let { state.put("playbackInfo", JSONObject(it)) }
        state.put("attrs", attrsJson(attributeStore.values()))
        resolveLocation()?.let { state.put("position", positionJson(it)) }

        return JSONObject()
            .put("__signagex", SignageXHost.PROTOCOL_VERSION)
            .put("type", "welcome")
            .put("platform", PLATFORM)
            .put("playerVersion", BuildConfig.VERSION_NAME)
            .put("methods", JSONArray(METHODS))
            .put("state", state)
    }

    // ---- playbackInfo (§5) ----

    /**
     * `signage.playbackInfo()` for [media] playing as part of [campaign], as a JSON string.
     *
     * `reason.type` is `time` for scheduled playback. Interactivity content is reported as
     * `unknown`: by the time a campaign reaches the zone, the player no longer knows whether a
     * touch or a key started it.
     */
    fun playbackInfo(media: MediaItem, campaign: Campaign?, startedAtMs: Long): String {
        val player = playerIdentity()
        val playerTags = campaign?.player_tags?.takeIf { it.isNotEmpty() } ?: player.tags
        val reasonType =
            if (campaign?.playback_type == INTERACTIVITY_PLAYBACK) "unknown" else "time"

        return JSONObject()
            .put("reason", JSONObject().put("type", reasonType).put("timestamp", startedAtMs / 1000))
            .put(
                "campaign", JSONObject()
                    .put("id", campaign?.campaign_id.orEmpty())
                    .put("name", campaign?.campaign_name.orEmpty())
                    .put("duration", media.settings?.duration ?: 0)
                    .put("tags", JSONArray(campaign?.campaign_tags.orEmpty()))
                    .put("attrs", JSONObject())
            )
            .put(
                "player", JSONObject()
                    .put("id", player.id)
                    .put("name", player.name)
                    .put("version", BuildConfig.VERSION_NAME)
                    .put("tags", JSONArray(playerTags))
                    // Left empty on purpose: the SDK fills it from state.attrs.
                    .put("attrs", JSONObject())
            )
            .toString()
    }

    private data class PlayerIdentity(val id: String, val name: String, val tags: List<String>)

    /** The screen's id, name and tags as stored from `player/connection`. */
    private fun playerIdentity(): PlayerIdentity {
        val details = mPref.getString(SharedPrefsHelper.PREF_DEVICE_DETAILS)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return PlayerIdentity("", "", emptyList())
        val data = details.optJSONObject("data")
        val tags = data?.optJSONArray("tags")
            ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) } }
            .orEmpty()
        return PlayerIdentity(
            id = data?.stringOrNull("id").orEmpty(),
            name = data?.stringOrNull("name") ?: details.stringOrNull("player_name").orEmpty(),
            tags = tags,
        )
    }

    /** optString() turns a JSON null into the text "null"; a paired box can send exactly that. */
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    // ---- Calls from the page (§6) ----

    /** Runs on the main thread. Never throws: a bad message from a page is logged and ignored. */
    fun onCall(host: SignageXHost, method: String, args: JSONArray, id: Int?) {
        try {
            when (method) {
                "shown" -> Log.d(TAG, "app ${host.instanceId} is showing")

                "stopThisItem" -> host.itemControl.stopThisItem(
                    delayMs = args.optLong(0, 0L).coerceIn(0L, MAX_STOP_DELAY_MS),
                    stopParentCampaign = args.optBoolean(1, false),
                    partialPlayback = args.optBoolean(2, false),
                )

                "stopCurrentCampaign" -> host.itemControl.stopCurrentCampaign()

                "sendEvent" -> sendEvent(host, args)

                "log" -> log(host, args)

                "getGeoLocation" -> {
                    if (id == null) return
                    background.execute { answerGeoLocation(host, id) }
                    return // answered asynchronously
                }

                "setPlayerAttributes" -> setPlayerAttributes(host, args)

                // OnSign's signage.triggerInteractivity(value): the same as POST /trigger/{value}.
                "triggerInteractivity" -> {
                    val value = args.optString(0).trim()
                    if (value.isNotEmpty()) {
                        LocalBroadcastManager.getInstance(context).sendBroadcast(
                            Intent(com.signagex.ai.data.interactivity.LocalApiServer.ACTION_TRIGGER)
                                .putExtra(com.signagex.ai.data.interactivity.LocalApiServer.EXTRA_VALUE, value)
                        )
                    }
                }

                else -> {
                    Log.w(TAG, "app ${host.instanceId} called unsupported method '$method'")
                    id?.let { host.sendError(it, "Unsupported method: $method") }
                    return
                }
            }
            // Calls with an id expect exactly one answer, even for methods that return nothing.
            id?.let { host.sendResult(it, null) }
        } catch (e: Exception) {
            Log.e(TAG, "call '$method' from app ${host.instanceId} failed", e)
            id?.let { host.sendError(it, "Call failed") }
        }
    }

    /** `[level, code, message, extra]` → `app_event` on MQTT (§8). */
    private fun sendEvent(host: SignageXHost, args: JSONArray) {
        val level = args.optString(0)
        val code = args.optString(1)
        val message = args.optString(2)
        val extra = args.optJSONObject(3)
        val extraJson = extra?.toString()

        if (!AppSdkRules.isValidEventLevel(level) || !AppSdkRules.isValidEventCode(code) ||
            !AppSdkRules.isValidEventMessage(message) || !AppSdkRules.isValidEventExtra(extraJson)
        ) {
            Log.w(TAG, "dropping malformed app_event from ${host.instanceId} (level=$level, code=$code)")
            return
        }

        appEventPublisher.enqueue(
            JSONObject()
                .put("level", level)
                .put("code", code)
                .put("message", message)
                .apply { extra?.let { put("extra", it) } }
                .put("app_instance_id", host.instanceId)
                .put("date_time", isoNow())
        )
    }

    /** `[level, domain, message]` → the local player log only; nothing goes upstream. */
    private fun log(host: SignageXHost, args: JSONArray) {
        val priority = when (args.optString(0).lowercase()) {
            "debug" -> Log.DEBUG
            "warning", "warn" -> Log.WARN
            "error", "fatal" -> Log.ERROR
            else -> Log.INFO
        }
        val domain = args.optString(1).take(64)
        val message = args.optString(2).take(AppSdkRules.MAX_EVENT_MESSAGE_LENGTH)
        Log.println(priority, APP_LOG_TAG, "[${host.instanceId}] [$domain] $message")
    }

    private fun answerGeoLocation(host: SignageXHost, id: Int) {
        val fix = try {
            resolveLocation()
        } catch (e: Exception) {
            Log.w(TAG, "location lookup failed", e)
            null
        }
        if (fix == null) {
            host.sendError(id, "No location available")
            return
        }
        host.sendResult(
            id,
            JSONObject().put("lat", fix.latitude).put("lng", fix.longitude).put("src", fix.source),
        )
    }

    // ---- Location ----

    /**
     * Device fix first, then the latitude/longitude set on the player in the CMS, then the
     * cached IP estimate. `source` is rewritten to the SDK's vocabulary: gps / user / ip.
     */
    private fun resolveLocation(): LocationFix? {
        locationCollector.onDeviceFix()?.let { return it.copy(source = SRC_GPS) }
        cmsLocation()?.let { return it }
        return ipGeolocation.cached()?.copy(source = SRC_IP)
    }

    /** This screen's best-known coordinates, for `location` restrictions. Null when unknown. */
    fun currentCoordinates(): Pair<Double, Double>? =
        runCatching { resolveLocation() }.getOrNull()?.let { it.latitude to it.longitude }

    /** Latitude/longitude from the `settings` block of the stored `player/connection` response. */
    private fun cmsLocation(): LocationFix? {
        val settings = mPref.getString(SharedPrefsHelper.PREF_DEVICE_DETAILS)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("settings") ?: return null
        val lat = settings.optDouble("latitude", Double.NaN)
        val lng = settings.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return LocationFix(lat, lng, SRC_USER, System.currentTimeMillis())
    }

    /** Same shape as the browser's `GeolocationPosition`, for `signage.getCurrentPosition()`. */
    private fun positionJson(fix: LocationFix): JSONObject {
        // The browser API always has a numeric accuracy. Without a measured one, use a radius
        // that matches how coarse the source is: a hand-set address vs a city-level IP guess.
        val accuracy = fix.accuracyMeters?.toDouble()
            ?: if (fix.source == SRC_IP) IP_ACCURACY_METERS else USER_ACCURACY_METERS
        return JSONObject()
            .put(
                "coords", JSONObject()
                    .put("latitude", fix.latitude)
                    .put("longitude", fix.longitude)
                    .put("accuracy", accuracy)
                    .put("altitude", JSONObject.NULL)
                    .put("altitudeAccuracy", JSONObject.NULL)
                    .put("heading", JSONObject.NULL)
                    .put("speed", JSONObject.NULL)
            )
            .put("timestamp", fix.resolvedAt)
    }

    // ---- Attributes (§9) ----

    /** `[{ key: value }]` from a web app. The calling page has already updated itself. */
    private fun setPlayerAttributes(host: SignageXHost, args: JSONArray) {
        val raw = args.optJSONObject(0) ?: return
        val changes = LinkedHashMap<String, Any?>()
        for (key in raw.keys()) {
            // null removes the key: the SDK sends it for setPlayerAttribute(key, null) and has
            // already deleted the key in the calling page, so the store must follow.
            changes[key] = PlayerAttributeStore.fromJson(raw.opt(key))
        }
        val changed = attributeStore.put(changes, source = "app:${host.instanceId}")
        if (changed.isEmpty()) return

        pushAttributes(changed, except = host)
        reportAttributes(host.instanceId, changed)
    }

    /**
     * Attribute changes from any other source (the CMS's `<player_code>/attrs`, a plugin).
     * A null value removes the key. Every open app is told.
     */
    /** Every stored attribute, for the Local API's `GET /attribute`. */
    fun attributeValues(): Map<String, Any> = attributeStore.values()

    /**
     * A catalogue plugin's `SignageXPlugin.setAttributes` (plugin contract §2): stored with the
     * plugin as the source, pushed to open web apps and reported to the CMS under the plugin's
     * instance id, so its Plugins tab and the "late plugin" health check see it.
     */
    fun setPluginAttributes(instanceId: String, attrs: JSONObject) {
        val changes = LinkedHashMap<String, Any?>()
        for (key in attrs.keys()) changes[key] = PlayerAttributeStore.fromJson(attrs.opt(key))
        val changed = attributeStore.put(changes, source = instanceId)
        if (changed.isEmpty()) return
        pushAttributes(changed, except = null)
        reportAttributes(instanceId, changed)
    }

    /** Forgets every stored attribute (unpair / transfer). */
    fun clearAttributes() = attributeStore.clear()

    /**
     * `update_player_attributes` on `<player_code>/attrs` (plugin contract §1b): the backend's
     * full copy, `data.attrs = { key: { value, updated_at, source } }`, and `data.removed`.
     * For each key the newer value wins - this screen's own (a plugin may have just written
     * it) or the CMS's - so a stale retained message never undoes a plugin's value.
     */
    fun applyCmsAttributes(message: JSONObject) {
        val data = message.optJSONObject("data") ?: return
        val changes = LinkedHashMap<String, Any?>()
        data.optJSONObject("attrs")?.let { attrs ->
            for (key in attrs.keys()) {
                val entry = attrs.optJSONObject(key) ?: continue
                val theirs = parseIsoMillis(entry.optString("updated_at")) ?: 0L
                val ours = attributeStore.updatedAt(key)
                if (ours != null && ours >= theirs) continue
                changes[key] = PlayerAttributeStore.fromJson(entry.opt("value"))
            }
        }
        data.optJSONArray("removed")?.let { removed ->
            for (i in 0 until removed.length()) removed.optString(i).takeIf { it.isNotBlank() }?.let { changes[it] = null }
        }
        if (changes.isEmpty()) return
        // Only removals arrive as null here; a null value inside attrs is not a removal.
        applyExternalAttributes(changes, source = "cms")
        Log.i(TAG, "CMS attributes applied: ${changes.keys}")
    }

    private fun parseIsoMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
            f.timeZone = java.util.TimeZone.getTimeZone("UTC")
            f.parse(iso)?.time
        }.getOrNull()
    }

    fun applyExternalAttributes(changes: Map<String, Any?>, source: String) {
        val changed = attributeStore.put(changes, source)
        if (changed.isNotEmpty()) pushAttributes(changed, except = null)
    }

    private fun pushAttributes(changed: Map<String, Any?>, except: SignageXHost?) {
        val state = JSONObject().put("attrs", attrsJson(changed))
        for (host in hosts) {
            if (host !== except && host.welcomed) host.sendState(JSONObject(state.toString()))
        }
    }

    /**
     * `player_attributes` upstream (plugin contract §3). Not queued: until
     * `feature/player-plugin` is merged the backend ignores it, and after that the CMS gets
     * the current values on the next change anyway.
     */
    private fun reportAttributes(instanceId: String, changed: Map<String, Any?>) {
        val topic = mPref.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
        if (topic.isNullOrBlank() || !mqttClientHelper.isConnected()) {
            Log.d(TAG, "player_attributes not reported: MQTT offline")
            return
        }
        val payload = JSONObject()
            .put("action", "player_attributes")
            .put("sender", "player")
            .put("instance_id", instanceId)
            .put("attrs", attrsJson(changed))
        mqttClientHelper.publish(
            topic, payload.toString(),
            onSuccess = {},
            onFailed = { Log.w(TAG, "player_attributes publish failed") },
            retained = false,
        )
    }

    private fun attrsJson(values: Map<String, Any?>): JSONObject = JSONObject().apply {
        for ((key, value) in values) put(key, PlayerAttributeStore.toJson(value))
    }

    // ---- Lifecycle pushes (§4) ----

    /** Tells the app its zone changed size. */
    fun onSizeChanged(host: SignageXHost) {
        val size = host.size ?: return
        if (host.welcomed) host.sendState(JSONObject().put("size", sizeJson(size)))
    }

    private fun sizeJson(size: Pair<Int, Int>) =
        JSONObject().put("width", size.first).put("height", size.second)

    private fun isoNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())

    companion object {
        private const val TAG = "AppSdkController"
        private const val APP_LOG_TAG = "WebAppLog"
        private const val PLATFORM = "android"

        /** CampaignCycler's playback_type for a campaign built from an interactivity. */
        private const val INTERACTIVITY_PLAYBACK = "create_interactivity"

        /** A stop more than a day out is the same as "at the normal end". */
        private const val MAX_STOP_DELAY_MS = 24 * 60 * 60 * 1000L

        private const val SRC_GPS = "gps"
        private const val SRC_USER = "user"
        private const val SRC_IP = "ip"
        private const val USER_ACCURACY_METERS = 100.0
        private const val IP_ACCURACY_METERS = 25_000.0

        /**
         * Optional methods this build implements (§3). An app only gets what is listed, so a
         * method goes here only once it works. `triggerInteractivity` is missing on purpose:
         * this player has no local API whose triggers it could run.
         */
        val METHODS = listOf(
            "stopThisItem",
            "stopCurrentCampaign",
            "sendEvent",
            "log",
            "getGeoLocation",
            "getCurrentPosition",
            "getPlayerAttribute",
            "setPlayerAttribute",
            "setPlayerAttributes",
            "triggerInteractivity",
        )
    }
}
