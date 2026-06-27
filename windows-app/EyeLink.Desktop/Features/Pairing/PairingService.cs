using EyeLink.Desktop.Core.Grpc;
using EyeLink.Desktop.Core.Network;
using EyeLink.Desktop.Grpc.Proto;
using EyeLink.Desktop.Models;
using Google.Protobuf;
using Grpc.Core;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.Generic;
using System.Runtime.CompilerServices;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.Services;

/// <summary>
/// Orchestrates the full pairing flow:
/// 1. Discover Android device via mDNS
/// 2. Exchange ECDH keys via gRPC
/// 3. User enters PIN shown on Android
/// 4. Verify PIN and receive session token
/// </summary>
public sealed class PairingService
{
    private readonly GrpcChannelFactory _channelFactory;
    private readonly MdnsDiscoverer _mdnsDiscoverer;
    private readonly CryptoService _crypto;
    private readonly DeviceStorageService _storage;
    private readonly ILogger<PairingService> _logger;

    public PairingService(
        GrpcChannelFactory channelFactory,
        MdnsDiscoverer mdnsDiscoverer,
        CryptoService crypto,
        DeviceStorageService storage,
        ILogger<PairingService> logger)
    {
        _channelFactory = channelFactory;
        _mdnsDiscoverer = mdnsDiscoverer;
        _crypto = crypto;
        _storage = storage;
        _logger = logger;
    }

    // ─── Discovery ────────────────────────────────────────────────────────────

    public IAsyncEnumerable<IReadOnlyList<DiscoveredDevice>> DiscoverDevicesAsync(
        CancellationToken ct = default)
        => _mdnsDiscoverer.DiscoverAsync(ct);

    // ─── Pairing ──────────────────────────────────────────────────────────────

    /// <summary>
    /// Full pairing handshake with a discovered device.
    /// Caller must supply the PIN shown on the Android screen.
    /// </summary>
    public async Task<Device> PairAsync(
        DiscoveredDevice discovered,
        string pin,
        CancellationToken ct = default)
    {
        _logger.LogInformation("Initiating pair with {name} @ {addr}:{port}",
            discovered.Name, discovered.Address, discovered.Port);

        var channel = _channelFactory.GetChannel(discovered.Address, discovered.Port);
        var stub = new PairingService.PairingServiceClient(channel);

        // Step 1: Exchange ECDH keys
        var keyPair = _crypto.GenerateKeyPair();
        var windowsDeviceId = GetWindowsDeviceId();

        PairResponse pairResponse;
        try
        {
            pairResponse = await stub.InitiatePairingAsync(
                new PairRequest
                {
                    RequesterDeviceId = windowsDeviceId,
                    RequesterDeviceName = Environment.MachineName,
                    EcdhPublicKey = ByteString.CopyFrom(keyPair.PublicKeyBytes),
                    Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                },
                cancellationToken: ct
            );
        }
        catch (RpcException ex)
        {
            throw new AppError.NetworkError($"gRPC InitiatePairing failed: {ex.Status.Detail}", ex);
        }

        if (pairResponse.Status == PairStatus.PairStatusAlreadyPaired)
        {
            // Re-use existing pairing
            var existing = await _storage.GetDeviceAsync(discovered.DeviceId);
            if (existing is not null) return existing;
        }

        // Derive shared secret
        var remotePublicKey = _crypto.ImportUncompressedPublicKey(
            pairResponse.EcdhPublicKey.ToByteArray());
        var sharedSecret = _crypto.ComputeSharedSecret(keyPair.PrivateKey, remotePublicKey);

        // Step 2: Confirm PIN
        var pinHash = _crypto.DerivePinHash(pin, pairResponse.SessionNonce);

        SessionToken sessionToken;
        try
        {
            sessionToken = await stub.ConfirmPairingAsync(
                new PinConfirmRequest
                {
                    RequesterDeviceId = windowsDeviceId,
                    SessionNonce = pairResponse.SessionNonce,
                    PinHash = pinHash,
                    Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                },
                cancellationToken: ct
            );
        }
        catch (RpcException ex)
        {
            throw new AppError.PairingError($"PIN confirmation failed: {ex.Status.Detail}");
        }

        if (!sessionToken.Success)
            throw new AppError.PairingError($"PIN rejected: {sessionToken.Error}");

        // Persist paired device (protect token via DPAPI)
        var device = new Device(
            Id: discovered.DeviceId,
            Name: discovered.Name,
            Address: discovered.Address,
            Port: discovered.Port,
            PublicKeyBase64: Convert.ToBase64String(keyPair.PublicKeyBytes),
            SessionToken: sessionToken.Token,
            SessionExpiresAt: DateTimeOffset.FromUnixTimeMilliseconds(sessionToken.ExpiresAt),
            LastConnectedAt: DateTimeOffset.UtcNow,
            IsPaired: true
        );

        await _storage.SaveDeviceAsync(device);
        _logger.LogInformation("Paired with {name} ✓", discovered.Name);

        return device;
    }

    /// <summary>Revokes pairing with a device locally and notifies Android.</summary>
    public async Task RevokePairingAsync(Device device, CancellationToken ct = default)
    {
        try
        {
            var channel = _channelFactory.GetChannel(device.Address, device.Port);
            var stub = new PairingService.PairingServiceClient(channel);

            await stub.RevokePairingAsync(new RevokePairRequest
            {
                RequesterDeviceId = GetWindowsDeviceId(),
                TargetDeviceId = device.Id,
                SessionToken = device.SessionToken,
            }, cancellationToken: ct);
        }
        catch (RpcException ex)
        {
            // Log but don't throw — local revoke always succeeds
            _logger.LogWarning(ex, "Remote revoke failed (device may be offline)");
        }

        await _storage.DeleteDeviceAsync(device.Id);
        _logger.LogInformation("Revoked pairing with {name}", device.Name);
    }

    private static string GetWindowsDeviceId()
        => $"windows-{Environment.MachineName}-{Environment.UserName}";
}
