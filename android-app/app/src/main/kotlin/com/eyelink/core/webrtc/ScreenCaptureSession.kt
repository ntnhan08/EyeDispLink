package com.eyelink.core.webrtc

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.eyelink.domain.model.StreamConfig
import com.eyelink.domain.model.VideoCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.*
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ScreenCaptureSession"
private const val VIRTUAL_DISPLAY_NAME = "EyeLink-ScreenCapture"
private const val MIME_H264 = "video/avc"
private const val MIME_H265 = "video/hevc"
private const val IFRAME_INTERVAL = 2      // keyframe every 2 seconds
private const val TIMEOUT_US = 10_000L    // 10ms dequeue timeout

sealed class StreamingState {
    data object Idle : StreamingState()
    data object Starting : StreamingState()
    data class Active(val config: StreamConfig) : StreamingState()
    data class Error(val message: String) : StreamingState()
    data object Stopped : StreamingState()
}

@Singleton
class ScreenCaptureSession @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val _state = MutableStateFlow<StreamingState>(StreamingState.Idle)
    val state: StateFlow<StreamingState> = _state

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaProjection: MediaProjection? = null
    private var encoder: MediaCodec? = null

    private val encoderThread = HandlerThread("EyeLink-Encoder").also { it.start() }
    private val encoderHandler = Handler(encoderThread.looper)

    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Pending ICE candidates buffered until remote SDP is set (BUG-003 mitigation)
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    private var remoteDescriptionSet = false

    /**
     * Initialises the WebRTC PeerConnectionFactory once.
     * Must be called on the main thread.
     */
    fun initFactory() {
        if (peerConnectionFactory != null) return

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        val encoderFactory = DefaultVideoEncoderFactory(
            EglBase.create().eglBaseContext,
            /* enableIntelVp8Encoder = */ false,
            /* enableH264HighProfile = */ true,
        )
        val decoderFactory = DefaultVideoDecoderFactory(EglBase.create().eglBaseContext)

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()

        Log.d(TAG, "PeerConnectionFactory initialized")
    }

    /**
     * Starts screen capture and WebRTC streaming.
     * @param projection Active MediaProjection token (single-use — see BUG-004)
     */
    suspend fun start(projection: MediaProjection, config: StreamConfig = StreamConfig()) {
        withContext(Dispatchers.Main) {
            check(peerConnectionFactory != null) { "Call initFactory() first" }
            check(_state.value is StreamingState.Idle || _state.value is StreamingState.Stopped) {
                "Already streaming"
            }

            _state.value = StreamingState.Starting
            mediaProjection = projection

            try {
                setupVirtualDisplay(projection, config)
                setupVideoTrack(config)
                setupPeerConnection(config)
                _state.value = StreamingState.Active(config)
                streamStatusCallback?.invoke(true, config.width, config.height, config.fps, config.bitrateKbps)
                Log.d(TAG, "Streaming started: ${config.width}x${config.height}@${config.fps}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start streaming", e)
                _state.value = StreamingState.Error(e.message ?: "Unknown error")
                cleanupResources()
                throw e
            }
        }
    }

    suspend fun stop() {
        withContext(Dispatchers.Main) {
            cleanupResources()
            streamStatusCallback?.invoke(false, 0, 0, 0, 0)
            _state.value = StreamingState.Stopped
            Log.d(TAG, "Streaming stopped")
        }
    }

    // ─── SDP Negotiation ─────────────────────────────────────────────────────

    suspend fun createOffer(): SessionDescription? = withContext(Dispatchers.IO) {
        val pc = peerConnection ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            pc.createOffer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(sdp: SessionDescription) {
                    pc.setLocalDescription(object : SdpObserverAdapter() {
                        override fun onSetSuccess() = cont.resume(sdp) {}
                        override fun onSetFailure(error: String) {
                            Log.e(TAG, "setLocalDescription failed: $error")
                            cont.resume(null) {}
                        }
                    }, sdp)
                }
                override fun onCreateFailure(error: String) {
                    Log.e(TAG, "createOffer failed: $error")
                    cont.resume(null) {}
                }
            }, MediaConstraints())
        }
    }

    suspend fun setRemoteAnswer(sdp: SessionDescription) = withContext(Dispatchers.IO) {
        val pc = peerConnection ?: return@withContext
        suspendCancellableCoroutine<Unit> { cont ->
            pc.setRemoteDescription(object : SdpObserverAdapter() {
                override fun onSetSuccess() {
                    remoteDescriptionSet = true
                    // Flush buffered ICE candidates (BUG-003)
                    pendingIceCandidates.forEach { pc.addIceCandidate(it) }
                    pendingIceCandidates.clear()
                    cont.resume(Unit) {}
                }
                override fun onSetFailure(error: String) {
                    Log.e(TAG, "setRemoteDescription failed: $error")
                    cont.resume(Unit) {}
                }
            }, sdp)
        }
    }

    fun addIceCandidate(candidate: IceCandidate) {
        if (remoteDescriptionSet) {
            peerConnection?.addIceCandidate(candidate)
        } else {
            pendingIceCandidates.add(candidate)  // BUG-003: buffer until SDP ready
        }
    }

    // ─── Private setup ───────────────────────────────────────────────────────

    private fun setupVirtualDisplay(projection: MediaProjection, config: StreamConfig) {
        val surfaceTextureHelper = SurfaceTextureHelper.create(
            "EyeLink-CaptureThread",
            EglBase.create().eglBaseContext,
        )

        videoSource = peerConnectionFactory!!.createVideoSource(/* isScreencast = */ true)

        // ScreenCapturerAndroid wraps MediaProjection and drives the VideoSource pipeline.
        // The MediaProjection instance is consumed here — do not reuse it (BUG-004).
        val capturer = ScreenCapturerAndroid(
            projection,
            object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.d(TAG, "MediaProjection stopped via capturer callback")
                    sessionScope.launch { stop() }
                }
            }
        )

        capturer.initialize(surfaceTextureHelper, context, videoSource!!.capturerObserver)
        capturer.startCapture(config.width, config.height, config.fps)

        Log.d(TAG, "VirtualDisplay configured: ${config.width}x${config.height}@${config.fps}")
    }

    private fun setupVideoTrack(config: StreamConfig) {
        val factory = peerConnectionFactory ?: return

        videoTrack = factory.createVideoTrack("EyeLink-Video", videoSource).apply {
            setEnabled(true)
        }
        Log.d(TAG, "VideoTrack created")
    }

    private fun setupPeerConnection(config: StreamConfig) {
        val factory = peerConnectionFactory ?: return
        val track = videoTrack ?: return

        val rtcConfig = PeerConnection.RTCConfiguration(
            listOf(
                // Google STUN — replaced with self-hosted in Phase 5
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
            )
        ).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }

        peerConnection = factory.createPeerConnection(rtcConfig, object : PeerConnectionObserverAdapter() {
            override fun onIceCandidate(candidate: IceCandidate) {
                Log.d(TAG, "ICE candidate: ${candidate.sdpMid}")
                // Broadcast to signaling layer — handled by ConnectionService
                iceCandidateCallback?.invoke(candidate)
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.d(TAG, "ICE state: $state")
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED ->
                        Log.i(TAG, "WebRTC peer connected ✓")
                    PeerConnection.IceConnectionState.FAILED ->
                        Log.e(TAG, "WebRTC ICE failed")
                    PeerConnection.IceConnectionState.DISCONNECTED ->
                        Log.w(TAG, "WebRTC ICE disconnected")
                    else -> {}
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) {
                Log.d(TAG, "Signaling state: $state")
            }
        })

        peerConnection!!.addTrack(track, listOf("EyeLink-Stream"))
        Log.d(TAG, "PeerConnection configured with video track")
    }

    /** Callback set by ConnectionService to relay ICE candidates to Windows via gRPC */
    var iceCandidateCallback: ((IceCandidate) -> Unit)? = null

    /** Callback set by GrpcServerModule to push live stream stats to StreamingServiceImpl */
    var streamStatusCallback: ((isStreaming: Boolean, width: Int, height: Int, fps: Int, bitrate: Int) -> Unit)? = null

    private fun cleanupResources() {
        peerConnection?.close()
        peerConnection = null
        videoTrack?.dispose()
        videoTrack = null
        videoSource?.dispose()
        videoSource = null
        virtualDisplay?.release()
        virtualDisplay = null
        encoder?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        encoder = null
        remoteDescriptionSet = false
        pendingIceCandidates.clear()
    }

    fun dispose() {
        sessionScope.cancel()
        cleanupResources()
        peerConnectionFactory?.dispose()
        peerConnectionFactory = null
        encoderThread.quitSafely()
    }
}

// ─── Stub adapters to avoid empty override boilerplate ────────────────────────

private open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}

private open class PeerConnectionObserverAdapter : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
    override fun onAddStream(stream: MediaStream) {}
    override fun onRemoveStream(stream: MediaStream) {}
    override fun onDataChannel(channel: DataChannel) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
}



