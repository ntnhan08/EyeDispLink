package com.eyelink.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.eyelink.data.local.DeviceDao
import com.eyelink.data.local.DeviceEntity
import com.eyelink.data.local.FileTransferDao
import com.eyelink.data.local.FileTransferEntity
import com.eyelink.data.local.ReceivedChunkEntity
import com.eyelink.domain.model.*
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.FileTransferRepository
import com.eyelink.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject

// ─── DeviceRepositoryImpl ─────────────────────────────────────────────────────

class DeviceRepositoryImpl @Inject constructor(
    private val deviceDao: DeviceDao,
) : DeviceRepository {

    override fun observePairedDevices(): Flow<List<Device>> =
        deviceDao.observePairedDevices().map { entities -> entities.map { it.toDomain() } }

    override suspend fun getPairedDevice(deviceId: String): Device? =
        deviceDao.getDevice(deviceId)?.toDomain()

    override suspend fun savePairedDevice(device: Device): Result<Unit> = runCatching {
        deviceDao.upsert(device.toEntity())
    }.fold(
        onSuccess = { Result.Success(Unit) },
        onFailure = { Result.Failure(AppError.StorageError("Failed to save device", it)) },
    )

    override suspend fun deletePairedDevice(deviceId: String): Result<Unit> = runCatching {
        deviceDao.delete(deviceId)
    }.fold(
        onSuccess = { Result.Success(Unit) },
        onFailure = { Result.Failure(AppError.StorageError("Failed to delete device", it)) },
    )

    override suspend fun updateLastConnected(deviceId: String, timestamp: Long) {
        deviceDao.updateLastConnected(deviceId, timestamp)
    }

    override suspend fun updateSessionToken(deviceId: String, token: String, expiresAt: Long) {
        deviceDao.updateSession(deviceId, token, expiresAt)
    }
}

// ─── FileTransferRepositoryImpl ───────────────────────────────────────────────

class FileTransferRepositoryImpl @Inject constructor(
    private val fileTransferDao: FileTransferDao,
) : FileTransferRepository {

    override fun observeActiveTransfers(): Flow<List<FileTransfer>> =
        fileTransferDao.observeActiveTransfers()
            .map { entities -> entities.map { it.toDomain() } }

    override suspend fun getTransfer(transferId: String): FileTransfer? =
        fileTransferDao.getTransfer(transferId)?.toDomain()

    override suspend fun createTransfer(transfer: FileTransfer): Result<Unit> = runCatching {
        fileTransferDao.upsert(transfer.toEntity())
    }.fold(
        onSuccess = { Result.Success(Unit) },
        onFailure = { Result.Failure(AppError.StorageError("Failed to create transfer", it)) },
    )

    override suspend fun updateTransferProgress(
        transferId: String,
        bytesTransferred: Long,
        chunksDone: Int,
    ) {
        fileTransferDao.updateProgress(transferId, bytesTransferred, chunksDone)
    }

    override suspend fun completeTransfer(transferId: String) {
        fileTransferDao.markCompleted(transferId, System.currentTimeMillis())
    }

    override suspend fun failTransfer(transferId: String, error: String) {
        fileTransferDao.markFailed(transferId, error)
    }

    override suspend fun cancelTransfer(transferId: String) {
        fileTransferDao.markCancelled(transferId)
    }

    override suspend fun getReceivedChunks(transferId: String): List<Int> =
        fileTransferDao.getReceivedChunks(transferId)

    suspend fun recordReceivedChunk(transferId: String, chunkIndex: Int) {
        fileTransferDao.insertReceivedChunk(ReceivedChunkEntity(transferId, chunkIndex))
    }
}

// ─── SettingsRepositoryImpl ───────────────────────────────────────────────────

