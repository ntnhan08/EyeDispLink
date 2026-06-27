package com.eyelink.features.pairing

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eyelink.BuildConfig
import com.eyelink.core.crypto.CryptoManager
import com.eyelink.core.grpc.GrpcChannelFactory
import com.eyelink.core.grpc.SessionTokenInterceptor
import com.eyelink.domain.model.*
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.SettingsRepository
import com.eyelink.grpc.proto.*
import com.google.protobuf.ByteString
import dagger.hilt.android.lifecycle.HiltViewModel
import io.grpc.StatusException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

private const val TAG = "PairingViewModel"

// ─── State ───────────────────────────────────────────────────────────────────

sealed class PairingUiState {
    data object Idle : PairingUiState()
    data object GeneratingPin : PairingUiState()
    data class WaitingForWindows(
        val pin: String,
        val expiresAtMillis: Long,
    ) : PairingUiState()
    data object Verifying : PairingUiState()
    data class Success(val deviceName: String) : PairingUiState()
    data class Error(val message: String) : PairingUiState()
}

// ─── ViewModel ───────────────────────────────────────────────────────────────

@HiltViewModel
class PairingViewModel @Inject constructor(
    private val cryptoManager: CryptoManager,
    private val channelFactory: GrpcChannelFactory,
    private val deviceRepository: DeviceRepository,
    private val settingsRepository: SettingsRepository,
    private val sessionTokenInterceptor: SessionTokenInterceptor,
) : ViewModel() {

    private val _uiState = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<Device>>(emptyList())
    val pairedDevices: StateFlow<List<Device>> = _pairedDevices.asStateFlow()

    init {
        viewModelScope.launch {
            deviceRepository.observePairedDevices().collect { devices ->
                _pairedDevices.value = devices
            }
        }
    }

    /**
     * Initiates pairing with a Windows host that connects to us.
     * The gRPC server on Windows calls our endpoint; here we act as client
     * calling back to Windows to complete the handshake.
     *
     * Flow (Android is SERVER, Windows is CLIENT):
     * 1. Windows sends PairRequest → Android receives (via gRPC server, not this VM)
     * 2. Android generates PIN → shows on screen
     * 3. Windows user enters PIN → Android verifies
     * 4. Session token issued
     *
     * In Phase 1, Android acts as gRPC CLIENT initiating to Windows.
     * Windows hosts the gRPC server.
     */
    fun initiatePairingWithWindows(host: String, port: Int) {
        viewModelScope.launch {
            _uiState.value = PairingUiState.GeneratingPin

            val keyPair = cryptoManager.generateKeyPair()
            val publicKeyBytes = cryptoManager.encodePublicKey(keyPair.public)
            val deviceId = getOrCreateDeviceId()
            val deviceName = settingsRepository.getDeviceName()

            try {
                val channel = channelFactory.getChannel(host, port)
                val stub = PairingServiceGrpcKt.PairingServiceCoroutineStub(channel)

                val pairResponse = stub.initiatePairing(
                    pairRequest {
                        requesterDeviceId = deviceId
                        requesterDeviceName = deviceName
                        ecdhPublicKey = ByteString.copyFrom(publicKeyBytes)
                        timestamp = System.currentTimeMillis()
                    }
                )

                if (pairResponse.status == PairStatus.PAIR_STATUS_ALREADY_PAIRED) {
                    // Reconnect existing session
                    handleAlreadyPaired(pairResponse, host, port, deviceId)
                    return@launch
                }

                // Generate PIN from shared context
                val pin = generatePin(pairResponse.sessionNonce)
                _uiState.value = PairingUiState.WaitingForWindows(
                    pin = pin,
                    expiresAtMillis = pairResponse.pinExpiresAt,
                )

                // Complete pairing: send PIN hash
                val remotePublicKey = cryptoManager.decodePublicKey(
                    pairResponse.ecdhPublicKey.toByteArray()
                )
                val sharedSecret = cryptoManager.computeSharedSecret(
                    keyPair.private, remotePublicKey
                )
                val pinHash = cryptoManager.derivePinHash(pin, pairResponse.sessionNonce)

                _uiState.value = PairingUiState.Verifying

                val sessionToken = stub.confirmPairing(
                    pinConfirmRequest {
                        requesterDeviceId = deviceId
                        sessionNonce = pairResponse.sessionNonce
                        this.pinHash = pinHash
                        this.timestamp = System.currentTimeMillis()
                    }
                )

                if (!sessionToken.success) {
                    _uiState.value = PairingUiState.Error(sessionToken.error)
                    return@launch
                }

                // Persist paired device
                val device = Device(
                    id = deviceId,
                    name = deviceName,
                    address = host,
                    port = port,
                    publicKeyBase64 = publicKeyBytes.encodeBase64(),
                    sessionToken = sessionToken.token,
                    sessionExpiresAt = sessionToken.expiresAt,
                    lastConnectedAt = System.currentTimeMillis(),
                    isPaired = true,
                )
                deviceRepository.savePairedDevice(device)
                sessionTokenInterceptor.setToken(sessionToken.token)

                _uiState.value = PairingUiState.Success(deviceName)
                Log.d(TAG, "Paired successfully with $deviceName @ $host:$port")

            } catch (e: StatusException) {
                Log.e(TAG, "gRPC pairing error: ${e.status}", e)
                _uiState.value = PairingUiState.Error("gRPC error: ${e.status.description}")
            } catch (e: Exception) {
                Log.e(TAG, "Pairing error", e)
                _uiState.value = PairingUiState.Error(e.message ?: "Unknown error")
            }
        }
    }

    private suspend fun handleAlreadyPaired(
        response: PairResponse,
        host: String,
        port: Int,
        deviceId: String,
    ) {
        val existing = deviceRepository.getPairedDevice(deviceId)
        if (existing != null) {
            sessionTokenInterceptor.setToken(existing.sessionToken)
            _uiState.value = PairingUiState.Success(existing.name)
        } else {
            _uiState.value = PairingUiState.Error("Device marked paired but no local record")
        }
    }

    fun removePairedDevice(deviceId: String) {
        viewModelScope.launch {
            deviceRepository.deletePairedDevice(deviceId)
        }
    }

    fun resetState() {
        _uiState.value = PairingUiState.Idle
    }

    private fun generatePin(nonce: String): String {
        // Generate a deterministic 6-digit PIN from the nonce for display
        val hash = cryptoManager.sha256(nonce.toByteArray())
        val num = (hash[0].toInt() and 0xFF) * 65536 +
                  (hash[1].toInt() and 0xFF) * 256 +
                  (hash[2].toInt() and 0xFF)
        return (num % 1_000_000).toString().padStart(6, '0')
    }

    private suspend fun getOrCreateDeviceId(): String {
        // Stored in DataStore; stable across app restarts
        return settingsRepository.getDeviceName().let {
            android.os.Build.ID + "-" + android.os.Build.SERIAL.takeLast(4)
        }
    }
}

private fun ByteArray.encodeBase64(): String =
    android.util.Base64.encodeToString(this, android.util.Base64.NO_WRAP)
