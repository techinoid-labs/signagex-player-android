package com.signagex.ai.data.webapp

import android.util.Log
import android.webkit.JavascriptInterface
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.tts.PlayerTtsEngine
import org.json.JSONObject

/**
 * The `window.signage` object the MPMedia transit widgets expect from their host player.
 *
 * Those widgets never touch `window.speechSynthesis` — Android WebView does not provide it — and
 * instead call the player:
 *
 *     if (window.signage && typeof window.signage.ttsSpeak === 'function')
 *         window.signage.ttsSpeak(text, lang, true);
 *
 * With no such object the widget's own `canSpeak()` returns false and it runs silently, with
 * nothing logged. Binding this is what turns speech on; the page needs no change.
 *
 * Calls arrive on the WebView's private JS thread, so nothing here may touch the view hierarchy
 * directly — [PlayerTtsEngine] marshals to the main thread itself, and [viewportWidth] /
 * [viewportHeight] are suppliers the fragment fills from values it has already measured.
 */
class SignageJsBridge(
    private val tts: PlayerTtsEngine,
    private val prefs: SharedPrefsHelper,
    private val viewportWidth: () -> Int,
    private val viewportHeight: () -> Int,
    /** Raised when the page asks to end the content it is playing in. */
    private val onStopCampaign: () -> Unit,
    /** Identifies this page, so tearing it down only stops the speech it started. */
    private val owner: String,
) {

    /**
     * Speaks [text]. [lang] is a locale as the widgets write it (`en_US`, `es_ES`).
     *
     * The third argument is accepted and ignored: the engine always queues, which is what callers
     * that fire one phrase per language back to back actually need. Treating it as "flush" would
     * truncate the first phrase whenever real speech ran slower than the caller's estimate.
     */
    @JavascriptInterface
    fun ttsSpeak(text: String?, lang: String?, enqueue: Boolean) {
        Log.i(TAG, "ttsSpeak(lang=$lang, enqueue=$enqueue): \"${text?.take(80)}\"")
        tts.speak(owner, text, lang)
    }

    /** Two-argument form, for pages that call it the way `SX_TTS_SPEAK` is documented. */
    @JavascriptInterface
    fun ttsSpeak(text: String?, lang: String?) {
        Log.i(TAG, "ttsSpeak(lang=$lang): \"${text?.take(80)}\"")
        tts.speak(owner, text, lang)
    }

    /**
     * The page asking to end the content it is playing in, so the playlist moves on.
     *
     * The transit widgets call this when they have read every route once (`autoTerminate`) or a
     * few seconds after announcing that there are no more departures (`stopOnNoDepartures`), so
     * the screen is not left sitting on a board with nothing to say.
     *
     * Advisory, not a kill switch: the player decides what "next" means, and repeated calls are
     * rate-limited on the other side of this.
     */
    @JavascriptInterface
    fun stopCurrentCampaign() {
        Log.i(TAG, "stopCurrentCampaign() requested by the page")
        onStopCampaign()
    }

    /** Widgets size their layout from these, falling back to `window.innerWidth/Height`. */
    @JavascriptInterface
    fun width(): Int = viewportWidth()

    @JavascriptInterface
    fun height(): Int = viewportHeight()

    /**
     * Playback context as a JSON string — the widgets do `JSON.parse(signage.playbackInfo())` and
     * read `.player.name`, which is how "Use Stop No." pulls a stop id out of a player named
     * `"… - S1234"`.
     *
     * Built with org.json rather than the Gson model on purpose: `PlayerModel.player_name` is
     * declared non-null but arrives absent on a paired response, and Gson writes a null straight
     * through it.
     */
    @JavascriptInterface
    fun playbackInfo(): String {
        val name = playerName()
        return JSONObject()
            .put("player", JSONObject().put("name", name))
            .toString()
    }

    private fun playerName(): String {
        val details = prefs.getString(PREF_DEVICE_DETAILS)
        if (details.isNullOrEmpty()) return ""
        return try {
            val root = JSONObject(details)
            root.optJSONObject("data")?.optString("name")?.takeIf { it.isNotEmpty() }
                ?: root.optString("player_name")
        } catch (e: Exception) {
            Log.e(TAG, "could not read the player name for playbackInfo()", e)
            ""
        }
    }

    companion object {
        private const val TAG = "SignageJsBridge"

        /** Name bound into the WebView's JS scope. The widgets look for exactly this. */
        const val JS_NAME = "signage"

        /** Broadcast when a page calls [stopCurrentCampaign]. */
        const val ACTION_STOP_CAMPAIGN = "com.signagex.WEBAPP_STOP_CAMPAIGN"
    }
}
