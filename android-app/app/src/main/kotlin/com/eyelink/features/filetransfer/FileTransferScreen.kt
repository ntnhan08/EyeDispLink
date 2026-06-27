package com.eyelink.features.filetransfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.eyelink.BuildConfig
import com.eyelink.core.crypto.CryptoManager
import com.eyelink.core.grpc.GrpcChannelFactory
import com.eyelink.domain.model.*
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.FileTransferRepository
import com.eyelink.grpc.proto.*
import com.google.protobuf.ByteString
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

private const val TAG = "FileTransferVM"

// ─── ViewModel ───────────────────────────────────────────────────────────────

@HiltViewModel
class FileTransferViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channelFactory: GrpcChannelFactory,
    private val cryptoManager: CryptoManager,
    private val deviceRepository: DeviceRepository,
    private val fileTransferRepository: FileTransferRepository,
) : ViewModel() {

    val activeTransfers: StateFlow<List<FileTransfer>> =
        fileTransferRepository.observeActiveTransfers()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _connectedDevice = MutableStateFlow<Device?>(null)
    val connectedDevice: StateFlow<Device?> = _connectedDevice.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    init {
        viewModelScope.launch {
            deviceRepository.observePairedDevices()
                .map { devices -> devices.firstOrNull { it.isPaired } }
                .collect { _connectedDevice.value = it }
        }
    }

    fun sendFile(uri: Uri) {
        val device = _connectedDevice.value ?: run {
            _errorMessage.value = "No connected device"
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                uploadFile(uri, device)
            }.onFailure { e ->
                Log.e(TAG, "File send error", e)
                _errorMessage.value = e.message ?: "Transfer failed"
            }
        }
    }

    private suspend fun uploadFile(uri: Uri, device: Device) {
        val contentResolver = context.contentResolver
        val fileName = resolveFileName(uri) ?: "file_${System.currentTimeMillis()}"
        val fileSize = resolveFileSize(uri)
        val fileId = UUID.randomUUID().toString()
        val chunkSize = BuildConfig.FILE_CHUNK_SIZE

        // Derive per-file AES key from session
        val fileKey = cryptoManager.deriveKey(
            secret = device.sessionToken.toByteArray(),
            info = "file:$fileId",
            salt = cryptoManager.randomBytes(16),
        )

        val chunksTotal = ((fileSize + chunkSize - 1) / chunkSize).toInt()

        // Check for resume
        val receivedChunks = try {
            val channel = channelFactory.getChannel(device.address, device.port)
            val stub = FileTransferServiceGrpcKt.FileTransferServiceCoroutineStub(channel)
            stub.queryTransferStatus(
                transferStatusRequest {
                    this.fileId = fileId
                    sessionToken = device.sessionToken
                }
            ).chunksReceivedList.toSet()
        } catch (e: StatusException) {
            emptySet()  // New transfer
        }

        // Persist transfer record
        val transfer = FileTransfer(
            id = fileId,
            deviceId = device.id,
            fileName = fileName,
            filePath = uri.toString(),
            totalBytes = fileSize,
            bytesTransferred = (receivedChunks.size.toLong() * chunkSize).coerceAtMost(fileSize),
            chunksTotal = chunksTotal,
            chunksDone = receivedChunks.size,
            direction = TransferDirection.SEND,
            state = TransferState.IN_PROGRESS,
            sha256 = "",
            startedAt = System.currentTimeMillis(),
            completedAt = null,
            error = null,
        )
        fileTransferRepository.createTransfer(transfer)

        val channel = channelFactory.getChannel(device.address, device.port)
        val stub = FileTransferServiceGrpcKt.FileTransferServiceCoroutineStub(channel)

        val requestFlow = flow {
            contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(chunkSize)
                var chunkIndex = 0
                var totalSent = 0L

                while (true) {
                    val bytesRead = stream.read(buffer)
                    if (bytesRead == -1) break

                    if (chunkIndex in receivedChunks) {
                        chunkIndex++
                        continue  // Skip already-received chunks (resume)
                    }

                    val chunk = buffer.copyOf(bytesRead)
                    val chunkHash = cryptoManager.sha256(chunk)

                    // Encrypt chunk: iv (12 bytes) || ciphertext+tag
                    val encrypted = cryptoManager.encrypt(fileKey, chunk)
                    val iv = encrypted.copyOfRange(0, 12)
                    val ciphertext = encrypted.copyOfRange(12, encrypted.size)

                    emit(
                        fileChunk {
                            this.fileId = fileId
                            this.fileName = if (chunkIndex == 0) fileName else ""
                            this.fileSize = if (chunkIndex == 0) fileSize else 0L
                            this.chunkIndex = chunkIndex
                            this.totalChunks = chunksTotal
                            this.data = ByteString.copyFrom(ciphertext)
                            this.chunkSha256 = ByteString.copyFrom(chunkHash)
                            this.chunkIv = ByteString.copyFrom(iv)
                            this.isLast = chunkIndex == chunksTotal - 1
                            this.sessionToken = device.sessionToken
                        }
                    )

                    totalSent += bytesRead
                    chunkIndex++

                    fileTransferRepository.updateTransferProgress(
                        fileId,
                        totalSent,
                        chunkIndex,
                    )
                }
            }
        }

        val result = stub.uploadFile(requestFlow)

        if (result.success) {
            fileTransferRepository.completeTransfer(fileId)
            Log.d(TAG, "File uploaded: $fileName (${result.bytesReceived} bytes)")
        } else {
            fileTransferRepository.failTransfer(fileId, result.error)
            throw Exception(result.error)
        }
    }

    fun cancelTransfer(transferId: String) {
        viewModelScope.launch {
            fileTransferRepository.cancelTransfer(transferId)
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    private fun resolveFileName(uri: Uri): String? {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1) name = cursor.getString(nameIndex)
            }
        }
        return name ?: uri.lastPathSegment
    }

    private fun resolveFileSize(uri: Uri): Long {
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex != -1) size = cursor.getLong(sizeIndex)
            }
        }
        return size
    }
}

