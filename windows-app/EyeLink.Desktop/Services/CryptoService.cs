using Microsoft.Extensions.Logging;
using System;
using System.Security.Cryptography;
using System.Text;

namespace EyeLink.Desktop.Services;

/// <summary>
/// Handles ECDH P-256 key exchange and AES-256-GCM encryption/decryption.
/// Mirrors CryptoManager.kt on Android side exactly.
/// </summary>
public sealed class CryptoService
{
    private readonly ILogger<CryptoService> _logger;

    private const int GcmIvLength = 12;
    private const int GcmTagLength = 16;       // 128 bits / 8
    private const int Pbkdf2Iterations = 100_000;
    private const int KeySizeBytes = 32;       // AES-256

    public CryptoService(ILogger<CryptoService> logger) => _logger = logger;

    // ─── Key Pair ─────────────────────────────────────────────────────────────

    public record EcKeyPair(byte[] PublicKeyBytes, ECDiffieHellman PrivateKey);

    /// <summary>Generates an ephemeral ECDH P-256 key pair.</summary>
    public EcKeyPair GenerateKeyPair()
    {
        var ecdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var pubBytes = ExportUncompressedPublicKey(ecdh);
        return new EcKeyPair(pubBytes, ecdh);
    }

    /// <summary>
    /// Exports the public key as 65-byte uncompressed point (0x04 || X || Y).
    /// Compatible with Android's BouncyCastle encoding.
    /// </summary>
    public byte[] ExportUncompressedPublicKey(ECDiffieHellman ecdh)
    {
        var @params = ecdh.ExportParameters(false);
        var result = new byte[65];
        result[0] = 0x04;
        @params.Q.X!.CopyTo(result, 1);
        @params.Q.Y!.CopyTo(result, 33);
        return result;
    }

    /// <summary>Imports a 65-byte uncompressed P-256 point into an ECDiffieHellman.</summary>
    public ECDiffieHellman ImportUncompressedPublicKey(byte[] keyBytes)
    {
        if (keyBytes.Length != 65 || keyBytes[0] != 0x04)
            throw new ArgumentException("Invalid EC point: expected 65 bytes starting with 0x04");

        var x = keyBytes[1..33];
        var y = keyBytes[33..65];

        var ecParams = new ECParameters
        {
            Curve = ECCurve.NamedCurves.nistP256,
            Q = new ECPoint { X = x, Y = y },
        };

        return ECDiffieHellman.Create(ecParams);
    }

    /// <summary>Computes ECDH shared secret (raw 32 bytes).</summary>
    public byte[] ComputeSharedSecret(ECDiffieHellman localPrivate, ECDiffieHellman remotePublic)
    {
        return localPrivate.DeriveRawSecretAgreement(remotePublic.PublicKey);
    }

    // ─── Key Derivation ───────────────────────────────────────────────────────

    /// <summary>
    /// HKDF-SHA256 key derivation — mirrors Android CryptoManager.deriveKey().
    /// </summary>
    public byte[] DeriveKey(byte[] secret, string info, byte[] salt)
    {
        // HKDF Extract: PRK = HMAC-SHA256(salt, secret)
        using var hmac = new HMACSHA256(salt);
        var prk = hmac.ComputeHash(secret);

        // HKDF Expand: OKM = HMAC-SHA256(PRK, info || 0x01)
        using var hmac2 = new HMACSHA256(prk);
        var infoBytes = Encoding.UTF8.GetBytes(info);
        var expandInput = new byte[infoBytes.Length + 1];
        infoBytes.CopyTo(expandInput, 0);
        expandInput[^1] = 0x01;
        var okm = hmac2.ComputeHash(expandInput);

        return okm[..KeySizeBytes];
    }

    /// <summary>Helper for tests: derives a key from a simple string secret.</summary>
    internal byte[] DeriveTestKey(string secret)
        => DeriveKey(Encoding.UTF8.GetBytes(secret), "test", new byte[16]);

    // ─── AES-256-GCM ─────────────────────────────────────────────────────────

