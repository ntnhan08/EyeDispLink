package com.eyelink.core.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.eyelink.BuildConfig
import com.eyelink.domain.model.DiscoveredDevice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "MdnsDiscovery"
private const val SERVICE_TYPE = BuildConfig.MDNS_SERVICE_TYPE + ".local."

/**
 * Discovers EyeDispLink devices on the local network using mDNS (NsdManager).
 *
 * Emits the full current list every time a device is found or lost.
 * The Flow is active-only: collecting it starts discovery, cancelling stops it.
 */
@Singleton
class MdnsDiscovery @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val nsdManager: NsdManager =
        context.getSystemService(Context.NSD_SERVICE) as NsdManager

    fun discover(): Flow<List<DiscoveredDevice>> = callbackFlow {
        val devices = mutableMapOf<String, DiscoveredDevice>()
        val isDiscovering = AtomicBoolean(false)

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                isDiscovering.set(true)
                Log.d(TAG, "mDNS discovery started: $serviceType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "Device found: ${serviceInfo.serviceName}")
                resolveService(serviceInfo, onResolved = { device ->
                    devices[device.deviceId] = device
                    trySend(devices.values.toList())
                })
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "Device lost: ${serviceInfo.serviceName}")
                // Remove by name (deviceId not available until resolved)
                val removed = devices.entries.firstOrNull { (_, d) ->
                    d.name == serviceInfo.serviceName
                }
                removed?.let {
                    devices.remove(it.key)
                    trySend(devices.values.toList())
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                isDiscovering.set(false)
                Log.d(TAG, "mDNS discovery stopped")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(TAG, "Discovery start failed: errorCode=$errorCode")
                close(Exception("mDNS discovery start failed: errorCode=$errorCode"))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Discovery stop failed: errorCode=$errorCode")
            }
        }

        nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)

        awaitClose {
            if (isDiscovering.get()) {
                runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
            }
        }
    }

    private fun resolveService(
        serviceInfo: NsdServiceInfo,
        onResolved: (DiscoveredDevice) -> Unit,
    ) {
        nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Resolve failed for ${serviceInfo.serviceName}: errorCode=$errorCode")
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = serviceInfo.host?.hostAddress ?: return
                val port = serviceInfo.port.takeIf { it > 0 } ?: BuildConfig.GRPC_PORT
                val deviceId = serviceInfo.attributes["device_id"]
                    ?.let { String(it) }
                    ?: serviceInfo.serviceName

                val device = DiscoveredDevice(
                    name = serviceInfo.serviceName,
                    address = host,
                    port = port,
                    deviceId = deviceId,
                    discoveredAt = System.currentTimeMillis(),
                )
                Log.d(TAG, "Resolved: $deviceId @ $host:$port")
                onResolved(device)
            }
        })
    }
}

/**
 * Advertises this device on mDNS so Windows can discover it.
 * Call [start] when the gRPC server is ready.
 */
class MdnsAdvertiser @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val nsdManager: NsdManager =
        context.getSystemService(Context.NSD_SERVICE) as NsdManager

    private var registrationListener: NsdManager.RegistrationListener? = null

    /**
     * @param deviceId  Unique ID for this device (stored in TXT record)
     * @param port      gRPC server port
     */
    fun start(deviceId: String, deviceName: String, port: Int) {
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("device_id", deviceId)
            setAttribute("version", "1")
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e(TAG, "mDNS registration failed: errorCode=$errorCode")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS unregister failed: errorCode=$errorCode")
            }

            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d(TAG, "mDNS advertise started: ${info.serviceName}")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.d(TAG, "mDNS advertise stopped")
            }
        }

        registrationListener = listener
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stop() {
        registrationListener?.let {
            runCatching { nsdManager.unregisterService(it) }
            registrationListener = null
        }
    }
}
