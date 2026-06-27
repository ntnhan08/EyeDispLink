package com.eyelink.core.grpc

import android.util.Log
import com.eyelink.BuildConfig
import com.eyelink.core.crypto.CryptoManager
import com.eyelink.domain.model.*
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.FileTransferRepository
import com.eyelink.features.remotecontrol.EyeLinkAccessibilityService
import com.eyelink.grpc.proto.*
import com.google.protobuf.ByteString
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "EyeLinkGrpcServer"

/**
 * gRPC server running on Android — listens on port 50051.
 *
 * Windows connects to this server. Services exposed:
 *  - PairingService  : handshake + PIN verification
 *  - StreamingService: SDP + ICE exchange
 *  - ControlService  : bidirectional control event stream
 *  - FileTransferService: chunked file upload/download
 *  - SystemService   : heartbeat keepalive
 *
 * ADR-009: Android is both gRPC client (for outbound) and server (for inbound from Windows).
 */
@Singleton
class EyeLinkGrpcServer @Inject constructor(
    private val pairingServiceImpl: PairingServiceImpl,
    private val streamingServiceImpl: StreamingServiceImpl,
    private val controlServiceImpl: ControlServiceImpl,
    private val fileTransferServiceImpl: FileTransferServiceImpl,
    private val systemServiceImpl: SystemServiceImpl,
) {
    private var server: Server? = null
    private var port: Int = BuildConfig.GRPC_PORT

    fun start(port: Int = BuildConfig.GRPC_PORT) {
        this.port = port
        server = ServerBuilder.forPort(port)
            .addService(pairingServiceImpl)
            .addService(streamingServiceImpl)
            .addService(controlServiceImpl)
            .addService(fileTransferServiceImpl)
            .addService(systemServiceImpl)
            .maxInboundMessageSize(16 * 1024 * 1024)  // 16MB — file chunks
            .build()
            .start()
        Log.i(TAG, "gRPC server started on port $port")
    }

    fun stop() {
        server?.shutdown()
        if (server?.awaitTermination(5, TimeUnit.SECONDS) == false) {
            server?.shutdownNow()
            Log.w(TAG, "gRPC server forced shutdown")
        }
        Log.i(TAG, "gRPC server stopped")
    }

    val isRunning: Boolean get() = server?.isTerminated == false && server?.isShutdown == false
}

// ─── Pairing Service Implementation ──────────────────────────────────────────

