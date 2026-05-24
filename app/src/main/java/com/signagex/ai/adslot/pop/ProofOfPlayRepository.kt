package com.signagex.ai.adslot.pop

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.adslot.playback.ResolvedAdPlay
import com.signagex.ai.adslot.schedule.AdSlotPlayCounterStore
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProofOfPlayRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playCounterStore: AdSlotPlayCounterStore,
    private val sharedPrefsHelper: SharedPrefsHelper,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        flushPending()
    }

    fun recordCompletedPlay(play: ResolvedAdPlay) {
        playCounterStore.recordPlay(
            play.slot.slot_timeline_id,
            play.daypart,
            play.durationSeconds,
        )
        val request = buildRequest(
            play = play,
            status = STATUS_COMPLETED,
            completionPercent = 100,
        )
        submitProofOfPlay(request)
    }

    fun recordFailedPlay(
        play: ResolvedAdPlay,
        errorMessage: String,
        durationSeconds: Int = play.durationSeconds,
    ) {
        val request = buildRequest(
            play = play,
            status = STATUS_FAILED,
            completionPercent = 0,
            durationSeconds = durationSeconds,
            errorMessage = errorMessage,
        )
        submitProofOfPlay(request)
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

    private fun submitProofOfPlay(request: ProofOfPlayRequest?) {
        if (request == null) return
        scope.launch {
            sendOrQueue(request)
            flushPending()
        }
    }

    private suspend fun sendOrQueue(request: ProofOfPlayRequest): Boolean {
        return try {
            val response = Repository.apiService.reportAdCampaignProofOfPlay(request).execute()
            if (response.isSuccessful) {
                Log.i(TAG, "Proof of play sent: slot=${request.slot_timeline_id} status=${request.status}")
                true
            } else {
                Log.e(
                    TAG,
                    "Proof of play failed: HTTP ${response.code()} ${response.message()}",
                )
                persistPending(request)
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Proof of play error: ${e.message}", e)
            persistPending(request)
            false
        }
    }

    fun flushPending() {
        scope.launch {
            val pending = getPendingRequests().toMutableList()
            if (pending.isEmpty()) return@launch

            val remaining = mutableListOf<ProofOfPlayRequest>()
            for (request in pending) {
                if (!sendOrQueue(request)) {
                    remaining.add(request)
                }
            }
            savePending(remaining)
        }
    }

    fun getPendingRequests(): List<ProofOfPlayRequest> {
        val raw = prefs.getString(PENDING_KEY, null) ?: return emptyList()
        return try {
            gson.fromJson(raw, Array<ProofOfPlayRequest>::class.java)?.toList() ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read pending proof-of-play", e)
            emptyList()
        }
    }

    private fun persistPending(request: ProofOfPlayRequest) {
        val existing = getPendingRequests().toMutableList()
        existing.add(request)
        savePending(existing)
    }

    private fun savePending(requests: List<ProofOfPlayRequest>) {
        prefs.edit()
            .putString(PENDING_KEY, gson.toJson(requests.toTypedArray()))
            .apply()
    }

    companion object {
        private const val TAG = "ProofOfPlayRepository"
        private const val PREFS_NAME = "adslot.proof.of.play"
        private const val PENDING_KEY = "pending_requests"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
    }
}