// ─── Screen ──────────────────────────────────────────────────────────────────

@Composable
fun FileTransferScreen(
    viewModel: FileTransferViewModel = hiltViewModel(),
) {
    val activeTransfers by viewModel.activeTransfers.collectAsStateWithLifecycle()
    val connectedDevice by viewModel.connectedDevice.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.sendFile(it) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Error snackbar
        errorMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, color = MaterialTheme.colorScheme.onErrorContainer)
                    TextButton(onClick = viewModel::clearError) { Text("Dismiss") }
                }
            }
        }

        // Send file button
        Button(
            onClick = { filePicker.launch("*/*") },
            enabled = connectedDevice != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Icon(Icons.Default.Upload, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (connectedDevice != null) "Send File to Windows" else "Connect a device first")
        }

        // Transfer list
        if (activeTransfers.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "No active transfers",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text("Active Transfers", style = MaterialTheme.typography.titleMedium)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(activeTransfers, key = { it.id }) { transfer ->
                    TransferCard(
                        transfer = transfer,
                        onCancel = { viewModel.cancelTransfer(transfer.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferCard(
    transfer: FileTransfer,
    onCancel: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (transfer.direction == TransferDirection.SEND)
                            Icons.Default.Upload else Icons.Default.Download,
                        contentDescription = null,
                    )
                    Text(
                        transfer.fileName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                if (transfer.state == TransferState.IN_PROGRESS) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Default.Close, "Cancel", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            LinearProgressIndicator(
                progress = { transfer.progressFraction },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${formatBytes(transfer.bytesTransferred)} / ${formatBytes(transfer.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    transfer.state.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = when (transfer.state) {
                        TransferState.COMPLETED -> MaterialTheme.colorScheme.tertiary
                        TransferState.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
    bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
    bytes >= 1_024 -> "%.1f KB".format(bytes / 1_024.0)
    else -> "$bytes B"
}
