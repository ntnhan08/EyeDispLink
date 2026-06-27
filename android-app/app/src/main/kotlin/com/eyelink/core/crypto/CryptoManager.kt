package com.eyelink.core.crypto

import java.security.*
import java.security.spec.*
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

private const val EC_ALGORITHM = "EC"
private const val ECDH_ALGORITHM = "ECDH"
private const val AES_ALGORITHM = "AES"
private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
private const val GCM_IV_LENGTH = 12        // bytes
private const val GCM_TAG_LENGTH = 128      // bits
private const val KEY_SIZE_BITS = 256

/**
 * Handles ECDH P-256 key exchange and AES-256-GCM encryption/decryption.
 * All operations are pure — no state held here except the key pair.
 */
@Singleton
class CryptoManager @Inject constructor() {

    /**
     * Generates an ephemeral ECDH P-256 key pair.
     * Call once per pairing session.
     */
    fun generateKeyPair(): KeyPair {
        val keyPairGen = KeyPairGenerator.getInstance(EC_ALGORITHM)
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        return keyPairGen.generateKeyPair()
    }

    /**
     * Returns the uncompressed public key (65 bytes: 04 || X || Y).
     */
    fun encodePublicKey(publicKey: PublicKey): ByteArray {
        // Java EC public key is already in X9.62 uncompressed format via getEncoded()
        // We extract just the Q point (last 65 bytes of SubjectPublicKeyInfo)
        val encoded = publicKey.encoded  // SubjectPublicKeyInfo format
        return encoded.takeLast(65).toByteArray()
    }

    /**
     * Reconstructs a PublicKey from 65-byte uncompressed point.
     */
    fun decodePublicKey(keyBytes: ByteArray): PublicKey {
        require(keyBytes.size == 65 && keyBytes[0] == 0x04.toByte()) {
            "Invalid EC point: expected 65 bytes starting with 0x04"
        }
        val keyFactory = KeyFactory.getInstance(EC_ALGORITHM)
        val ecSpec = ECNamedCurveTable.getParameterSpec("secp256r1")
        // Use BouncyCastle for decoding raw EC point
        val ecPoint = ecSpec.curve.decodePoint(keyBytes)
        val pubKeySpec = ECPublicKeySpec(
            java.security.spec.ECPoint(
                ecPoint.affineXCoord.toBigInteger(),
                ecPoint.affineYCoord.toBigInteger(),
            ),
            (keyFactory.generatePublic(
                java.security.spec.ECPublicKeySpec(
                    java.security.spec.ECPoint.POINT_INFINITY,
                    ECNamedCurveTable.getECParameterSpec("secp256r1").toSpec(),
                )
            ) as java.security.interfaces.ECPublicKey).params,
        )
        return keyFactory.generatePublic(pubKeySpec)
    }

    /**
     * Computes ECDH shared secret from local private key + remote public key.
     * Returns raw 32-byte shared secret (not yet KDF-derived).
     */
    fun computeSharedSecret(privateKey: PrivateKey, remotePublicKey: PublicKey): ByteArray {
        val keyAgreement = KeyAgreement.getInstance(ECDH_ALGORITHM)
        keyAgreement.init(privateKey)
        keyAgreement.doPhase(remotePublicKey, true)
        return keyAgreement.generateSecret()
    }

    /**
     * HKDF-SHA256 key derivation.
     * Derives a 256-bit AES key from the raw shared secret.
     *
     * @param secret   Raw ECDH shared secret (32 bytes)
     * @param info     Context string (e.g., "file:<file_id>" or "session")
     * @param salt     Random salt (16 bytes recommended); use nonce from PairResponse
     */
    fun deriveKey(secret: ByteArray, info: String, salt: ByteArray): SecretKey {
        // HKDF Extract: PRK = HMAC-SHA256(salt, secret)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(secret)

        // HKDF Expand: OKM = HMAC-SHA256(PRK, info || 0x01)
        mac.init(javax.crypto.spec.SecretKeySpec(prk, "HmacSHA256"))
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        mac.update(infoBytes)
        mac.update(0x01.toByte())
        val okm = mac.doFinal()

        return SecretKeySpec(okm.take(32).toByteArray(), AES_ALGORITHM)
    }

    /**
     * Encrypts [plaintext] with AES-256-GCM.
     * Returns [iv (12 bytes) || ciphertext+tag].
     */
    fun encrypt(key: SecretKey, plaintext: ByteArray): ByteArray {
        val iv = ByteArray(GCM_IV_LENGTH).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        val ciphertext = cipher.doFinal(plaintext)
        // Prepend IV
        return iv + ciphertext
    }

    /**
     * Decrypts [ivAndCiphertext] (iv || ciphertext+tag) with AES-256-GCM.
     * Returns plaintext.
     * @throws AEADBadTagException if authentication tag verification fails
     */
    fun decrypt(key: SecretKey, ivAndCiphertext: ByteArray): ByteArray {
        require(ivAndCiphertext.size > GCM_IV_LENGTH) {
            "Ciphertext too short: ${ivAndCiphertext.size} bytes"
        }
        val iv = ivAndCiphertext.copyOfRange(0, GCM_IV_LENGTH)
        val ciphertext = ivAndCiphertext.copyOfRange(GCM_IV_LENGTH, ivAndCiphertext.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        return cipher.doFinal(ciphertext)
    }

    /**
     * Extracts IV from the first 12 bytes of an encrypted blob.
     * Used when proto stores IV and ciphertext separately.
     */
    fun extractIv(ivAndCiphertext: ByteArray): ByteArray =
        ivAndCiphertext.copyOfRange(0, GCM_IV_LENGTH)

    /**
     * Computes SHA-256 hash of [data]. Used for chunk integrity verification.
     */
    fun sha256(data: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(data)
    }

    /**
     * Generates a cryptographically secure random byte array of [length] bytes.
     */
    fun randomBytes(length: Int): ByteArray {
        return ByteArray(length).also { SecureRandom().nextBytes(it) }
    }

    /**
     * Generates a PIN by hashing (PBKDF2-SHA256) user input against nonce.
     * Compatible with Windows side verification.
     */
    fun derivePinHash(pin: String, nonce: String): String {
        val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = javax.crypto.spec.PBEKeySpec(
            pin.toCharArray(),
            nonce.toByteArray(Charsets.UTF_8),
            100_000,
            KEY_SIZE_BITS,
        )
        val hash = factory.generateSecret(spec).encoded
        return hash.joinToString("") { "%02x".format(it) }
    }

    /**
     * Generates HMAC-SHA256 session token.
     */
    fun generateSessionToken(sharedSecret: ByteArray, deviceId: String, timestamp: Long): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(sharedSecret, "HmacSHA256"))
        val data = "$deviceId:$timestamp".toByteArray(Charsets.UTF_8)
        val hmac = mac.doFinal(data)
        return hmac.joinToString("") { "%02x".format(it) }
    }
}

// Extension to convert BouncyCastle ECNamedCurveSpec → JCA ECParameterSpec
private fun org.bouncycastle.jce.spec.ECNamedCurveParameterSpec.toSpec(): java.security.spec.ECParameterSpec {
    val curve = java.security.spec.EllipticCurve(
        java.security.spec.ECFieldFp(this.curve.field.characteristic),
        this.curve.a.toBigInteger(),
        this.curve.b.toBigInteger(),
    )
    val g = java.security.spec.ECPoint(
        this.g.affineXCoord.toBigInteger(),
        this.g.affineYCoord.toBigInteger(),
    )
    return java.security.spec.ECParameterSpec(curve, g, this.n, this.h.toInt())
}
