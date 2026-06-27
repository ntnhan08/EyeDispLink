package com.eyelink.services

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.eyelink.R
import com.eyelink.core.grpc.EyeLinkGrpcServer
import com.eyelink.core.grpc.GrpcChannelFactory
import com.eyelink.core.grpc.SessionTokenInterceptor
import com.eyelink.core.network.MdnsAdvertiser
import com.eyelink.core.webrtc.ScreenCaptureSession
import com.eyelink.domain.model.*
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.SettingsRepository
import com.eyelink.grpc.proto.*
import com.google.protobuf.ByteString
import dagger.hilt.android.AndroidEntryPoint
import io.grpc.StatusException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.webrtc.IceCandidate
import org.webrtc.SessionDescription
import javax.inject.Inject

private const val TAG = "ConnectionService"
private const val NOTIFICATION_ID = 1002
private const val CHANNEL_ID = "connection_service"
private const val MAX_RECONNECT_ATTEMPTS = 5
private const val RECONNECT_DELAY_MS = 3_000L

@AndroidEntryPoint
class ConnectionService : Service() {

    @Inject lateinit var channelFactory: GrpcChannelFactory
    @Inject lateinit var screenCaptureSession: ScreenCaptureSession
    @Inject lateinit var sessionTokenInterceptor: SessionTokenInterceptor
    @Inject lateinit var deviceRepository: DeviceRepository
    @Inject lateinit var grpcServer: EyeLinkGrpcServer
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var mdnsAdvertiser: com.eyelink.core.network.MdnsAdvertiser

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    // Heartbeat + reconnect loop job
    private var heartbeatJob: Job? = null
    private var signalingJob: Job? = null

    inner class LocalBinder : Binder() {
        fun getService(): ConnectionService = this@ConnectionService
    }

    private val binder = LocalBinder()

