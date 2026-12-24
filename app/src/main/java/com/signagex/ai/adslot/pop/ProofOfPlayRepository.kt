package com.signagex.ai.adslot.pop

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.adslot.playback.ResolvedAdPlay
import com.signagex.ai.adslot.schedule.AdSlotPlayCounterStore
import com.signagex.ai.data.pop.PopDeliveryPolicy
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ad proof of play: one record per ad shown, sent to `POST /player/ad-campaign-proof-of-play`.
 *
 * Plays go through [ProofOfPlayOutbox]: saved first, then sent in order, kept on a temporary
 * failure and retried with back-off (30 s doubling up to 15 min) even when no new play comes
 * along to trigger a send, which an ad space that is skipped for an hour would otherwise mean.
 */
@Singleton
class ProofOfPlayRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playCounterStore: AdSlotPlayCounterStore,
    private val sharedPrefsHelper: SharedPrefsHelper,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val outbox = ProofOfPlayOutbox(object : ProofOfPlayStore {
        override fun load(): List<ProofOfPlayRequest> = readPending()
        // commit(), not apply(): the outbox's lock only protects the store if the write has
        // landed before the next reader comes in.
        override fun save(requests: List<ProofOfPlayRequest>) {
            prefs.edit().putString(PENDING_KEY, gson.toJson(requests.toTypedArray())).commit()
        }
    })

    @Volatile
    private var consecutiveFailures = 0
    private var retryJob: Job? = null

    init {
        flushPending()
    }

    fun recordCompletedPlay(play: ResolvedAdPlay) {
        if (coveredByKiosk(play)) return
        playCounterStore.recordPlay(
            play.slot.slot_timeline_id,
            play.daypart,
            play.durationSeconds,
            play.startedAtMs,
        )
        submit(buildRequest(play = play, status = STATUS_COMPLETED, completionPercent = 100))
    }

    /**
     * The ad was on screen but taken off before its time was up (the layout was rebuilt, the
     * screen changed campaign, the app went to the background). It was seen, so it counts
     * towards the ad's frequency and is reported, as a partial play.
     */
    fun recordPartialPlay(play: ResolvedAdPlay, shownMs: Long) {
        if (coveredByKiosk(play)) return
        val fullMs = play.durationSeconds.coerceAtLeast(1) * 1000L
        val percent = ((shownMs * 100) / fullMs).toInt().coerceIn(1, 99)
        playCounterStore.recordPlay(
            play.slot.slot_timeline_id,
            play.daypart,
            (shownMs / 1000L).toInt(),
            play.startedAtMs,
        )
        submit(
            buildRequest(
                play = play,
                status = STATUS_PARTIAL,
                completionPercent = percent,
                durationSeconds = (shownMs / 1000L).toInt().coerceAtLeast(1),
            )
        )
    }

    /**
     * An ad a kiosk campaign covered (at any moment of its run) was not seen: it is neither
     * reported nor counted towards its frequency, the same rule as content and the other
     * players. A failed ad is still reported: the failure is not about who could see it.
     */
    private fun coveredByKiosk(play: ResolvedAdPlay): Boolean {
        if (!com.signagex.ai.data.kiosk.KioskCoverage.coveredDuring(play.startedAtMs)) return false
        Log.d(TAG, "ad ${play.slot.slot_timeline_id} was covered by a kiosk campaign — not reported")
        return true
    }

    fun recordFailedPlay(
        play: ResolvedAdPlay,
        errorMessage: String,
        durationSeconds: Int = play.durationSeconds,
    ) {
        submit(
            buildRequest(
                play = play,
                status = STATUS_FAILED,
                completionPercent = 0,
                durationSeconds = durationSeconds,
                errorMessage = errorMessage,
            )
        )
    }

    private fun buildRequest(
        play: ResolvedAdPlay,
        status: String,
        completionPercent: Int,
        durationSeconds: Int = play.durationSeconds,
        errorMessage: String? = null,
    ): ProofOfPlayRequest? {
        val playerCode = sharedPrefsHelper.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
            ?.takeIf { it.isNotBlank() }
        if (playerCode == null) {
            Log.w(TAG, "Cannot build proof-of-play: player_code missing")
            return null
        }
        if (play.layoutCampaignId.isNullOrBlank()) {
            Log.w(TAG, "Cannot build proof-of-play: campaign_id missing")
            return null
        }
        return ProofOfPlayMapper.toRequest(
            play = play,
            playerCode = playerCode,
            status = status,
            completionPercent = completionPercent,
            durationSeconds = durationSeconds,
            errorMessage = errorMessage,
        )
    }

    private fun submit(request: ProofOfPlayRequest?) {
        if (request == null) return
        scope.launch {
            outbox.enqueue(request)
            drainNow()
        }
    }

    /** Sends whatever is queued (also called at start-up). */
    fun flushPending() {
        scope.launch { drainNow() }
    }

    private suspend fun drainNow() {
        val remaining = try {
            outbox.drain { send(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Proof of play queue error: ${e.message}", e)
            -1
        }
        if (remaining == 0) {
            consecutiveFailures = 0
            return
        }
        consecutiveFailures++
        scheduleRetry()
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        val wait = PopDeliveryPolicy.backoffMs(consecutiveFailures)
        retryJob = scope.launch {
            delay(wait)
            drainNow()
        }
    }

    private fun send(request: ProofOfPlayRequest): SendOutcome {
        return try {
            val response = Repository.apiService.reportAdCampaignProofOfPlay(request).execute()
            val outcome = ProofOfPlayOutbox.classify(response.code())
            when (outcome) {
                SendOutcome.SENT -> Log.i(
                    TAG,
                    "Proof of play sent: slot=${request.slot_timeline_id} status=${request.status}",
                )
                SendOutcome.DROP -> Log.w(
                    TAG,
                    "Proof of play refused for good (HTTP ${response.code()}), dropped: " +
                        "ad=${request.ad_campaign_id} slot=${request.slot_timeline_id}",
                )
                SendOutcome.RETRY -> Log.e(
                    TAG,
                    "Proof of play failed: HTTP ${response.code()} ${response.message()} — kept for retry",
                )
            }
            response.body()?.close()
            response.errorBody()?.close()
            outcome
        } catch (e: Exception) {
            Log.e(TAG, "Proof of play error: ${e.message} — kept for retry")
            SendOutcome.RETRY
        }
    }

    fun getPendingRequests(): List<ProofOfPlayRequest> = readPending()

    private fun readPending(): List<ProofOfPlayRequest> {
        val raw = prefs.getString(PENDING_KEY, null) ?: return emptyList()
        return try {
            gson.fromJson(raw, Array<ProofOfPlayRequest>::class.java)?.toList() ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read pending proof-of-play", e)
            emptyList()
        }
    }

    companion object {
        private const val TAG = "ProofOfPlayRepository"
        private const val PREFS_NAME = "adslot.proof.of.play"
        private const val PENDING_KEY = "pending_requests"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_PARTIAL = "partial"
        const val STATUS_FAILED = "failed"
    }
}
