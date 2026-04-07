package com.signagex.ai.data.remote

import com.signagex.ai.domain.PlayerModel
import okhttp3.RequestBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

interface ApiService {
    @POST("player/connection")
    fun sendPlayerInformation(@Body request: RequestBody): Call<PlayerModel>
}

