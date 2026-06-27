package com.eyelink.core.grpc

import android.util.Log
import io.grpc.*

private const val TAG = "gRPC"

val SESSION_TOKEN_KEY: Metadata.Key<String> = Metadata.Key.of(
    "x-session-token",
    Metadata.ASCII_STRING_MARSHALLER,
)

/**
 * Attaches the current session token to every outgoing gRPC call.
 * Token is set via [setToken] when a session is established.
 */
class SessionTokenInterceptor : ClientInterceptor {

    @Volatile
    private var currentToken: String? = null

    fun setToken(token: String) {
        currentToken = token
    }

    fun clearToken() {
        currentToken = null
    }

    override fun <ReqT, RespT> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        val token = currentToken
        return object : ForwardingClientCall.SimpleForwardingClientCall<ReqT, RespT>(
            next.newCall(method, callOptions)
        ) {
            override fun start(responseListener: Listener<RespT>, headers: Metadata) {
                if (token != null) {
                    headers.put(SESSION_TOKEN_KEY, token)
                }
                super.start(responseListener, headers)
            }
        }
    }
}

/**
 * Logs all gRPC calls in debug mode. Never enabled in release.
 */
class GrpcLoggingInterceptor : ClientInterceptor {
    override fun <ReqT, RespT> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        val methodName = method.fullMethodName
        return object : ForwardingClientCall.SimpleForwardingClientCall<ReqT, RespT>(
            next.newCall(method, callOptions)
        ) {
            override fun start(responseListener: Listener<RespT>, headers: Metadata) {
                Log.d(TAG, "→ $methodName")
                super.start(
                    object : ForwardingClientCallListener.SimpleForwardingClientCallListener<RespT>(
                        responseListener
                    ) {
                        override fun onClose(status: Status, trailers: Metadata) {
                            if (status.isOk) {
                                Log.d(TAG, "✓ $methodName")
                            } else {
                                Log.w(TAG, "✗ $methodName [${status.code}] ${status.description}")
                            }
                            super.onClose(status, trailers)
                        }
                    },
                    headers,
                )
            }
        }
    }
}