    /// <summary>
    /// Encrypts plaintext with AES-256-GCM.
    /// Returns IV (12 bytes) || ciphertext+tag.
    /// </summary>
    public byte[] Encrypt(byte[] keyBytes, byte[] plaintext)
    {
        var iv = RandomNumberGenerator.GetBytes(GcmIvLength);
        var ciphertext = new byte[plaintext.Length];
        var tag = new byte[GcmTagLength];

        using var aes = new AesGcm(keyBytes, GcmTagLength);
        aes.Encrypt(iv, plaintext, ciphertext, tag);

        // Pack: IV || ciphertext || tag
        var result = new byte[GcmIvLength + ciphertext.Length + GcmTagLength];
        iv.CopyTo(result, 0);
        ciphertext.CopyTo(result, GcmIvLength);
        tag.CopyTo(result, GcmIvLength + ciphertext.Length);
        return result;
    }

    /// <summary>
    /// Decrypts IV || ciphertext || tag with AES-256-GCM.
    /// Throws <see cref="CryptographicException"/> on auth tag mismatch.
    /// </summary>
    public byte[] Decrypt(byte[] keyBytes, byte[] ivAndCiphertextAndTag)
    {
        if (ivAndCiphertextAndTag.Length < GcmIvLength + GcmTagLength)
            throw new ArgumentException("Ciphertext too short");

        var iv = ivAndCiphertextAndTag[..GcmIvLength];
        var ciphertextLength = ivAndCiphertextAndTag.Length - GcmIvLength - GcmTagLength;
        var ciphertext = ivAndCiphertextAndTag[GcmIvLength..(GcmIvLength + ciphertextLength)];
        var tag = ivAndCiphertextAndTag[^GcmTagLength..];

        var plaintext = new byte[ciphertextLength];
        using var aes = new AesGcm(keyBytes, GcmTagLength);
        aes.Decrypt(iv, ciphertext, tag, plaintext);
        return plaintext;
    }

    // ─── Hashing ──────────────────────────────────────────────────────────────

    /// <summary>SHA-256 hash — used for chunk integrity verification.</summary>
    public byte[] Sha256(byte[] data) => SHA256.HashData(data);

    /// <summary>Hex-encoded SHA-256.</summary>
    public string Sha256Hex(byte[] data) => Convert.ToHexString(Sha256(data)).ToLowerInvariant();

    /// <summary>Constant-time byte array comparison.</summary>
    public bool ConstantTimeEquals(byte[] a, byte[] b) => CryptographicOperations.FixedTimeEquals(a, b);

    // ─── PIN Derivation ───────────────────────────────────────────────────────

    /// <summary>
    /// Derives PIN hash using PBKDF2-SHA256 — mirrors Android CryptoManager.derivePinHash().
    /// </summary>
    public string DerivePinHash(string pin, string nonce)
    {
        using var pbkdf2 = new Rfc2898DeriveBytes(
            pin,
            Encoding.UTF8.GetBytes(nonce),
            Pbkdf2Iterations,
            HashAlgorithmName.SHA256
        );
        var hash = pbkdf2.GetBytes(KeySizeBytes);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    // ─── Session Token ────────────────────────────────────────────────────────

    /// <summary>Generates HMAC-SHA256 session token — mirrors Android CryptoManager.generateSessionToken().</summary>
    public string GenerateSessionToken(byte[] sharedSecret, string deviceId, long timestamp)
    {
        using var hmac = new HMACSHA256(sharedSecret);
        var data = Encoding.UTF8.GetBytes($"{deviceId}:{timestamp}");
        var token = hmac.ComputeHash(data);
        return Convert.ToHexString(token).ToLowerInvariant();
    }

    /// <summary>Generates a random 6-digit PIN.</summary>
    public string GeneratePin()
    {
        var n = RandomNumberGenerator.GetInt32(1_000_000);
        return n.ToString("D6");
    }

    /// <summary>Cryptographically secure random bytes.</summary>
    public byte[] RandomBytes(int length) => RandomNumberGenerator.GetBytes(length);
}
