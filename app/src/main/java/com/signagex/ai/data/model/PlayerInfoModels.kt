package com.signagex.ai.data.model

import java.io.Serializable

/**
 * Data classes for PlayerInformation return types
 * Provides type-safe data structures instead of using Triple/Pair
 */

data class CpuInfo(
    val architecture: String,
    val processor: String,
    val coreCount: Int
) : Serializable

data class MemoryInfo(
    val totalMemory: Long,
    val availableMemory: Long,
    val usedMemory: Long
) : Serializable

data class BatteryInfo(
    val percentage: Float,
    val voltage: Float,
    val temperature: Float
) : Serializable

data class StorageInfo(
    val totalStorage: String,
    val availableStorage: String
) : Serializable

data class DeviceResolution(
    val width: Int,
    val height: Int,
    val densityDpi: Int
) : Serializable

data class MacAddressInfo(
    val interfaceName: String,
    val macAddress: String
) : Serializable
