package com.eyelink.domain.usecase

import com.eyelink.domain.model.*
import com.eyelink.domain.repository.*
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ObservePairedDevicesUseCase @Inject constructor(
    private val deviceRepository: DeviceRepository,
) {
    operator fun invoke(): Flow<List<Device>> =
        deviceRepository.observePairedDevices()
}

class GetPairedDeviceUseCase @Inject constructor(
    private val deviceRepository: DeviceRepository,
) {
    suspend operator fun invoke(deviceId: String): Device? =
        deviceRepository.getPairedDevice(deviceId)
}

class RemovePairedDeviceUseCase @Inject constructor(
    private val deviceRepository: DeviceRepository,
) {
    suspend operator fun invoke(deviceId: String): Result<Unit> =
        deviceRepository.deletePairedDevice(deviceId)
}

class StartDeviceDiscoveryUseCase @Inject constructor(
    private val discoveryRepository: DiscoveryRepository,
) {
    fun observeDiscoveredDevices(): Flow<List<DiscoveredDevice>> =
        discoveryRepository.discoverDevices()

    suspend fun start() = discoveryRepository.startDiscovery()
    suspend fun stop() = discoveryRepository.stopDiscovery()
}

class ObserveFileTransfersUseCase @Inject constructor(
    private val fileTransferRepository: FileTransferRepository,
) {
    operator fun invoke(): Flow<List<FileTransfer>> =
        fileTransferRepository.observeActiveTransfers()
}

class CancelFileTransferUseCase @Inject constructor(
    private val fileTransferRepository: FileTransferRepository,
) {
    suspend operator fun invoke(transferId: String) =
        fileTransferRepository.cancelTransfer(transferId)
}
