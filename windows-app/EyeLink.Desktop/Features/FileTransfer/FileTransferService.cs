using EyeLink.Desktop.Core.Grpc;
using EyeLink.Desktop.Grpc.Proto;
using EyeLink.Desktop.Models;
using Google.Protobuf;
using Grpc.Core;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.Features.FileTransfer;

/// <summary>
/// Handles bidirectional chunked file transfer with AES-256-GCM encryption and resume support.
/// </summary>
public sealed class FileTransferService
{
    private readonly GrpcChannelFactory _channelFactory;
    private readonly CryptoService _crypto;
    private readonly ILogger<FileTransferService> _logger;

    private const int ChunkSizeBytes = 1 * 1024 * 1024;   // 1MB

    // Active transfer progress: fileId → bytes transferred
    private readonly ConcurrentDictionary<string, long> _progress = new();

    public event Action<string, long, long>? OnProgressChanged;   // (fileId, done, total)
    public event Action<string>? OnTransferCompleted;              // fileId
    public event Action<string, string>? OnTransferFailed;        // (fileId, error)

    public FileTransferService(
        GrpcChannelFactory channelFactory,
        CryptoService crypto,
        ILogger<FileTransferService> logger)
    {
        _channelFactory = channelFactory;
        _crypto = crypto;
        _logger = logger;
    }

    // ─── Send File (Windows → Android) ───────────────────────────────────────

    public async Task SendFileAsync(
        string filePath,
        Device device,
        CancellationToken ct = default)
    {
        if (!File.Exists(filePath))
            throw new FileNotFoundException("File not found", filePath);

        var fileId = Guid.NewGuid().ToString();
        var fileName = Path.GetFileName(filePath);
        var fileInfo = new FileInfo(filePath);
        var totalBytes = fileInfo.Length;
        var chunksTotal = (int)Math.Ceiling((double)totalBytes / ChunkSizeBytes);

        // Derive per-file AES key
        var salt = _crypto.RandomBytes(16);
        var fileKey = _crypto.DeriveKey(
            secret: Convert.FromBase64String(device.PublicKeyBase64),
            info: $"file:{fileId}",
            salt: salt
        );

        // Check for resume
        var receivedChunks = await QueryReceivedChunksAsync(device, fileId, ct);
        var skipSet = receivedChunks.ToHashSet();
        _logger.LogInformation("Sending {file} ({total} bytes, {chunks} chunks, {skip} resumed)",
            fileName, totalBytes, chunksTotal, skipSet.Count);

        var channel = _channelFactory.GetChannel(device.Address, device.Port);
        var stub = new FileTransferService.FileTransferServiceClient(channel);

        long bytesSent = skipSet.Count * (long)ChunkSizeBytes;

        async IAsyncEnumerable<FileChunk> ChunkStream()
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, ChunkSizeBytes, true);

            var buffer = new byte[ChunkSizeBytes];
            int chunkIndex = 0;
            // Embed salt in first chunk's sessionToken: "salt:<hexSalt>:<realToken>"
            var saltHex = Convert.ToHexString(salt).ToLowerInvariant();

