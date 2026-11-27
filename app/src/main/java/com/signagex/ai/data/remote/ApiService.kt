package com.signagex.ai.data.remote

import com.google.gson.JsonObject
import com.signagex.ai.adslot.pop.ProofOfPlayRequest
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part

interface ApiService {
    /**
     * Returns the raw response object rather than a parsed PlayerModel: the CMS sends
     * blocks the model does not declare (the organisation details, for one) and Gson would
     * drop every undeclared key before the response reaches SharedPrefsHelper. The caller
     * stores the JSON verbatim and parses PlayerModel out of it.
     */
    @POST("player/connection")
    fun sendPlayerInformation(@Body request: RequestBody): Call<JsonObject>

    @POST("player/ad-campaign-proof-of-play")
    fun reportAdCampaignProofOfPlay(@Body request: ProofOfPlayRequest): Call<ResponseBody>

    /**
     * Content proof of play (docs/PLAYER_PROOF_OF_PLAY_V2.md §2). The body is pre-serialized so
     * the signed `contents_json` string is sent byte for byte as it was signed.
     */
    @POST("player/content-proof-of-play")
    fun reportContentProofOfPlay(@Body body: RequestBody): Call<ResponseBody>

    /** `{ "player_code": … }` → 201 `{ key }` once; 409 `key_exists` afterwards (v2 §3). */
    @POST("player/pop-key")
    fun requestPopKey(@Body body: RequestBody): Call<ResponseBody>

    /** Proof-of-play screenshot upload (v2 §4). */
    @Multipart
    @POST("player/screenshot")
    fun uploadProofScreenshot(@Part parts: List<MultipartBody.Part>): Call<ResponseBody>

    /** CMS "Request debug log": this player's log file (`action_send_logs`). */
    @Multipart
    @POST("player-diagnostics/upload")
    fun uploadDiagnosticLog(@Part parts: List<MultipartBody.Part>): Call<ResponseBody>
}
