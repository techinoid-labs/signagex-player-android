package com.signagex.ai.data.repository

import com.google.gson.GsonBuilder
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.remote.ApiService
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object Repository {
    private val retrofitInstance: Retrofit by lazy {
        val gson = GsonBuilder().setLenient().create()

        // Use system default TLS validation — no custom TrustManager.
        // This ensures certificate chain verification and protects against MITM attacks.
        val client = OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(BuildConfig.BASE_URL)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .client(client)
            .build()
    }

    val apiService: ApiService by lazy {
        retrofitInstance.create(ApiService::class.java)
    }
}