class PairingServiceImpl @Inject constructor(
    private val cryptoManager: CryptoManager,
    private val deviceRepository: DeviceRepository,
) : PairingServiceGrpc.PairingServiceImplBase() {

    // Active pairing sessions: nonce → (ecdhKeyPair, pin, expiresAt)
    private data class PairingSession(
        val nonce: String,
        val pin: String,
        val sharedSecret: ByteArray,
        val requesterPublicKey: ByteArray,
        val expiresAt: Long,
    )
    private val sessions = ConcurrentHashMap<String, PairingSession>()

    private var localKeyPair = cryptoManager.generateKeyPair()

    override fun initiatePairing(
        request: PairRequest,
        responseObserver: StreamObserver<PairResponse>,
    ) {
        Log.d(TAG, "InitiatePairing from ${request.requesterDeviceId}")

        // Validate input
        if (request.requesterDeviceId.isBlank()) {
            responseObserver.onError(
                StatusException(Status.INVALID_ARGUMENT.withDescription("device_id required"))
            )
            return
        }

        val remotePublicKeyBytes = request.ecdhPublicKey.toByteArray()
        if (remotePublicKeyBytes.size != 65) {
            responseObserver.onError(
                StatusException(Status.INVALID_ARGUMENT.withDescription("Invalid ECDH key"))
            )
            return
        }

        // Check if already paired
        val alreadyPaired = runBlocking {
            deviceRepository.getPairedDevice(request.requesterDeviceId)
        }
        if (alreadyPaired != null && alreadyPaired.sessionExpiresAt > System.currentTimeMillis()) {
            responseObserver.onNext(
                pairResponse {
                    ecdhPublicKey = ByteString.copyFrom(cryptoManager.encodePublicKey(localKeyPair.public))
                    sessionNonce = ""
                    pinExpiresAt = 0L
                    status = PairStatus.PAIR_STATUS_ALREADY_PAIRED
                }
            )
            responseObserver.onCompleted()
            return
        }

        // Generate shared secret + nonce + PIN
        val remotePublicKey = runCatching {
            cryptoManager.decodePublicKey(remotePublicKeyBytes)
        }.getOrElse {
            responseObserver.onError(
                StatusException(Status.INVALID_ARGUMENT.withDescription("Cannot decode ECDH key"))
            )
            return
        }

        val sharedSecret = cryptoManager.computeSharedSecret(localKeyPair.private, remotePublicKey)
        val nonce = UUID.randomUUID().toString()
        val expiresAt = System.currentTimeMillis() + (BuildConfig.PIN_EXPIRE_SEC * 1000L)

        // Derive PIN from nonce (6 digits, shown on Android screen)
        val pinHashInput = cryptoManager.sha256(nonce.toByteArray())
        val pin = (((pinHashInput[0].toInt() and 0xFF) * 65536 +
                    (pinHashInput[1].toInt() and 0xFF) * 256 +
                    (pinHashInput[2].toInt() and 0xFF)) % 1_000_000)
            .toString()
            .padStart(6, '0')

        sessions[nonce] = PairingSession(
            nonce = nonce,
            pin = pin,
            sharedSecret = sharedSecret,
            requesterPublicKey = remotePublicKeyBytes,
            expiresAt = expiresAt,
        )

        // Broadcast PIN to UI
        PinBroadcast.currentPin = pin
        PinBroadcast.pinExpiresAt = expiresAt
        Log.d(TAG, "PIN generated: $pin (expires in ${BuildConfig.PIN_EXPIRE_SEC}s)")

        responseObserver.onNext(
            pairResponse {
                ecdhPublicKey = ByteString.copyFrom(cryptoManager.encodePublicKey(localKeyPair.public))
                sessionNonce = nonce
                pinExpiresAt = expiresAt
                status = PairStatus.PAIR_STATUS_PENDING_PIN
            }
        )
        responseObserver.onCompleted()
    }

    override fun confirmPairing(
        request: PinConfirmRequest,
        responseObserver: StreamObserver<SessionToken>,
    ) {
        Log.d(TAG, "ConfirmPairing from ${request.requesterDeviceId}")

        val session = sessions[request.sessionNonce]
        if (session == null || System.currentTimeMillis() > session.expiresAt) {
            responseObserver.onNext(
                sessionToken {
                    success = false
                    error = "Session expired or not found"
                }
            )
            responseObserver.onCompleted()
            return
        }

        // Verify PIN hash
        val expectedHash = cryptoManager.derivePinHash(session.pin, request.sessionNonce)
        if (!expectedHash.equals(request.pinHash, ignoreCase = true)) {
            Log.w(TAG, "PIN verification failed for ${request.requesterDeviceId}")
            responseObserver.onNext(sessionToken { success = false; error = "Invalid PIN" })
            responseObserver.onCompleted()
            return
        }

        // Generate session token
        val token = cryptoManager.generateSessionToken(
            session.sharedSecret,
            request.requesterDeviceId,
            request.timestamp,
        )
        val expiresAt = System.currentTimeMillis() + BuildConfig.SESSION_EXPIRE_MILLIS

        // Persist device
        val device = Device(
            id = request.requesterDeviceId,
            name = "Windows-${request.requesterDeviceId.takeLast(8)}",
            address = "",  // Filled by ConnectionService from gRPC peer address
            port = BuildConfig.GRPC_PORT,
            publicKeyBase64 = android.util.Base64.encodeToString(
                session.requesterPublicKey, android.util.Base64.NO_WRAP
            ),
            sessionToken = token,
            sessionExpiresAt = expiresAt,
            lastConnectedAt = System.currentTimeMillis(),
            isPaired = true,
        )
        runBlocking { deviceRepository.savePairedDevice(device) }

        sessions.remove(request.sessionNonce)
        PinBroadcast.currentPin = null
        Log.i(TAG, "Paired with ${request.requesterDeviceId} ✓")

        responseObserver.onNext(
            sessionToken {
                this.token = token
                this.expiresAt = expiresAt
                success = true
            }
        )
        responseObserver.onCompleted()
    }

    override fun getDeviceInfo(request: Empty, responseObserver: StreamObserver<DeviceInfo>) {
        responseObserver.onNext(
            deviceInfo {
                deviceId = android.os.Build.ID
                deviceName = android.os.Build.MODEL
                osVersion = "Android ${android.os.Build.VERSION.RELEASE}"
                appVersion = BuildConfig.VERSION_NAME
                screenWidth = 0   // Filled by ScreenCaptureSession when available
                screenHeight = 0
                screenDpi = 0
            }
        )
        responseObserver.onCompleted()
    }

    override fun revokePairing(request: RevokePairRequest, responseObserver: StreamObserver<Empty>) {
        runBlocking { deviceRepository.deletePairedDevice(request.requesterDeviceId) }
        Log.i(TAG, "Revoked pairing: ${request.requesterDeviceId}")
        responseObserver.onNext(empty {})
        responseObserver.onCompleted()
    }
}

