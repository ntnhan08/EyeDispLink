package com.eyelink.features.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.eyelink.domain.model.StreamConfig
import com.eyelink.domain.model.VideoCodec
import com.eyelink.domain.repository.SettingsRepository
import com.eyelink.features.remotecontrol.EyeLinkAccessibilityService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _deviceName = MutableStateFlow("")
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _grpcPort = MutableStateFlow(50051)
    val grpcPort: StateFlow<Int> = _grpcPort.asStateFlow()

    private val _streamConfig = MutableStateFlow(StreamConfig())
    val streamConfig: StateFlow<StreamConfig> = _streamConfig.asStateFlow()

    private val _autoAccept = MutableStateFlow(false)
    val autoAccept: StateFlow<Boolean> = _autoAccept.asStateFlow()

    val accessibilityEnabled: StateFlow<Boolean> =
        EyeLinkAccessibilityService.isEnabled

    init {
        viewModelScope.launch {
            _deviceName.value = settingsRepository.getDeviceName()
            _grpcPort.value = settingsRepository.getGrpcPort()
            _streamConfig.value = settingsRepository.getDefaultStreamConfig()
            _autoAccept.value = settingsRepository.isAutoAcceptEnabled()
        }
    }

    fun setDeviceName(name: String) {
        _deviceName.value = name
        viewModelScope.launch { settingsRepository.setDeviceName(name) }
    }

    fun setGrpcPort(port: Int) {
        _grpcPort.value = port
        viewModelScope.launch { settingsRepository.setGrpcPort(port) }
    }

    fun setStreamFps(fps: Int) {
        val updated = _streamConfig.value.copy(fps = fps)
        _streamConfig.value = updated
        viewModelScope.launch { settingsRepository.setDefaultStreamConfig(updated) }
    }

    fun setStreamBitrate(kbps: Int) {
        val updated = _streamConfig.value.copy(bitrateKbps = kbps)
        _streamConfig.value = updated
        viewModelScope.launch { settingsRepository.setDefaultStreamConfig(updated) }
    }

    fun setAutoAccept(enabled: Boolean) {
        _autoAccept.value = enabled
        viewModelScope.launch { settingsRepository.setAutoAcceptEnabled(enabled) }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val deviceName by viewModel.deviceName.collectAsStateWithLifecycle()
    val grpcPort by viewModel.grpcPort.collectAsStateWithLifecycle()
    val streamConfig by viewModel.streamConfig.collectAsStateWithLifecycle()
    val autoAccept by viewModel.autoAccept.collectAsStateWithLifecycle()
    val accessibilityEnabled by viewModel.accessibilityEnabled.collectAsStateWithLifecycle()

    var nameInput by remember(deviceName) { mutableStateOf(deviceName) }
    var portInput by remember(grpcPort) { mutableStateOf(grpcPort.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ── Device ─────────────────────────────────────────────────────────
        SettingsSection(title = "Device") {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Device Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    if (nameInput != deviceName) {
                        IconButton(onClick = { viewModel.setDeviceName(nameInput) }) {
                            Icon(Icons.Default.Check, "Save")
                        }
                    }
                },
            )
            OutlinedTextField(
                value = portInput,
                onValueChange = { portInput = it.filter(Char::isDigit) },
                label = { Text("gRPC Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    val port = portInput.toIntOrNull()
                    if (port != null && port != grpcPort) {
                        IconButton(onClick = { viewModel.setGrpcPort(port) }) {
                            Icon(Icons.Default.Check, "Save")
                        }
                    }
                },
            )
        }

        // ── Streaming ──────────────────────────────────────────────────────
        SettingsSection(title = "Streaming") {
            Text("Frame Rate", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(24, 30, 60).forEach { fps ->
                    FilterChip(
                        selected = streamConfig.fps == fps,
                        onClick = { viewModel.setStreamFps(fps) },
                        label = { Text("${fps}fps") },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text("Max Bitrate", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                mapOf(1000 to "1 Mbps", 2000 to "2 Mbps", 4000 to "4 Mbps", 8000 to "8 Mbps")
                    .forEach { (kbps, label) ->
                        FilterChip(
                            selected = streamConfig.bitrateKbps == kbps,
                            onClick = { viewModel.setStreamBitrate(kbps) },
                            label = { Text(label) },
                        )
                    }
            }
        }

        // ── Remote Control ─────────────────────────────────────────────────
        SettingsSection(title = "Remote Control") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Accessibility Service", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (accessibilityEnabled) "Enabled ✓" else "Disabled — required for control",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (accessibilityEnabled)
                            MaterialTheme.colorScheme.tertiary
                        else
                            MaterialTheme.colorScheme.error,
                    )
                }
                if (!accessibilityEnabled) {
                    Button(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                            )
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text("Enable")
                    }
                }
            }
        }

        // ── Connection ─────────────────────────────────────────────────────
        SettingsSection(title = "Connection") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-accept connections", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Connect to paired devices without PIN",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoAccept,
                    onCheckedChange = viewModel::setAutoAccept,
                )
            }
        }

        // ── About ──────────────────────────────────────────────────────────
        SettingsSection(title = "About") {
            SettingsInfoRow("Version", "1.0.0")
            SettingsInfoRow("Protocol", "gRPC + WebRTC")
            SettingsInfoRow("Encryption", "TLS 1.3 + AES-256-GCM")
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun SettingsInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
