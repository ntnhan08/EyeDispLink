package com.eyelink.data.repository

import com.eyelink.core.network.MdnsDiscovery
import com.eyelink.domain.model.DiscoveredDevice
import com.eyelink.domain.repository.DiscoveryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiscoveryRepositoryImpl @Inject constructor(
    private val mdnsDiscovery: MdnsDiscovery,
) : DiscoveryRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    private var discoveryJob: Job? = null

    override fun discoverDevices(): Flow<List<DiscoveredDevice>> = _devices.asStateFlow()

    override suspend fun startDiscovery() {
        if (discoveryJob?.isActive == true) return
        discoveryJob = scope.launch {
            mdnsDiscovery.discover().collect { devices ->
                _devices.value = devices
            }
        }
    }

    override suspend fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        _devices.value = emptyList()
    }
}
