package com.eyelink.features.pairing

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eyelink.domain.model.Device

@Composable
fun PairingScreen(
    viewModel: PairingViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()

    var manualIp by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf("50051") }
    val keyboard = LocalSoftwareKeyboardController.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ── State card ──────────────────────────────────────────────────────
        StateCard(uiState = uiState, onReset = viewModel::resetState)

        // ── Manual connect ──────────────────────────────────────────────────
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Connect to Windows",
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = manualIp,
                        onValueChange = { manualIp = it },
                        label = { Text("Windows IP") },
                        placeholder = { Text("192.168.1.100") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Next,
                        ),
                    )
                    OutlinedTextField(
                        value = manualPort,
                        onValueChange = { manualPort = it.filter { c -> c.isDigit() } },
                        label = { Text("Port") },
                        singleLine = true,
                        modifier = Modifier.width(90.dp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            keyboard?.hide()
                            if (manualIp.isNotBlank()) {
                                viewModel.initiatePairingWithWindows(
                                    manualIp.trim(),
                                    manualPort.toIntOrNull() ?: 50051,
                                )
                            }
                        }),
                    )
                }
                Button(
                    onClick = {
                        keyboard?.hide()
                        viewModel.initiatePairingWithWindows(
                            manualIp.trim(),
                            manualPort.toIntOrNull() ?: 50051,
                        )
                    },
                    enabled = manualIp.isNotBlank() && uiState is PairingUiState.Idle,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Link, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Pair")
                }
            }
        }

        // ── Paired devices list ─────────────────────────────────────────────
        if (pairedDevices.isNotEmpty()) {
            Text(
                "Paired Devices",
                style = MaterialTheme.typography.titleMedium,
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(pairedDevices, key = { it.id }) { device ->
                    PairedDeviceCard(
                        device = device,
                        onRemove = { viewModel.removePairedDevice(device.id) },
                        onConnect = {
                            viewModel.initiatePairingWithWindows(device.address, device.port)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StateCard(
    uiState: PairingUiState,
    onReset: () -> Unit,
) {
    AnimatedStateCard(uiState = uiState, onReset = onReset)
}

@Composable
private fun AnimatedStateCard(
    uiState: PairingUiState,
    onReset: () -> Unit,
) {
    when (uiState) {
        is PairingUiState.Idle -> Unit  // No card shown when idle

        is PairingUiState.GeneratingPin -> {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text("Contacting Windows…")
                }
            }
        }

        is PairingUiState.WaitingForWindows -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Enter this PIN on Windows",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = uiState.pin,
                        style = MaterialTheme.typography.displayMedium,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 8.sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    PinExpiryTimer(expiresAtMillis = uiState.expiresAtMillis)
                    TextButton(onClick = onReset) { Text("Cancel") }
                }
            }
        }

        is PairingUiState.Verifying -> {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text("Verifying PIN…")
                }
            }
        }

        is PairingUiState.Success -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    Text(
                        "Paired with ${uiState.deviceName}",
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }

        is PairingUiState.Error -> {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Default.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            uiState.message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    TextButton(onClick = onReset) { Text("Dismiss") }
                }
            }
        }
    }
}

@Composable
private fun PinExpiryTimer(expiresAtMillis: Long) {
    var remaining by remember { mutableLongStateOf(0L) }
    LaunchedEffect(expiresAtMillis) {
        while (true) {
            remaining = maxOf(0L, expiresAtMillis - System.currentTimeMillis())
            if (remaining == 0L) break
            kotlinx.coroutines.delay(1000L)
        }
    }
    val seconds = remaining / 1000
    Text(
        "Expires in ${seconds}s",
        style = MaterialTheme.typography.bodySmall,
        color = if (seconds < 15)
            MaterialTheme.colorScheme.error
        else
            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
    )
}

@Composable
private fun PairedDeviceCard(
    device: Device,
    onRemove: () -> Unit,
    onConnect: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${device.address}:${device.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row {
                IconButton(onClick = onConnect) {
                    Icon(Icons.Default.Link, "Connect")
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Default.Delete,
                        "Remove",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
