package com.signagex.ai.data.repository

import com.google.gson.GsonBuilder
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.remote.ApiService
import com.signagex.ai.utils.TlsCompat
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object Repository {
    private val retrofitInstance: Retrofit by lazy {
        val gson = GsonBuilder().setLenient().create()

        // TLS validation trusts the system CA store PLUS the bundled ISRG (Let's Encrypt)
        // roots, so HTTPS works on old Android (5.x/6.x) whose store predates those roots.
        // Full chain verification still runs — this only adds the missing trust anchors.
        val client = OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .sslSocketFactory(TlsCompat.socketFactory, TlsCompat.trustManager)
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