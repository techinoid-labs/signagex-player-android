package com.signagex.ai.data.remote

import com.google.gson.JsonObject
import com.signagex.ai.adslot.pop.ProofOfPlayRequest
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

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
}