            while (true)
            {
                ct.ThrowIfCancellationRequested();
                int bytesRead = await fs.ReadAsync(buffer, ct);
                if (bytesRead == 0) break;

                if (skipSet.Contains(chunkIndex))
                {
                    chunkIndex++;
                    continue;
                }

                var chunk = buffer[..bytesRead];
                var chunkHash = _crypto.Sha256(chunk);

                // Encrypt: IV || ciphertext+tag
                var encrypted = _crypto.Encrypt(fileKey, chunk);
                var iv = encrypted[..12];
                var ciphertext = encrypted[12..];

                // Encode salt into sessionToken on first chunk only
                var tokenField = chunkIndex == 0
                    ? $"salt:{saltHex}:{device.SessionToken}"
                    : device.SessionToken;

                yield return new FileChunk
                {
                    FileId = fileId,
                    FileName = chunkIndex == 0 ? fileName : string.Empty,
                    FileSize = chunkIndex == 0 ? totalBytes : 0,
                    ChunkIndex = chunkIndex,
                    TotalChunks = chunksTotal,
                    Data = ByteString.CopyFrom(ciphertext),
                    ChunkSha256 = ByteString.CopyFrom(chunkHash),
                    ChunkIv = ByteString.CopyFrom(iv),
                    IsLast = chunkIndex == chunksTotal - 1,
                    SessionToken = tokenField,
                };

                bytesSent += bytesRead;
                _progress[fileId] = bytesSent;
                OnProgressChanged?.Invoke(fileId, bytesSent, totalBytes);
                chunkIndex++;
            }
        }

        try
        {
            var result = await stub.UploadFileAsync(ChunkStream(), cancellationToken: ct);
            if (result.Success)
            {
                _logger.LogInformation("Upload complete: {file} ({bytes} bytes)", fileName, result.BytesReceived);
                OnTransferCompleted?.Invoke(fileId);
            }
            else
            {
                _logger.LogError("Upload failed: {err}", result.Error);
                OnTransferFailed?.Invoke(fileId, result.Error);
                throw new IOException($"Upload rejected: {result.Error}");
            }
        }
        catch (RpcException ex)
        {
            OnTransferFailed?.Invoke(fileId, ex.Status.Detail);
            throw new AppError.NetworkError($"gRPC upload error: {ex.Status.Detail}", ex);
        }
        finally
        {
            _progress.TryRemove(fileId, out _);
        }
    }

    // ─── Receive File (Android → Windows) ────────────────────────────────────

    public async Task ReceiveFileAsync(
        string fileId,
        string remoteFilePath,
        Device device,
        string saveDirectory,
        CancellationToken ct = default)
    {
        var channel = _channelFactory.GetChannel(device.Address, device.Port);
        var stub = new FileTransferService.FileTransferServiceClient(channel);

        var stream = stub.DownloadFile(new FileRequest
        {
            FileId = fileId,
            FilePath = remoteFilePath,
            SessionToken = device.SessionToken,
        }, cancellationToken: ct);

        string? fileName = null;
        long totalBytes = 0;
        var chunkBuffer = new Dictionary<int, byte[]>();
        byte[]? fileKey = null;

        await foreach (var chunk in stream.ResponseStream.ReadAllAsync(ct))
        {
            if (chunk.ChunkIndex == 0)
            {
                fileName = chunk.FileName;
                totalBytes = chunk.FileSize;

                // Parse salt from first chunk's sessionToken: "salt:<hexSalt>:<realToken>"
                byte[] salt;
                string realToken;
                var tokenField = chunk.SessionToken;
                if (tokenField.StartsWith("salt:", StringComparison.Ordinal))
                {
                    var parts = tokenField.Split(':', 3);
                    // parts[0]="salt", parts[1]=hexSalt, parts[2]=realToken
                    if (parts.Length == 3)
                    {
                        salt = Convert.FromHexString(parts[1]);
                        realToken = parts[2];
                    }
                    else
                    {
                        salt = new byte[16];
                        realToken = tokenField;
                    }
                }
                else
                {
                    salt = new byte[16];
                    realToken = tokenField;
                }

                fileKey = _crypto.DeriveKey(
                    secret: System.Text.Encoding.UTF8.GetBytes(realToken),
                    info: $"file:{chunk.FileId}",
                    salt: salt
                );

                _logger.LogInformation("Receiving {name} ({size} bytes)", fileName, totalBytes);
            }

            if (fileKey is null) throw new InvalidOperationException("File key not initialised");

            // Decrypt chunk
            var iv = chunk.ChunkIv.ToByteArray();
            var ciphertext = chunk.Data.ToByteArray();
            var ivAndCiphertext = new byte[iv.Length + ciphertext.Length];
            iv.CopyTo(ivAndCiphertext, 0);
            ciphertext.CopyTo(ivAndCiphertext, iv.Length);

            var plaintext = _crypto.Decrypt(fileKey, ivAndCiphertext);

            // Verify integrity
            var expectedHash = chunk.ChunkSha256.ToByteArray();
            var actualHash = _crypto.Sha256(plaintext);
            if (!_crypto.ConstantTimeEquals(expectedHash, actualHash))
            {
                throw new IOException($"Chunk {chunk.ChunkIndex} SHA-256 mismatch — transfer corrupted");
            }

            chunkBuffer[chunk.ChunkIndex] = plaintext;

            var bytesReceived = chunkBuffer.Values.Sum(b => (long)b.Length);
            OnProgressChanged?.Invoke(fileId, bytesReceived, totalBytes);
        }

        // Reassemble and write
        if (fileName is null || !chunkBuffer.Any())
        {
            OnTransferFailed?.Invoke(fileId, "No data received");
            return;
        }

        var savePath = Path.Combine(saveDirectory, fileName);
        Directory.CreateDirectory(saveDirectory);

        await using var outStream = new FileStream(savePath, FileMode.Create, FileAccess.Write, FileShare.None);
        foreach (var key in chunkBuffer.Keys.OrderBy(k => k))
        {
            await outStream.WriteAsync(chunkBuffer[key], ct);
        }

        _logger.LogInformation("File saved: {path}", savePath);
        OnTransferCompleted?.Invoke(fileId);
    }

    // ─── Resume Support ───────────────────────────────────────────────────────

    private async Task<IReadOnlyList<int>> QueryReceivedChunksAsync(
        Device device, string fileId, CancellationToken ct)
    {
        try
        {
            var channel = _channelFactory.GetChannel(device.Address, device.Port);
            var stub = new FileTransferService.FileTransferServiceClient(channel);
            var status = await stub.QueryTransferStatusAsync(new TransferStatusRequest
            {
                FileId = fileId,
                SessionToken = device.SessionToken,
            }, cancellationToken: ct);
            return status.ChunksReceived;
        }
        catch (RpcException)
        {
            return Array.Empty<int>();
        }
    }

    public long GetProgress(string fileId) =>
        _progress.TryGetValue(fileId, out var v) ? v : 0;
}
