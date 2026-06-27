using System;
using System.Collections.Generic;

namespace EyeLink.Desktop.Models;

/// <summary>
/// A paired Android device.
/// </summary>
public sealed record Device(
    string Id,
    string Name,
    string Address,
    int Port,
    string PublicKeyBase64,
    string SessionToken,
    DateTimeOffset SessionExpiresAt,
    DateTimeOffset LastConnectedAt,
    bool IsPaired
);

/// <summary>
/// A device discovered on LAN via mDNS (before pairing).
/// </summary>
public sealed record DiscoveredDevice(
    string Name,
    string Address,
    int Port,
    string DeviceId,
    DateTimeOffset DiscoveredAt
);

/// <summary>
/// Video streaming configuration.
/// </summary>
public sealed record StreamConfig(
    int Width = 1280,
    int Height = 720,
    int Fps = 30,
    int BitrateKbps = 2000,
    VideoCodec Codec = VideoCodec.H264
);

public enum VideoCodec { H264, H265, VP8, VP9, AV1 }

/// <summary>
/// File transfer progress snapshot.
/// </summary>
public sealed record FileTransfer(
    string Id,
    string DeviceId,
    string FileName,
    string FilePath,
    long TotalBytes,
    long BytesTransferred,
    int ChunksTotal,
    int ChunksDone,
    TransferDirection Direction,
    TransferState State,
    string Sha256,
    DateTimeOffset StartedAt,
    DateTimeOffset? CompletedAt,
    string? Error
)
{
    public float Progress => TotalBytes == 0 ? 0f : (float)BytesTransferred / TotalBytes;
    public string SpeedDisplay { get; init; } = string.Empty;
    public string EtaDisplay { get; init; } = string.Empty;
}

public enum TransferDirection { Send, Receive }
public enum TransferState { Pending, InProgress, Completed, Failed, Cancelled }

/// <summary>
/// Connection state machine states.
/// </summary>
public abstract record ConnectionState
{
    public sealed record Disconnected : ConnectionState;
    public sealed record Discovering : ConnectionState;
    public sealed record Pairing(string DeviceName) : ConnectionState;
    public sealed record Connected(Device Device) : ConnectionState;
    public sealed record Streaming(Device Device, StreamConfig Config) : ConnectionState;
    public sealed record Reconnecting(Device Device, int Attempt, int MaxAttempts) : ConnectionState;
    public sealed record Error(string Message, Exception? Cause = null) : ConnectionState;
}

/// <summary>
/// Pairing flow state.
/// </summary>
public abstract record PairingState
{
    public sealed record Idle : PairingState;
    public sealed record WaitingForPin(DateTimeOffset ExpiresAt) : PairingState;
    public sealed record Verifying : PairingState;
    public sealed record Success(Device PairedDevice) : PairingState;
    public sealed record Failed(string Reason) : PairingState;
}

/// <summary>
/// Stream quality metrics from WebRTC stats.
/// </summary>
public sealed record StreamMetrics(
    double LatencyMs,
    double PacketLoss,
    int ActualBitrateKbps,
    int ActualFps,
    int Width,
    int Height,
    DateTimeOffset UpdatedAt
);

/// <summary>
/// Application-typed error hierarchy.
/// </summary>
public abstract class AppError(string message, Exception? inner = null)
    : Exception(message, inner)
{
    public sealed class NetworkError(string message, Exception? inner = null)
        : AppError(message, inner);
    public sealed class AuthError(string message) : AppError(message);
    public sealed class TimeoutError(string message) : AppError(message);
    public sealed class PairingError(string message) : AppError(message);
    public sealed class FileError(string message, Exception? inner = null)
        : AppError(message, inner);
    public sealed class StreamingError(string message, Exception? inner = null)
        : AppError(message, inner);
    public sealed class CryptoError(string message, Exception? inner = null)
        : AppError(message, inner);
    public sealed class StorageError(string message, Exception? inner = null)
        : AppError(message, inner);
}