// ─── Streaming Service (SDP/ICE signaling) ───────────────────────────────────

class StreamingServiceImpl @Inject constructor() : StreamingServiceGrpc.StreamingServiceImplBase() {

    // AtomicReference for lock-free offer/answer exchange
    private val pendingOffer = java.util.concurrent.atomic.AtomicReference<SDPMessage?>(null)
    private val pendingAnswer = java.util.concurrent.atomic.AtomicReference<SDPMessage?>(null)

    // Live stream stats updated by ScreenCaptureSession via callback
    @Volatile var currentStatus: StreamStatus = streamStatus { isStreaming = false }

    override fun sendSDP(request: SDPMessage, responseObserver: StreamObserver<Empty>) {
        Log.d(TAG, "Received SDP type=${request.sdpType}")
        when (request.sdpType) {
            "offer"  -> pendingOffer.set(request)
            "answer" -> pendingAnswer.set(request)
            "ice"    -> SdpBroadcast.pendingIceCandidates.add(request)
            else     -> Log.w(TAG, "Unknown SDP type: ${request.sdpType}")
        }
        responseObserver.onNext(empty {})
        responseObserver.onCompleted()
    }

    override fun receiveSDP(request: Empty, responseObserver: StreamObserver<SDPMessage>) {
        // Windows polls for the offer that Android pushed; Android polls for the answer.
        // Return whichever message is present (offer takes priority — Android is sender).
        val msg = pendingOffer.getAndSet(null) ?: pendingAnswer.getAndSet(null)
        if (msg == null) {
            responseObserver.onError(
                StatusException(Status.NOT_FOUND.withDescription("No SDP pending"))
            )
            return
        }
        responseObserver.onNext(msg)
        responseObserver.onCompleted()
    }

    override fun iCEExchange(responseObserver: StreamObserver<ICECandidate>): StreamObserver<ICECandidate> {
        return object : StreamObserver<ICECandidate> {
            override fun onNext(candidate: ICECandidate) {
                Log.d(TAG, "ICE received: ${candidate.sdpMid}")
                IceBroadcast.onIceCandidateReceived?.invoke(candidate)
            }
            override fun onError(t: Throwable) { Log.w(TAG, "ICE stream error", t) }
            override fun onCompleted() { responseObserver.onCompleted() }
        }
    }

    override fun setStreamConfig(request: com.eyelink.grpc.proto.StreamConfig, responseObserver: StreamObserver<com.eyelink.grpc.proto.StreamStatus>) {
        // Config is applied by ScreenCaptureSession; return current status
        responseObserver.onNext(currentStatus)
        responseObserver.onCompleted()
    }

    override fun getStreamStatus(request: Empty, responseObserver: StreamObserver<com.eyelink.grpc.proto.StreamStatus>) {
        responseObserver.onNext(currentStatus)
        responseObserver.onCompleted()
    }
}

// ─── Control Service ─────────────────────────────────────────────────────────

class ControlServiceImpl @Inject constructor() : ControlServiceGrpc.ControlServiceImplBase() {

    override fun controlStream(responseObserver: StreamObserver<ControlAck>): StreamObserver<ControlEvent> {
        return object : StreamObserver<ControlEvent> {
            override fun onNext(event: ControlEvent) {
                val success = EyeLinkAccessibilityService.dispatch(event)
                if (!success) {
                    Log.w(TAG, "Accessibility service not enabled — control event dropped")
                }
                responseObserver.onNext(
                    controlAck {
                        timestamp = System.currentTimeMillis()
                        this.success = success
                        if (!success) error = "AccessibilityService not enabled"
                    }
                )
            }
            override fun onError(t: Throwable) { Log.w(TAG, "ControlStream error", t) }
            override fun onCompleted() { responseObserver.onCompleted() }
        }
    }
}

// ─── File Transfer Service ────────────────────────────────────────────────────

