package com.signagex.ai.data.restriction

import android.util.Log
import com.signagex.ai.domain.model.campaign.Campaign
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class CampaignScheduler(
    private val restrictionEngine: RestrictionEngine,
    private val timePlanner: TimePlanner
) {
    private val TAG = "CampaignScheduler"
    private var monitoringInterval: Long = 30_000L
    private var monitoringJob: Job? = null
    private val isMonitoring = AtomicBoolean(false)
    private val monitoredCampaigns = ConcurrentHashMap<String, MonitoredCampaign>()
    private val validityChangeListeners = mutableListOf<CampaignValidityListener>()
    private val listenersLock = Any()
    private val schedulerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    interface CampaignValidityListener {
        fun onCampaignBecameValid(campaign: Campaign)
        fun onCampaignBecameInvalid(campaign: Campaign, reason: String)
    }

    private data class MonitoredCampaign(
        val campaign: Campaign,
        val lastValidityState: AtomicReference<Boolean> = AtomicReference(false),
        val endTime: AtomicReference<Long?> = AtomicReference(null)
    )

    fun startMonitoring(intervalMs: Long = 30_000L) {
        if (isMonitoring.getAndSet(true)) {
            Log.w(TAG, "Monitoring is already running")
            return
        }

        monitoringInterval = intervalMs
        Log.d(TAG, "Starting campaign monitoring with interval: ${intervalMs}ms")

        monitoringJob = schedulerScope.launch {
            try {
                while (isActive && isMonitoring.get()) {
                    checkCampaignValidity()
                    delay(monitoringInterval)
                }
            } catch (e: CancellationException) {
                Log.d(TAG, "Monitoring cancelled")
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error in monitoring loop: ${e.message}", e)
            }
        }
    }

    fun stopMonitoring() {
        if (!isMonitoring.getAndSet(false)) {
            Log.w(TAG, "Monitoring is not running")
            return
        }

        Log.d(TAG, "Stopping campaign monitoring")
        monitoringJob?.cancel()
        monitoringJob = null
    }

    fun registerCampaign(campaign: Campaign) {
        try {
            if (campaign.campaign_id.isBlank()) {
                Log.w(TAG, "Cannot register campaign with empty ID")
                return
            }

            val initialValidity =
                restrictionEngine.isCampaignScheduled(campaign.campaign_schedule, campaign.player_tags)
            val endTime = restrictionEngine.getCampaignEndTime(campaign.campaign_schedule)

            val monitored = MonitoredCampaign(
                campaign = campaign,
                lastValidityState = AtomicReference(initialValidity),
                endTime = AtomicReference(endTime)
            )

            monitoredCampaigns[campaign.campaign_id] = monitored
            Log.d(TAG, "Registered campaign ${campaign.campaign_id} for monitoring. Initial validity: $initialValidity")

            if (initialValidity && !isMonitoring.get()) {
                startMonitoring()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error registering campaign ${campaign.campaign_id}: ${e.message}", e)
        }
    }

    fun unregisterCampaign(campaignId: String) {
        try {
            monitoredCampaigns.remove(campaignId)
            Log.d(TAG, "Unregistered campaign $campaignId from monitoring")

            if (monitoredCampaigns.isEmpty() && isMonitoring.get()) {
                stopMonitoring()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering campaign $campaignId: ${e.message}", e)
        }
    }

    fun unregisterAllCampaigns() {
        try {
            val count = monitoredCampaigns.size
            monitoredCampaigns.clear()
            Log.d(TAG, "Unregistered all $count campaigns from monitoring")
            stopMonitoring()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering all campaigns: ${e.message}", e)
        }
    }

    fun addValidityChangeListener(listener: CampaignValidityListener) {
        synchronized(listenersLock) {
            if (!validityChangeListeners.contains(listener)) {
                validityChangeListeners.add(listener)
                Log.d(TAG, "Added validity change listener. Total listeners: ${validityChangeListeners.size}")
            }
        }
    }

    fun removeValidityChangeListener(listener: CampaignValidityListener) {
        synchronized(listenersLock) {
            validityChangeListeners.remove(listener)
            Log.d(TAG, "Removed validity change listener. Total listeners: ${validityChangeListeners.size}")
        }
    }

    private fun checkCampaignValidity() {
        try {
            val currentTime = System.currentTimeMillis()
            val campaignsToCheck = monitoredCampaigns.values.toList()

            if (campaignsToCheck.isEmpty()) return

            campaignsToCheck.forEach { monitored ->
                try {
                    val campaign = monitored.campaign
                    if (campaign.campaign_id.isBlank()) {
                        Log.w(TAG, "Skipping campaign with blank ID")
                        return@forEach
                    }

                    val previousValidity = monitored.lastValidityState.get()
                    val endTime = monitored.endTime.get()
                    val hasReachedEndTime = endTime != null && currentTime >= endTime

                    if (hasReachedEndTime) {
                        if (previousValidity) {
                            Log.d(TAG, "Campaign ${campaign.campaign_id} reached end time at ${endTime}. Marking as invalid.")
                            monitored.lastValidityState.set(false)
                            notifyCampaignBecameInvalid(campaign, "end_time_reached")
                        }
                        return@forEach
                    }

                    val currentValidity = try {
                        restrictionEngine.isCampaignScheduled(
                            campaign.campaign_schedule, campaign.player_tags
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Error checking campaign schedule for ${campaign.campaign_id}: ${e.message}", e)
                        previousValidity
                    }

                    if (currentValidity != previousValidity || monitored.endTime.get() == null) {
                        val newEndTime = try {
                            restrictionEngine.getCampaignEndTime(campaign.campaign_schedule)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error getting end time for campaign ${campaign.campaign_id}: ${e.message}", e)
                            null
                        }
                        monitored.endTime.set(newEndTime)
                    }

                    if (currentValidity != previousValidity) {
                        monitored.lastValidityState.set(currentValidity)

                        if (currentValidity) {
                            Log.d(TAG, "Campaign ${campaign.campaign_id} (${campaign.campaign_name}) became valid (was invalid)")
                            notifyCampaignBecameValid(campaign)
                        } else {
                            Log.d(TAG, "Campaign ${campaign.campaign_id} (${campaign.campaign_name}) became invalid (was valid)")
                            notifyCampaignBecameInvalid(campaign, "schedule_changed")
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking validity for campaign ${monitored.campaign.campaign_id}: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Critical error in checkCampaignValidity: ${e.message}", e)
        }
    }

    private fun notifyCampaignBecameValid(campaign: Campaign) {
        synchronized(listenersLock) {
            validityChangeListeners.toList().forEach { listener ->
                try {
                    listener.onCampaignBecameValid(campaign)
                } catch (e: Exception) {
                    Log.e(TAG, "Error notifying listener of campaign validity: ${e.message}", e)
                }
            }
        }
    }

    private fun notifyCampaignBecameInvalid(campaign: Campaign, reason: String) {
        synchronized(listenersLock) {
            validityChangeListeners.toList().forEach { listener ->
                try {
                    listener.onCampaignBecameInvalid(campaign, reason)
                } catch (e: Exception) {
                    Log.e(TAG, "Error notifying listener of campaign invalidity: ${e.message}", e)
                }
            }
        }
    }

    fun isCampaignCurrentlyValid(campaignId: String): Boolean {
        return try {
            monitoredCampaigns[campaignId]?.lastValidityState?.get() ?: false
        } catch (e: Exception) {
            Log.e(TAG, "Error checking campaign validity: ${e.message}", e)
            false
        }
    }

    fun cleanup() {
        try {
            stopMonitoring()
            unregisterAllCampaigns()
            synchronized(listenersLock) {
                validityChangeListeners.clear()
            }
            schedulerScope.cancel()
            Log.d(TAG, "CampaignScheduler cleaned up")
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup: ${e.message}", e)
        }
    }
}
