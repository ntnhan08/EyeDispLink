package com.eyelink.features.streaming

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.eyelink.core.webrtc.StreamingState
import com.eyelink.domain.model.ConnectionState
import com.eyelink.domain.model.Device
import com.eyelink.services.ConnectionService
import com.eyelink.services.ScreenCaptureService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

// ─── ViewModel ───────────────────────────────────────────────────────────────

@HiltViewModel
class StreamingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _statusMessage = MutableStateFlow("Not streaming")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private var connectionService: ConnectionService? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val binder = service as ConnectionService.LocalBinder
            connectionService = binder.getService()

            viewModelScope.launch {
                connectionService!!.connectionState.collect { state ->
                    _isStreaming.value = state is ConnectionState.Streaming
                    _statusMessage.value = when (state) {
                        is ConnectionState.Connected -> "Connected — ready to stream"
                        is ConnectionState.Streaming -> "Streaming active"
                        is ConnectionState.Reconnecting -> "Reconnecting…"
                        is ConnectionState.Error -> "Error: ${state.message}"
                        else -> "Not connected"
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            connectionService = null
        }
    }

    init {
        bindConnectionService()
    }

    private fun bindConnectionService() {
        context.bindService(
            Intent(context, ConnectionService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE,
        )
    }

    fun onProjectionGranted(resultCode: Int, data: Intent, device: Device) {
        val startIntent = ScreenCaptureService.buildStartIntent(context, resultCode, data)
        context.startForegroundService(startIntent)

        connectionService?.startStreaming(device)
        _isStreaming.value = true
        _statusMessage.value = "Streaming started"
    }

    fun stopStreaming() {
        context.startService(ScreenCaptureService.buildStopIntent(context))
        connectionService?.stopStreaming()
        _isStreaming.value = false
        _statusMessage.value = "Streaming stopped"
    }

    override fun onCleared() {
        super.onCleared()
        runCatching { context.unbindService(serviceConnection) }
    }
}

// ─── Screen ──────────────────────────────────────────────────────────────────

@Composable
fun StreamingScreen(
    viewModel: StreamingViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val isStreaming by viewModel.isStreaming.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            // TODO: Pass connected device from ConnectionService state
            // viewModel.onProjectionGranted(result.resultCode, result.data!!, connectedDevice)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
    ) {
        // Status indicator
        StreamStatusIndicator(
            isStreaming = isStreaming,
            message = statusMessage,
        )

        // Stream control button
        if (isStreaming) {
            Button(
                onClick = viewModel::stopStreaming,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Icon(Icons.Default.StopCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Stop Streaming")
            }
        } else {
            Button(
                onClick = {
                    val mgr = context.getSystemService(
                        Context.MEDIA_PROJECTION_SERVICE
                    ) as MediaProjectionManager
                    projectionLauncher.launch(mgr.createScreenCaptureIntent())
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Icon(Icons.Default.ScreenShare, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Start Streaming")
            }
        }

        // Info card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Streaming Info",
                    style = MaterialTheme.typography.titleSmall,
                )
                InfoRow("Protocol", "WebRTC (DTLS-SRTP)")
                InfoRow("Codec", "H.264 Hardware")
                InfoRow("Target", "1280×720 @ 30fps")
                InfoRow("Bitrate", "Adaptive (up to 8 Mbps)")
            }
        }

        // Requirement note
        if (!isStreaming) {
            Text(
                "Requires an active paired connection.\nTap Devices to connect first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun StreamStatusIndicator(isStreaming: Boolean, message: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .background(
                    color = if (isStreaming)
                        MaterialTheme.colorScheme.primaryContainer
                    else
                        MaterialTheme.colorScheme.surfaceVariant,
                    shape = androidx.compose.foundation.shape.CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isStreaming) Icons.Default.Wifi else Icons.Default.WifiOff,
                contentDescription = null,
                tint = if (isStreaming)
                    MaterialTheme.colorScheme.onPrimaryContainer
                else
                    MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
        }
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
