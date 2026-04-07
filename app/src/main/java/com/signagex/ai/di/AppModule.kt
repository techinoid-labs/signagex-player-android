package com.signagex.ai.di

import android.app.Application
import android.content.Context
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.remote.ApiService
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.restriction.CampaignScheduler
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.data.restriction.TimePlanner
import com.signagex.ai.playlist.CampaignCycler
import com.signagex.ai.utils.LogQueueManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    private const val BASE_URL = "https://225c-182-191-74-193.ngrok-free.app/player/connection/"

    @Provides
    fun getApiService(): ApiService {
        return Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }

    @Provides
    fun getRepository(apiService: ApiService): Repository {
        return Repository
    }

    @Provides
    @Singleton
    fun providePlaylist(): CampaignCycler {
        return CampaignCycler()
    }

    @Provides
    @Singleton
    fun provideContext(application: Application): Context {
        return application.applicationContext
    }

    @Singleton
    @Provides
    fun provideMqttClientHelper(context: Context): MqttClientHelper {
        return MqttClientHelper(context)
    }

    @Singleton
    @Provides
    fun provideSharedPref(context: Context): SharedPrefsHelper {
        return SharedPrefsHelper(context)
    }

    @Singleton
    @Provides
    fun provideLogQueueManager(): LogQueueManager {
        return LogQueueManager()
    }


    @Singleton
    @Provides
    fun provideRestrictionEngine(): RestrictionEngine {
        return RestrictionEngine()
    }

    @Singleton
    @Provides
    fun provideTimePlanner(): TimePlanner {
        return TimePlanner()
    }

    @Singleton
    @Provides
    fun provideCampaignScheduler(
        restrictionEngine: RestrictionEngine,
        timePlanner: TimePlanner
    ): CampaignScheduler {
        return CampaignScheduler(restrictionEngine, timePlanner)
    }
}