package com.signagex.ai.data.repository

import android.annotation.SuppressLint
import android.util.Log
import com.google.gson.GsonBuilder
import com.signagex.ai.data.remote.ApiService
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object Repository {
//    private const val BASE_URL = "https://signagexai.com/v1/"
    private const val BASE_URL = "https://stage.signagexai.com/v1/"
//        private const val BASE_URL = " https://8158-182-191-68-159.ngrok-free.app/"
    private val retrofitInstance: Retrofit by lazy {
        val gson = GsonBuilder().setLenient().create()


        val trustManager = @SuppressLint("CustomX509TrustManager")
        object : X509TrustManager {
            @SuppressLint("TrustAllX509TrustManager")
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            @SuppressLint("TrustAllX509TrustManager")
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }

        val sslContext: SSLContext = SSLContext.getInstance("TLSv1.2").apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }

        val sslSocketFactory = sslContext.socketFactory

        val client = OkHttpClient.Builder()
            .sslSocketFactory(sslSocketFactory, trustManager)
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .client(client)
            .build()
    }
    val apiService: ApiService by lazy {
        retrofitInstance.create(ApiService::class.java)
    }

}