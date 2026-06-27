using EyeLink.Desktop.Models;
using EyeLink.Desktop.Services;
using FluentAssertions;
using Microsoft.Extensions.Logging.Abstractions;
using System;
using System.Text;
using Xunit;

namespace EyeLink.Desktop.Tests;

public sealed class ModelTests
{
    [Fact]
    public void FileTransfer_Progress_ReturnsCorrectFraction()
    {
        var transfer = new FileTransfer(
            Id: Guid.NewGuid().ToString(),
            DeviceId: "dev1",
            FileName: "test.zip",
            FilePath: @"C:\test.zip",
            TotalBytes: 1000,
            BytesTransferred: 250,
            ChunksTotal: 10,
            ChunksDone: 2,
            Direction: TransferDirection.Send,
            State: TransferState.InProgress,
            Sha256: "abc",
            StartedAt: DateTimeOffset.UtcNow,
            CompletedAt: null,
            Error: null
        );

        transfer.Progress.Should().BeApproximately(0.25f, 0.001f);
    }

    [Fact]
    public void FileTransfer_Progress_ReturnsZero_WhenTotalBytesIsZero()
    {
        var transfer = new FileTransfer(
            Id: Guid.NewGuid().ToString(),
            DeviceId: "dev1",
            FileName: "empty.txt",
            FilePath: @"C:\empty.txt",
            TotalBytes: 0,
            BytesTransferred: 0,
            ChunksTotal: 0,
            ChunksDone: 0,
            Direction: TransferDirection.Receive,
            State: TransferState.Pending,
            Sha256: string.Empty,
            StartedAt: DateTimeOffset.UtcNow,
            CompletedAt: null,
            Error: null
        );

        transfer.Progress.Should().Be(0f);
    }

    [Fact]
    public void ConnectionState_Pattern_Matching_Works()
    {
        ConnectionState state = new ConnectionState.Connected(
            new Device(
                "id1", "Pixel 7", "192.168.1.100", 50051,
                "pubkey", "token",
                DateTimeOffset.UtcNow.AddDays(7),
                DateTimeOffset.UtcNow,
                true
            )
        );

        var text = state switch
        {
            ConnectionState.Connected c => $"Connected to {c.Device.Name}",
            ConnectionState.Disconnected => "Disconnected",
            _ => "Other",
        };

        text.Should().Be("Connected to Pixel 7");
    }

    [Fact]
    public void StreamConfig_DefaultValues_AreCorrect()
    {
        var config = new StreamConfig();
        config.Width.Should().Be(1280);
        config.Height.Should().Be(720);
        config.Fps.Should().Be(30);
        config.BitrateKbps.Should().Be(2000);
        config.Codec.Should().Be(VideoCodec.H264);
    }
}

public sealed class CryptoServiceTests
{
    private readonly CryptoService _crypto = new(NullLogger<CryptoService>.Instance);

    [Fact]
    public void GenerateKeyPair_ReturnsDifferentKeyPairs()
    {
        var kp1 = _crypto.GenerateKeyPair();
        var kp2 = _crypto.GenerateKeyPair();

        kp1.PublicKeyBytes.Should().NotEqual(kp2.PublicKeyBytes);
    }

    [Fact]
    public void EncryptDecrypt_RoundTrip_ReturnsOriginal()
    {
        var key = _crypto.DeriveTestKey("test-secret");
        var plaintext = Encoding.UTF8.GetBytes("Hello, EyeDispLink!");

        var ciphertext = _crypto.Encrypt(key, plaintext);
        var decrypted = _crypto.Decrypt(key, ciphertext);

        decrypted.Should().Equal(plaintext);
    }

    [Fact]
    public void Encrypt_ProducesDifferentCiphertext_EachCall()
    {
        var key = _crypto.DeriveTestKey("test-secret");
        var plaintext = Encoding.UTF8.GetBytes("same data");

        var c1 = _crypto.Encrypt(key, plaintext);
        var c2 = _crypto.Encrypt(key, plaintext);

        // Different IVs → different ciphertexts
        c1.Should().NotEqual(c2);
    }

    [Fact]
    public void Decrypt_WithWrongKey_ThrowsCryptographicException()
    {
        var key1 = _crypto.DeriveTestKey("key1");
        var key2 = _crypto.DeriveTestKey("key2");
        var plaintext = Encoding.UTF8.GetBytes("secret data");

        var ciphertext = _crypto.Encrypt(key1, plaintext);

        var act = () => _crypto.Decrypt(key2, ciphertext);
        act.Should().Throw<System.Security.Cryptography.CryptographicException>();
    }

    [Fact]
    public void Sha256_SameInput_ProducesSameHash()
    {
        var data = Encoding.UTF8.GetBytes("test chunk data");
        var h1 = _crypto.Sha256(data);
        var h2 = _crypto.Sha256(data);

        h1.Should().Equal(h2);
        h1.Should().HaveCount(32);
    }

    [Fact]
    public void DerivePinHash_DifferentPins_ProduceDifferentHashes()
    {
        const string nonce = "test-nonce-12345";
        var h1 = _crypto.DerivePinHash("123456", nonce);
        var h2 = _crypto.DerivePinHash("654321", nonce);

        h1.Should().NotBe(h2);
    }
}
