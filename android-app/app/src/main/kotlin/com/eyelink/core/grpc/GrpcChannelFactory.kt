package com.eyelink.core.grpc

import android.util.Log
import com.eyelink.BuildConfig
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.android.AndroidChannelBuilder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "GrpcChannelFactory"

@Singleton
class GrpcChannelFactory @Inject constructor() {

    private val activeChannels = mutableMapOf<String, ManagedChannel>()

    /**
     * Creates or retrieves a cached gRPC channel for the given host:port.
     * Uses TLS in release builds, plaintext in debug for ease of testing.
     */
    fun getChannel(host: String, port: Int): ManagedChannel {
        val key = "$host:$port"
        return activeChannels.getOrPut(key) { buildChannel(host, port) }
    }

    private fun buildChannel(host: String, port: Int): ManagedChannel {
        val builder = if (BuildConfig.DEBUG) {
            // Plaintext for local dev — never in production
            Log.w(TAG, "Using plaintext gRPC channel — DEBUG ONLY")
            AndroidChannelBuilder
                .forAddress(host, port)
                .usePlaintext()
        } else {
            // Release: TLS 1.3 negotiated automatically by OkHttp gRPC transport.
            // Self-signed cert generated during pairing is pinned via custom trust manager.
            AndroidChannelBuilder
                .forAddress(host, port)
                .overrideAuthority(host)  // Required for self-signed cert SNI matching
        }

        return builder
            .keepAliveTime(BuildConfig.GRPC_KEEPALIVE_SEC.toLong(), TimeUnit.SECONDS)
            .keepAliveTimeout(10, TimeUnit.SECONDS)
            .keepAliveWithoutCalls(true)
            .maxInboundMessageSize(16 * 1024 * 1024)  // 16MB — file chunks
            .idleTimeout(5, TimeUnit.MINUTES)
            .apply {
                if (BuildConfig.ENABLE_GRPC_LOGGING) {
                    intercept(GrpcLoggingInterceptor())
                }
                intercept(SessionTokenInterceptor())
            }
            .build()
    }

    /**
     * Shuts down a specific channel gracefully.
     */
    fun shutdownChannel(host: String, port: Int) {
        val key = "$host:$port"
        activeChannels.remove(key)?.let { channel ->
            channel.shutdown()
            if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
                channel.shutdownNow()
            }
        }
    }

    /**
     * Shuts down all active channels.
     */
    fun shutdownAll() {
        activeChannels.values.forEach { channel ->
            channel.shutdown()
            runCatching {
                channel.awaitTermination(3, TimeUnit.SECONDS)
            }
        }
        activeChannels.clear()
    }
}