class FileTransferServiceImpl @Inject constructor(
    private val cryptoManager: CryptoManager,
    private val fileTransferRepository: FileTransferRepository,
) : FileTransferServiceGrpc.FileTransferServiceImplBase() {

    override fun uploadFile(responseObserver: StreamObserver<FileTransferResult>): StreamObserver<FileChunk> {
        var fileId: String? = null
        var fileName: String? = null
        var totalBytes: Long = 0
        var totalChunks: Int = 0
        var tempFile: File? = null
        var outputStream: FileOutputStream? = null
        var bytesReceived = 0L
        var chunksReceived = 0

        return object : StreamObserver<FileChunk> {
            // Salt extracted from the first chunk's encoded sessionToken
            private var fileKey: javax.crypto.SecretKey? = null

            override fun onNext(chunk: FileChunk) {
                // Init on first chunk
                if (fileId == null) {
                    fileId = chunk.fileId
                    fileName = chunk.fileName
                    totalBytes = chunk.fileSize
                    totalChunks = chunk.totalChunks

                    val dir = android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    ).also { it.mkdirs() }

                    tempFile = File(dir, "${chunk.fileName}.tmp")
                    outputStream = FileOutputStream(tempFile)
                    Log.d(TAG, "Receiving file: ${chunk.fileName} (${chunk.fileSize} bytes)")

                    // Parse salt from first chunk's sessionToken: "salt:<hexSalt>:<realToken>"
                    val tokenField = chunk.sessionToken
                    val salt: ByteArray
                    val realToken: String
                    if (tokenField.startsWith("salt:")) {
                        val parts = tokenField.split(":", limit = 3)
                        // parts[0]="salt", parts[1]=hexSalt, parts[2]=realToken
                        salt = if (parts.size == 3) {
                            parts[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                        } else {
                            ByteArray(16)  // fallback — should not happen
                        }
                        realToken = if (parts.size == 3) parts[2] else tokenField
                    } else {
                        salt = ByteArray(16)
                        realToken = tokenField
                    }

                    fileKey = cryptoManager.deriveKey(
                        secret = realToken.toByteArray(),
                        info = "file:${chunk.fileId}",
                        salt = salt,
                    )
                }

                val key = fileKey ?: run {
                    Log.e(TAG, "No file key — skipping chunk ${chunk.chunkIndex}")
                    return
                }

                // Decrypt chunk: IV prepended to ciphertext
                val iv = chunk.chunkIv.toByteArray()
                val ciphertext = chunk.data.toByteArray()
                val ivAndCiphertext = iv + ciphertext

                val plaintext = runCatching {
                    cryptoManager.decrypt(key, ivAndCiphertext)
                }.getOrElse { e ->
                    Log.e(TAG, "Decryption failed chunk ${chunk.chunkIndex}", e)
                    return
                }

                // Verify SHA-256 integrity
                val expectedHash = chunk.chunkSha256.toByteArray()
                val actualHash = cryptoManager.sha256(plaintext)
                if (!expectedHash.contentEquals(actualHash)) {
                    Log.e(TAG, "SHA-256 mismatch chunk ${chunk.chunkIndex} — data corrupted")
                    return
                }

                outputStream?.write(plaintext)
                bytesReceived += plaintext.size
                chunksReceived++

                runBlocking {
                    fileTransferRepository.updateTransferProgress(
                        fileId!!, bytesReceived, chunksReceived
                    )
                }
            }

            override fun onError(t: Throwable) {
                Log.e(TAG, "Upload stream error", t)
                outputStream?.close()
                tempFile?.delete()
                fileId?.let { id ->
                    runBlocking { fileTransferRepository.failTransfer(id, t.message ?: "Stream error") }
                }
            }

            override fun onCompleted() {
                outputStream?.flush()
                outputStream?.close()

                // Rename temp → final filename
                val finalFile = tempFile?.let { tmp ->
                    File(tmp.parent, fileName ?: "received_file")
                }
                tempFile?.renameTo(finalFile)

                fileId?.let { id -> runBlocking { fileTransferRepository.completeTransfer(id) } }
                Log.i(TAG, "File received: $fileName ($bytesReceived bytes)")

                responseObserver.onNext(
                    fileTransferResult {
                        this.fileId = fileId ?: ""
                        success = true
                        this.bytesReceived = bytesReceived
                        savedPath = finalFile?.absolutePath ?: ""
                    }
                )
                responseObserver.onCompleted()
            }
        }
    }

    override fun downloadFile(
        request: FileRequest,
        responseObserver: StreamObserver<FileChunk>,
    ) {
        val file = File(request.filePath)
        if (!file.exists()) {
            responseObserver.onError(
                StatusException(Status.NOT_FOUND.withDescription("File not found: ${request.filePath}"))
            )
            return
        }

        val chunkSize = BuildConfig.FILE_CHUNK_SIZE
        val totalBytes = file.length()
        val totalChunks = ((totalBytes + chunkSize - 1) / chunkSize).toInt()
        val fileKey = cryptoManager.deriveKey(
            secret = request.sessionToken.toByteArray(),
            info = "file:${request.fileId}",
            salt = ByteArray(16),
        )

        file.inputStream().use { stream ->
            val buffer = ByteArray(chunkSize)
            var chunkIndex = 0
            // Generate a random salt per file transfer; embed in first chunk's sessionToken
            // as "salt:<hex>:<original_token>" so receiver can reconstruct the key.
            val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            val saltHex = salt.joinToString("") { "%02x".format(it) }
            val fileKey = cryptoManager.deriveKey(
                secret = request.sessionToken.toByteArray(),
                info = "file:${request.fileId}",
                salt = salt,
            )

            while (true) {
                val bytesRead = stream.read(buffer)
                if (bytesRead == -1) break

                val chunk = buffer.copyOf(bytesRead)
                val chunkHash = cryptoManager.sha256(chunk)
                val encrypted = cryptoManager.encrypt(fileKey, chunk)
                val iv = encrypted.copyOfRange(0, 12)
                val ciphertext = encrypted.copyOfRange(12, encrypted.size)

                // Encode salt into sessionToken field on first chunk only
                val tokenField = if (chunkIndex == 0) "salt:$saltHex:${request.sessionToken}"
                                 else request.sessionToken

                responseObserver.onNext(
                    fileChunk {
                        fileId = request.fileId
                        this.fileName = if (chunkIndex == 0) file.name else ""
                        fileSize = if (chunkIndex == 0) totalBytes else 0L
                        this.chunkIndex = chunkIndex
                        this.totalChunks = totalChunks
                        data = ByteString.copyFrom(ciphertext)
                        chunkSha256 = ByteString.copyFrom(chunkHash)
                        chunkIv = ByteString.copyFrom(iv)
                        isLast = chunkIndex == totalChunks - 1
                        sessionToken = tokenField
                    }
                )
                chunkIndex++
            }
        }
        responseObserver.onCompleted()
    }

    override fun queryTransferStatus(
        request: TransferStatusRequest,
        responseObserver: StreamObserver<TransferStatusResponse>,
    ) {
        val chunks = runBlocking {
            fileTransferRepository.getReceivedChunks(request.fileId)
        }
        responseObserver.onNext(
            transferStatusResponse {
                fileId = request.fileId
                state = TransferState.TRANSFER_STATE_IN_PROGRESS
                chunksReceived.addAll(chunks)
                bytesReceived = chunks.size.toLong() * BuildConfig.FILE_CHUNK_SIZE
            }
        )
        responseObserver.onCompleted()
    }
}