class SettingsRepositoryImpl @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    private object Keys {
        val GRPC_PORT = intPreferencesKey("grpc_port")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val STREAM_WIDTH = intPreferencesKey("stream_width")
        val STREAM_HEIGHT = intPreferencesKey("stream_height")
        val STREAM_FPS = intPreferencesKey("stream_fps")
        val STREAM_BITRATE = intPreferencesKey("stream_bitrate_kbps")
        val STREAM_CODEC = stringPreferencesKey("stream_codec")
        val AUTO_ACCEPT = booleanPreferencesKey("auto_accept")
    }

    private val prefs: Flow<Preferences> = dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences())
            else throw e
        }

    override suspend fun getGrpcPort(): Int =
        prefs.first()[Keys.GRPC_PORT] ?: 50051

    override suspend fun setGrpcPort(port: Int) {
        dataStore.edit { it[Keys.GRPC_PORT] = port }
    }

    override suspend fun getDeviceName(): String =
        prefs.first()[Keys.DEVICE_NAME] ?: android.os.Build.MODEL

    override suspend fun setDeviceName(name: String) {
        dataStore.edit { it[Keys.DEVICE_NAME] = name }
    }

    override suspend fun getDefaultStreamConfig(): StreamConfig = prefs.first().let { p ->
        StreamConfig(
            width = p[Keys.STREAM_WIDTH] ?: 1280,
            height = p[Keys.STREAM_HEIGHT] ?: 720,
            fps = p[Keys.STREAM_FPS] ?: 30,
            bitrateKbps = p[Keys.STREAM_BITRATE] ?: 2000,
            codec = p[Keys.STREAM_CODEC]?.let { VideoCodec.valueOf(it) } ?: VideoCodec.H264,
        )
    }

    override suspend fun setDefaultStreamConfig(config: StreamConfig) {
        dataStore.edit { p ->
            p[Keys.STREAM_WIDTH] = config.width
            p[Keys.STREAM_HEIGHT] = config.height
            p[Keys.STREAM_FPS] = config.fps
            p[Keys.STREAM_BITRATE] = config.bitrateKbps
            p[Keys.STREAM_CODEC] = config.codec.name
        }
    }

    override suspend fun isAutoAcceptEnabled(): Boolean =
        prefs.first()[Keys.AUTO_ACCEPT] ?: false

    override suspend fun setAutoAcceptEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_ACCEPT] = enabled }
    }
}

// ─── Mappers ─────────────────────────────────────────────────────────────────

private fun DeviceEntity.toDomain() = Device(
    id = id,
    name = name,
    address = address,
    port = port,
    publicKeyBase64 = publicKeyBase64,
    sessionToken = sessionToken,
    sessionExpiresAt = sessionExpiresAt,
    lastConnectedAt = lastConnectedAt,
    isPaired = isPaired,
)

private fun Device.toEntity() = DeviceEntity(
    id = id,
    name = name,
    address = address,
    port = port,
    publicKeyBase64 = publicKeyBase64,
    sessionToken = sessionToken,
    sessionExpiresAt = sessionExpiresAt,
    lastConnectedAt = lastConnectedAt,
    isPaired = isPaired,
)

private fun FileTransferEntity.toDomain() = FileTransfer(
    id = id,
    deviceId = deviceId,
    fileName = fileName,
    filePath = filePath,
    totalBytes = totalBytes,
    bytesTransferred = bytesTransferred,
    chunksTotal = chunksTotal,
    chunksDone = chunksDone,
    direction = TransferDirection.valueOf(direction),
    state = TransferState.valueOf(state),
    sha256 = sha256,
    startedAt = startedAt,
    completedAt = completedAt,
    error = error,
)

private fun FileTransfer.toEntity() = FileTransferEntity(
    id = id,
    deviceId = deviceId,
    fileName = fileName,
    filePath = filePath,
    totalBytes = totalBytes,
    bytesTransferred = bytesTransferred,
    chunksTotal = chunksTotal,
    chunksDone = chunksDone,
    direction = direction.name,
    state = state.name,
    sha256 = sha256,
    startedAt = startedAt,
    completedAt = completedAt,
    error = error,
)
