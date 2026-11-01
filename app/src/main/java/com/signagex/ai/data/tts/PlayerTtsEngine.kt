package com.signagex.ai.data.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The player's text-to-speech engine, shared by every web app in the WebView.
 *
 * Android WebView does not implement the Web Speech API — `window.speechSynthesis` is simply
 * absent, unlike in Chrome — so a web app cannot speak on its own. This wraps the platform
 * [TextToSpeech] engine and [com.signagex.ai.data.webapp.SignageJsBridge] exposes it to the page.
 *
 * It is a process-wide singleton on purpose. Binding to the TTS service takes a second or two, and
 * a web app announces within half a second of a card appearing; re-initialising per fragment would
 * swallow the first phrase of every card. On a signage player the process lives for days, so the
 * engine is built once and kept.
 */
@Singleton
class PlayerTtsEngine @Inject constructor(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val utteranceIds = AtomicInteger()

    private var tts: TextToSpeech? = null

    @Volatile private var ready = false

    /** A bind attempt is in flight; a second one would leak the first. */
    @Volatile private var binding = false

    /**
     * When the last bind attempt failed, or 0. Not permanent: a screen whose default TTS engine is
     * only set after the player started would otherwise stay mute until someone restarted the app,
     * which is exactly the support call this is here to avoid.
     */
    @Volatile private var failedAt = 0L

    /** Whoever spoke last, so one web app's teardown cannot cut off another's speech. */
    @Volatile private var lastOwner: String? = null

    /**
     * Utterances asked for before the engine finished binding. Speech is requested within ~500ms
     * of a card appearing, which is usually sooner than the service connects, so dropping these
     * would silence the first card every time.
     */
    private val pending = ArrayDeque<PendingUtterance>()

    private data class PendingUtterance(
        val owner: String,
        val text: String,
        val locale: Locale?,
        val requestedAt: Long,
    )

    /**
     * Speaks [text] in [languageTag].
     *
     * Always queues rather than flushing. A caller announces a phrase per language back to back and
     * relies on them playing in order; flushing would cut the first one off mid-sentence whenever
     * real speech ran slower than the caller's own estimate.
     */
    fun speak(owner: String, text: String?, languageTag: String?) {
        val phrase = text?.trim().orEmpty()
        if (phrase.isEmpty()) return

        val locale = parseLocale(languageTag)
        main.post {
            lastOwner = owner
            when {
                ready -> enqueue(phrase, locale)
                inFailureBackoff() ->
                    Log.w(TAG, "TTS unavailable — dropping \"${phrase.take(60)}\"")
                else -> {
                    if (pending.size >= MAX_PENDING) pending.removeFirst()
                    pending.addLast(PendingUtterance(owner, phrase, locale, System.currentTimeMillis()))
                    Log.i(TAG, "TTS still binding — holding \"${phrase.take(40)}\" (${pending.size} queued)")
                    init()
                }
            }
        }
    }

    /**
     * Stops speech started by [owner], and drops anything of theirs still queued.
     *
     * Scoped to the owner so a zone tearing down its WebView cannot silence a different zone that
     * is mid-announcement. Called when the page goes away — otherwise a card's announcement keeps
     * playing over whatever content replaced it.
     */
    fun stopIfOwner(owner: String) {
        main.post {
            pending.removeAll { it.owner == owner }
            if (lastOwner != owner) return@post
            lastOwner = null
            try {
                tts?.stop()
            } catch (e: Exception) {
                Log.e(TAG, "stop failed", e)
            }
        }
    }

    /**
     * Builds the engine if it is not already up. Safe to call repeatedly — in-flight and
     * recently-failed attempts are ignored rather than stacked.
     */
    fun init() {
        if (ready || binding || inFailureBackoff()) return

        // Drop whatever the last failed attempt left behind before trying again.
        tts?.let { old -> runCatching { old.shutdown() } }
        tts = null
        failedAt = 0L
        binding = true

        Log.i(TAG, "binding to the platform TTS engine")
        tts = TextToSpeech(context) { status ->
            main.post {
                binding = false
                if (status == TextToSpeech.SUCCESS) {
                    configure()
                    ready = true
                    Log.i(TAG, "TTS ready (engine=${runCatching { tts?.defaultEngine }.getOrNull()})")
                    drainPending()
                } else {
                    failedAt = System.currentTimeMillis()
                    // Anything held is stale long before the next attempt.
                    pending.clear()
                    Log.e(
                        TAG,
                        "TTS init failed with status=$status — is a default engine set " +
                            "(settings get secure tts_default_synth)? retrying in " +
                            "${RETRY_AFTER_MS / 1000}s"
                    )
                }
            }
        }
    }

    private fun inFailureBackoff(): Boolean =
        failedAt > 0L && System.currentTimeMillis() - failedAt < RETRY_AFTER_MS

    private fun configure() {
        val engine = tts ?: return
        // USAGE_MEDIA puts speech on the same stream as the player's video, which is the one the
        // installer sets and the one routed to HDMI. ASSISTANT/NOTIFICATION would land on a stream
        // nobody has turned up on a signage box.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
        // Speech rate is deliberately left at the engine default. Callers size their own timing
        // from a conservative words-per-minute estimate, so speaking slower than default would
        // push a phrase past the window the caller allowed for it.
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                Log.i(TAG, "speaking $utteranceId")
            }

            override fun onDone(utteranceId: String?) {
                Log.i(TAG, "finished $utteranceId")
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                Log.e(TAG, "utterance $utteranceId failed")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.e(TAG, "utterance $utteranceId failed with code $errorCode")
            }
        })
    }

    private fun drainPending() {
        val now = System.currentTimeMillis()
        while (pending.isNotEmpty()) {
            val item = pending.removeFirst()
            // A phrase that waited out the card it belonged to is worse than silence: it would
            // narrate content that has already left the screen.
            if (now - item.requestedAt > MAX_PENDING_AGE_MS) {
                Log.w(TAG, "dropping stale phrase \"${item.text.take(40)}\"")
                continue
            }
            enqueue(item.text, item.locale)
        }
    }

    private fun enqueue(text: String, locale: Locale?) {
        val engine = tts ?: return
        locale?.let { applyLanguage(engine, it) }

        val id = "sx-${utteranceIds.incrementAndGet()}"
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        } else {
            @Suppress("DEPRECATION")
            engine.speak(text, TextToSpeech.QUEUE_ADD, hashMapOf(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID to id))
        }
        if (result != TextToSpeech.SUCCESS) {
            Log.e(TAG, "speak() rejected $id (result=$result)")
        }
    }

    private fun applyLanguage(engine: TextToSpeech, locale: Locale) {
        if (locale == currentLocale) return
        when (val availability = engine.isLanguageAvailable(locale)) {
            TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> {
                // Say it anyway in whatever voice is loaded rather than going silent — a wrong
                // accent still carries the information, and the missing-voice case is a device
                // provisioning problem, not something the page can recover from.
                Log.e(
                    TAG,
                    "no voice for $locale (availability=$availability) — speaking with the current voice"
                )
                return
            }
            else -> {
                engine.language = locale
                currentLocale = locale
                Log.i(TAG, "voice set to $locale (availability=$availability)")
            }
        }
    }

    private var currentLocale: Locale? = null

    /**
     * Accepts what web apps actually send. The MPMedia widgets use `en_US` / `es_ES` with an
     * underscore, which [Locale.forLanguageTag] does not parse — it would silently hand back the
     * root locale and the phrase would come out in whatever voice was loaded.
     */
    private fun parseLocale(tag: String?): Locale? {
        val raw = tag?.trim().orEmpty()
        if (raw.isEmpty()) return null

        val parts = raw.replace('-', '_').split('_').filter { it.isNotBlank() }
        return when (parts.size) {
            0 -> null
            1 -> Locale(parts[0].lowercase())
            else -> Locale(parts[0].lowercase(), parts[1].uppercase())
        }
    }

    companion object {
        private const val TAG = "PlayerTtsEngine"

        /** Phrases held while the engine binds. Two languages per card, so a few cards' worth. */
        private const val MAX_PENDING = 8

        /** Past this, a held phrase belongs to a card that has already gone. */
        private const val MAX_PENDING_AGE_MS = 10_000L

        /**
         * How long to wait before trying to bind again after a failure. Long enough not to hammer
         * the TTS service on a screen that genuinely has no engine, short enough that provisioning
         * one is picked up without restarting the player.
         */
        private const val RETRY_AFTER_MS = 60_000L
    }
}