    override fun onBind(intent: Intent): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Start gRPC server so Windows can connect to us (ADR-009)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                grpcServer.start()
                Log.i(TAG, "gRPC server started on port ${BuildConfig.GRPC_PORT}")
            }.onFailure { e ->
                Log.e(TAG, "Failed to start gRPC server", e)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val deviceId = intent?.getStringExtra(EXTRA_DEVICE_ID) ?: return START_NOT_STICKY
        startForeground(NOTIFICATION_ID, buildNotification("Connecting…"))
        serviceScope.launch { connectToDevice(deviceId) }
        return START_STICKY  // Restart if killed
    }

    override fun onDestroy() {
        super.onDestroy()
        // Stop advertise + gRPC server before cancelling scope
        runCatching { mdnsAdvertiser.stop() }
        runCatching { grpcServer.stop() }
        serviceScope.cancel()
        channelFactory.shutdownAll()
    }

    // ─── Connection lifecycle ─────────────────────────────────────────────────

    private suspend fun connectToDevice(deviceId: String) {
        val device = deviceRepository.getPairedDevice(deviceId) ?: run {
            Log.e(TAG, "Device $deviceId not found in storage")
            _connectionState.value = ConnectionState.Error("Device not paired")
            stopSelf()
            return
        }

        sessionTokenInterceptor.setToken(device.sessionToken)
        _connectionState.value = ConnectionState.Connected(device)
        updateNotification("Connected to ${device.name}")

        deviceRepository.updateLastConnected(device.id, System.currentTimeMillis())

        // Advertise via mDNS so other Windows clients can discover us
        val deviceName = runBlocking { settingsRepository.getDeviceName() }
        mdnsAdvertiser.start(device.id, deviceName, BuildConfig.GRPC_PORT)

        startHeartbeat(device)
    }

    private fun startHeartbeat(device: Device) {
        heartbeatJob?.cancel()
        heartbeatJob = serviceScope.launch {
            var attempt = 0
            while (isActive) {
                try {
                    runHeartbeatStream(device)
                    attempt = 0  // Reset on clean disconnect
                } catch (e: CancellationException) {
                    break
                } catch (e: StatusException) {
                    attempt++
                    Log.w(TAG, "Heartbeat lost (attempt $attempt/$MAX_RECONNECT_ATTEMPTS): ${e.status}")

                    if (attempt >= MAX_RECONNECT_ATTEMPTS) {
                        Log.e(TAG, "Max reconnect attempts reached — giving up")
                        _connectionState.value = ConnectionState.Disconnected
                        updateNotification("Disconnected")
                        break
                    }

                    _connectionState.value = ConnectionState.Reconnecting(device, attempt, MAX_RECONNECT_ATTEMPTS)
                    updateNotification("Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)…")
                    delay(RECONNECT_DELAY_MS * attempt)  // Exponential-ish backoff
                }
            }
        }
    }

    private suspend fun runHeartbeatStream(device: Device) {
        val channel = channelFactory.getChannel(device.address, device.port)
        val stub = SystemServiceGrpcKt.SystemServiceCoroutineStub(channel)

        val requestFlow = flow {
            while (currentCoroutineContext().isActive) {
                emit(
                    heartbeatPing {
                        deviceId = device.id
                        sessionToken = device.sessionToken
                        timestamp = System.currentTimeMillis()
                    }
                )
                delay(10_000L)  // Ping every 10s
            }
        }

        stub.heartbeat(requestFlow).collect { pong ->
            val rttMs = System.currentTimeMillis() - pong.serverTime
            Log.v(TAG, "Heartbeat pong, RTT: ${rttMs}ms")
            // Restore connected state if we were reconnecting
            val current = _connectionState.value
            if (current is ConnectionState.Reconnecting) {
                _connectionState.value = ConnectionState.Connected(device)
                updateNotification("Connected to ${device.name}")
                deviceRepository.updateLastConnected(device.id, System.currentTimeMillis())
            }
        }
    }

    // ─── WebRTC Signaling ─────────────────────────────────────────────────────

    fun startStreaming(device: Device) {
        signalingJob?.cancel()
        signalingJob = serviceScope.launch {
            try {
                negotiateWebRtc(device)
            } catch (e: Exception) {
                Log.e(TAG, "WebRTC negotiation failed", e)
                _connectionState.value = ConnectionState.Error("Streaming failed: ${e.message}")
            }
        }
    }

    private suspend fun negotiateWebRtc(device: Device) {
        val channel = channelFactory.getChannel(device.address, device.port)
        val stub = StreamingServiceGrpcKt.StreamingServiceCoroutineStub(channel)

        // Setup ICE candidate relay: WebRTC → gRPC → Windows
        screenCaptureSession.iceCandidateCallback = { candidate ->
            serviceScope.launch {
                runCatching {
                    stub.sendSdp(
                        sDPMessage {
                            deviceId = device.id
                            sessionToken = device.sessionToken
                            sdpType = "ice"
                            sdp = "${candidate.sdp}|${candidate.sdpMid}|${candidate.sdpMLineIndex}"
                        }
                    )
                }.onFailure { Log.w(TAG, "ICE relay failed", it) }
            }
        }

        // Create SDP offer
        val offer = screenCaptureSession.createOffer() ?: error("createOffer returned null")

        stub.sendSdp(
            sDPMessage {
                deviceId = device.id
                sessionToken = device.sessionToken
                sdpType = "offer"
                sdp = offer.description
            }
        )

        Log.d(TAG, "SDP offer sent, waiting for answer…")

        // Poll for answer (simplistic; production uses long-poll or server-push)
        var answerSdp: SDPMessage? = null
        repeat(30) {  // Wait up to 30 seconds
            delay(1000L)
            val response = runCatching {
                stub.receiveSdp(empty {})
            }.getOrNull()

            if (response?.sdpType == "answer") {
                answerSdp = response
                return@repeat
            }
        }

        val answer = answerSdp ?: error("No SDP answer received within timeout")

        val remoteDesc = SessionDescription(
            SessionDescription.Type.ANSWER,
            answer.sdp
        )
        screenCaptureSession.setRemoteAnswer(remoteDesc)

        val config = StreamConfig()
        _connectionState.value = ConnectionState.Streaming(device, config)
        updateNotification("Streaming to ${device.name}")
        Log.d(TAG, "WebRTC negotiation complete ✓")
    }

    fun stopStreaming() {
        signalingJob?.cancel()
        serviceScope.launch {
            screenCaptureSession.stop()
            val current = _connectionState.value
            if (current is ConnectionState.Streaming) {
                _connectionState.value = ConnectionState.Connected(current.device)
                updateNotification("Connected to ${current.device.name}")
            }
        }
    }

    // ─── Notification ─────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "EyeDispLink Connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Maintains connection to Windows"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(status: String): Notification {
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, ConnectionService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("EyeDispLink")
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_link)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(R.drawable.ic_stop, "Disconnect", stopIntent)
            .build()
    }

    private fun updateNotification(status: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(status))
    }

    companion object {
        const val ACTION_STOP = "com.eyelink.action.DISCONNECT"
        const val EXTRA_DEVICE_ID = "device_id"

        fun buildConnectIntent(context: Context, deviceId: String): Intent =
            Intent(context, ConnectionService::class.java).apply {
                putExtra(EXTRA_DEVICE_ID, deviceId)
            }
    }
}
