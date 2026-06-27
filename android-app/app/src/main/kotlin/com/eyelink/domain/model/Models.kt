package com.eyelink.domain.model

/**
 * Represents a paired Android ↔ Windows device.
 */
data class Device(
    val id: String,
    val name: String,
    val address: String,         // IP address
    val port: Int,               // gRPC port (default 50051)
    val publicKeyBase64: String, // ECDH public key
    val sessionToken: String,
    val sessionExpiresAt: Long,  // Unix millis
    val lastConnectedAt: Long,   // Unix millis
    val isPaired: Boolean,
)

/**
 * Connection state machine.
 */
sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Discovering : ConnectionState()
    data class Pairing(val deviceName: String) : ConnectionState()
    data class Connected(val device: Device) : ConnectionState()
    data class Streaming(val device: Device, val streamConfig: StreamConfig) : ConnectionState()
    data class Reconnecting(val device: Device, val attempt: Int, val maxAttempts: Int) : ConnectionState()
    data class Error(val message: String, val cause: Throwable? = null) : ConnectionState()
}

/**
 * Video stream configuration.
 */
data class StreamConfig(
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 30,
    val bitrateKbps: Int = 2000,
    val codec: VideoCodec = VideoCodec.H264,
)

enum class VideoCodec { H264, H265, VP8, VP9, AV1 }

/**
 * File transfer state.
 */
data class FileTransfer(
    val id: String,               // UUID
    val deviceId: String,
    val fileName: String,
    val filePath: String,
    val totalBytes: Long,
    val bytesTransferred: Long,
    val chunksTotal: Int,
    val chunksDone: Int,
    val direction: TransferDirection,
    val state: TransferState,
    val sha256: String,
    val startedAt: Long,
    val completedAt: Long?,
    val error: String?,
) {
    val progressFraction: Float
        get() = if (totalBytes == 0L) 0f else bytesTransferred.toFloat() / totalBytes
}

enum class TransferDirection { SEND, RECEIVE }

enum class TransferState { PENDING, IN_PROGRESS, COMPLETED, FAILED, CANCELLED }

/**
 * Discovered device on LAN (before pairing).
 */
data class DiscoveredDevice(
    val name: String,
    val address: String,
    val port: Int,
    val deviceId: String,
    val discoveredAt: Long,
)

/**
 * Pairing flow state.
 */
sealed class PairingState {
    data object Idle : PairingState()
    data class WaitingForPin(val pin: String, val expiresAt: Long) : PairingState()
    data object Verifying : PairingState()
    data object Success : PairingState()
    data class Failed(val reason: String) : PairingState()
}

/**
 * Result wrapper used throughout domain layer.
 */
sealed class Result<out T> {
    data class Success<T>(val data: T) : Result<T>()
    data class Failure(val error: AppError) : Result<Nothing>()
}

/**
 * Typed application errors — never use generic Exception in domain.
 */
sealed class AppError(
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause) {
    class NetworkError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class AuthError(message: String) : AppError(message)
    class TimeoutError(message: String) : AppError(message)
    class PairingError(message: String) : AppError(message)
    class FileError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class StreamingError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class ControlError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class CryptoError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class StorageError(message: String, cause: Throwable? = null) : AppError(message, cause)
    class UnknownError(message: String, cause: Throwable? = null) : AppError(message, cause)
}