// ─── System Service (heartbeat) ───────────────────────────────────────────────

class SystemServiceImpl @Inject constructor() : SystemServiceGrpc.SystemServiceImplBase() {

    override fun heartbeat(responseObserver: StreamObserver<HeartbeatPong>): StreamObserver<HeartbeatPing> {
        return object : StreamObserver<HeartbeatPing> {
            override fun onNext(ping: HeartbeatPing) {
                responseObserver.onNext(
                    heartbeatPong {
                        timestamp = ping.timestamp
                        serverTime = System.currentTimeMillis()
                    }
                )
            }
            override fun onError(t: Throwable) { Log.d(TAG, "Heartbeat stream ended: ${t.message}") }
            override fun onCompleted() { responseObserver.onCompleted() }
        }
    }
}

// ─── Broadcast channels (singleton objects for in-process signaling) ──────────

object PinBroadcast {
    @Volatile var currentPin: String? = null
    @Volatile var pinExpiresAt: Long = 0L
}

object SdpBroadcast {
    val pendingIceCandidates: java.util.concurrent.ConcurrentLinkedQueue<SDPMessage> =
        java.util.concurrent.ConcurrentLinkedQueue()
}

object IceBroadcast {
    var onIceCandidateReceived: ((ICECandidate) -> Unit)? = null
}
