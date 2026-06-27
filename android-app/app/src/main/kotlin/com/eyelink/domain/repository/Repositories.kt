package com.eyelink.domain.repository

import com.eyelink.domain.model.*
import kotlinx.coroutines.flow.Flow

interface DeviceRepository {
    fun observePairedDevices(): Flow<List<Device>>
    suspend fun getPairedDevice(deviceId: String): Device?
    suspend fun savePairedDevice(device: Device): Result<Unit>
    suspend fun deletePairedDevice(deviceId: String): Result<Unit>
    suspend fun updateLastConnected(deviceId: String, timestamp: Long)
    suspend fun updateSessionToken(deviceId: String, token: String, expiresAt: Long)
}

interface DiscoveryRepository {
    fun discoverDevices(): Flow<List<DiscoveredDevice>>
    suspend fun startDiscovery()
    suspend fun stopDiscovery()
}

interface FileTransferRepository {
    fun observeActiveTransfers(): Flow<List<FileTransfer>>
    suspend fun getTransfer(transferId: String): FileTransfer?
    suspend fun createTransfer(transfer: FileTransfer): Result<Unit>
    suspend fun updateTransferProgress(
        transferId: String,
        bytesTransferred: Long,
        chunksDone: Int,
    )
    suspend fun completeTransfer(transferId: String)
    suspend fun failTransfer(transferId: String, error: String)
    suspend fun cancelTransfer(transferId: String)
    suspend fun getReceivedChunks(transferId: String): List<Int>
}

interface SettingsRepository {
    suspend fun getGrpcPort(): Int
    suspend fun setGrpcPort(port: Int)
    suspend fun getDeviceName(): String
    suspend fun setDeviceName(name: String)
    suspend fun getDefaultStreamConfig(): StreamConfig
    suspend fun setDefaultStreamConfig(config: StreamConfig)
    suspend fun isAutoAcceptEnabled(): Boolean
    suspend fun setAutoAcceptEnabled(enabled: Boolean)
}
