package com.signagex.ai.di

import android.app.Application
import android.content.Context
import com.signagex.ai.data.mqtt.MqttClientHelper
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
import javax.inject.Singleton

// SGX-006 / SGX-022: Removed dead ngrok BASE_URL, unused getApiService() and getRepository().
// All API calls use Repository.apiService (singleton object) directly. No Hilt DI needed for it.
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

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