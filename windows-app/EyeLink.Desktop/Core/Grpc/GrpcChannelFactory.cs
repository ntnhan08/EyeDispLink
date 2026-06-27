using Grpc.Net.Client;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.Concurrent;
using System.Net.Http;
using System.Net.Security;
using System.Security.Cryptography.X509Certificates;
using System.Threading;

namespace EyeLink.Desktop.Core.Grpc;

/// <summary>
/// Creates and caches gRPC channels.
/// Applies TLS with optional certificate pinning (release) or plaintext (debug).
/// </summary>
public sealed class GrpcChannelFactory : IDisposable
{
    private readonly ILogger<GrpcChannelFactory> _logger;
    private readonly ConcurrentDictionary<string, GrpcChannel> _channels = new();
    private byte[]? _pinnedCertThumbprint;
    private volatile bool _disposed;

    // Defaults matching build constants
    private const int MaxMessageSizeBytes = 16 * 1024 * 1024; // 16MB

    public GrpcChannelFactory(ILogger<GrpcChannelFactory> logger)
    {
        _logger = logger;
    }

    /// <summary>
    /// Sets the certificate thumbprint for TLS pinning (called after first pairing).
    /// </summary>
    public void SetPinnedCertificate(byte[] thumbprint)
    {
        _pinnedCertThumbprint = thumbprint;
    }

    /// <summary>
    /// Returns a cached or new channel for the given endpoint.
    /// </summary>
    public GrpcChannel GetChannel(string host, int port)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        var key = $"{host}:{port}";
        return _channels.GetOrAdd(key, _ => CreateChannel(host, port));
    }

    private GrpcChannel CreateChannel(string host, int port)
    {
#if DEBUG
        // Plaintext for local dev
        _logger.LogWarning("Creating plaintext gRPC channel — DEBUG ONLY: {host}:{port}", host, port);
        var handler = new HttpClientHandler();
        var address = $"http://{host}:{port}";
        var options = new GrpcChannelOptions
        {
            HttpHandler = handler,
            MaxReceiveMessageSize = MaxMessageSizeBytes,
            MaxSendMessageSize = MaxMessageSizeBytes,
        };
#else
        var pinnedThumbprint = _pinnedCertThumbprint;
        var handler = new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = pinnedThumbprint is not null
                ? (_, cert, _, errors) => ValidatePinnedCert(cert, pinnedThumbprint, errors)
                : HttpClientHandler.DangerousAcceptAnyServerCertificateValidator,
        };
        var address = $"https://{host}:{port}";
        var options = new GrpcChannelOptions
        {
            HttpHandler = handler,
            MaxReceiveMessageSize = MaxMessageSizeBytes,
            MaxSendMessageSize = MaxMessageSizeBytes,
        };
#endif
        _logger.LogDebug("Creating gRPC channel: {address}", address);
        return GrpcChannel.ForAddress(address, options);
    }

    private bool ValidatePinnedCert(
        X509Certificate? cert,
        byte[] expectedThumbprint,
        SslPolicyErrors policyErrors)
    {
        if (cert is null) return false;

        // We use a self-signed cert from pairing — ignore chain errors
        var certThumbprint = ((X509Certificate2)cert).GetCertHash();
        var match = certThumbprint.AsSpan().SequenceEqual(expectedThumbprint);

        if (!match)
            _logger.LogWarning("Certificate pinning mismatch — potential MITM");

        return match;
    }

    /// <summary>
    /// Shuts down and removes a specific channel.
    /// </summary>
    public void ShutdownChannel(string host, int port)
    {
        var key = $"{host}:{port}";
        if (_channels.TryRemove(key, out var channel))
        {
            channel.ShutdownAsync().GetAwaiter().GetResult();
            channel.Dispose();
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;

        foreach (var channel in _channels.Values)
        {
            try
            {
                channel.ShutdownAsync().GetAwaiter().GetResult();
                channel.Dispose();
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, "Error shutting down gRPC channel");
            }
        }
        _channels.Clear();
    }
}
