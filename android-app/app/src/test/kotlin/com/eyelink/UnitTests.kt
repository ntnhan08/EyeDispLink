package com.eyelink

import com.eyelink.core.crypto.CryptoManager
import com.eyelink.domain.model.*
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.usecase.GetPairedDeviceUseCase
import com.eyelink.domain.usecase.RemovePairedDeviceUseCase

// ─── CryptoManager Tests ─────────────────────────────────────────────────────

class CryptoManagerTest {

    private lateinit var crypto: CryptoManager

    @BeforeEach
    fun setup() {
        crypto = CryptoManager()
    }

    @Test
    fun `generateKeyPair returns distinct key pairs`() {
        val kp1 = crypto.generateKeyPair()
        val kp2 = crypto.generateKeyPair()
        assertFalse(
            crypto.encodePublicKey(kp1.public).contentEquals(
                crypto.encodePublicKey(kp2.public)
            ),
            "Key pairs must be unique"
        )
    }

    @Test
    fun `encodePublicKey returns 65 bytes starting with 0x04`() {
        val kp = crypto.generateKeyPair()
        val encoded = crypto.encodePublicKey(kp.public)
        assertEquals(65, encoded.size)
        assertEquals(0x04.toByte(), encoded[0])
    }

    @Test
    fun `sha256 produces 32 bytes`() {
        val hash = crypto.sha256("test input".toByteArray())
        assertEquals(32, hash.size)
    }

    @Test
    fun `sha256 same input produces same output`() {
        val data = "deterministic".toByteArray()
        assertArrayEquals(crypto.sha256(data), crypto.sha256(data))
    }

    @Test
    fun `sha256 different input produces different output`() {
        val h1 = crypto.sha256("input1".toByteArray())
        val h2 = crypto.sha256("input2".toByteArray())
        assertFalse(h1.contentEquals(h2))
    }

    @Test
    fun `derivePinHash produces consistent result for same input`() {
        val pin = "123456"
        val nonce = "test-nonce-abcdef"
        val h1 = crypto.derivePinHash(pin, nonce)
        val h2 = crypto.derivePinHash(pin, nonce)
        assertEquals(h1, h2)
    }

    @Test
    fun `derivePinHash produces different result for different PIN`() {
        val nonce = "same-nonce"
        val h1 = crypto.derivePinHash("111111", nonce)
        val h2 = crypto.derivePinHash("222222", nonce)
        assertNotEquals(h1, h2)
    }

    @Test
    fun `randomBytes returns requested length`() {
        assertEquals(16, crypto.randomBytes(16).size)
        assertEquals(32, crypto.randomBytes(32).size)
        assertEquals(12, crypto.randomBytes(12).size)
    }
}

// ─── Domain model tests ───────────────────────────────────────────────────────

class FileTransferModelTest {

    @Test
    fun `progressFraction returns 0 when totalBytes is 0`() {
        val t = makeTransfer(totalBytes = 0, bytesTransferred = 0)
        assertEquals(0f, t.progressFraction)
    }

    @Test
    fun `progressFraction returns 0_5 at half completion`() {
        val t = makeTransfer(totalBytes = 1000, bytesTransferred = 500)
        assertEquals(0.5f, t.progressFraction, 0.001f)
    }

    @Test
    fun `progressFraction returns 1 when complete`() {
        val t = makeTransfer(totalBytes = 1000, bytesTransferred = 1000)
        assertEquals(1f, t.progressFraction, 0.001f)
    }

    private fun makeTransfer(totalBytes: Long, bytesTransferred: Long) = FileTransfer(
        id = "test-id",
        deviceId = "dev1",
        fileName = "test.zip",
        filePath = "/storage/test.zip",
        totalBytes = totalBytes,
        bytesTransferred = bytesTransferred,
        chunksTotal = 10,
        chunksDone = 5,
        direction = TransferDirection.SEND,
        state = TransferState.IN_PROGRESS,
        sha256 = "abc",
        startedAt = System.currentTimeMillis(),
        completedAt = null,
        error = null,
    )
}

// ─── UseCase Tests ────────────────────────────────────────────────────────────

class GetPairedDeviceUseCaseTest {

    private val repository: DeviceRepository = mockk()
    private lateinit var useCase: GetPairedDeviceUseCase

    @BeforeEach
    fun setup() {
        useCase = GetPairedDeviceUseCase(repository)
    }

    @Test
    fun `returns device when found`() = runTest {
        val device = fakeDevice()
        coEvery { repository.getPairedDevice("id1") } returns device

        val result = useCase("id1")

        assertEquals(device, result)
        coVerify(exactly = 1) { repository.getPairedDevice("id1") }
    }

    @Test
    fun `returns null when not found`() = runTest {
        coEvery { repository.getPairedDevice("missing") } returns null

        val result = useCase("missing")

        assertNull(result)
    }
}

class RemovePairedDeviceUseCaseTest {

    private val repository: DeviceRepository = mockk()
    private lateinit var useCase: RemovePairedDeviceUseCase

    @BeforeEach
    fun setup() {
        useCase = RemovePairedDeviceUseCase(repository)
    }

    @Test
    fun `delegates to repository`() = runTest {
        coEvery { repository.deletePairedDevice("id1") } returns Result.Success(Unit)

        val result = useCase("id1")

        assertTrue(result is Result.Success)
        coVerify(exactly = 1) { repository.deletePairedDevice("id1") }
    }

    @Test
    fun `propagates failure from repository`() = runTest {
        val error = AppError.StorageError("DB error")
        coEvery { repository.deletePairedDevice("id1") } returns Result.Failure(error)

        val result = useCase("id1")

        assertTrue(result is Result.Failure)
        assertEquals(error, (result as Result.Failure).error)
    }
}

// ─── Helpers ─────────────────────────────────────────────────────────────────

private fun fakeDevice(id: String = "id1") = Device(
    id = id,
    name = "Pixel 7",
    address = "192.168.1.100",
    port = 50051,
    publicKeyBase64 = "dGVzdGtleQ==",
    sessionToken = "token123",
    sessionExpiresAt = System.currentTimeMillis() + 86_400_000,
    lastConnectedAt = System.currentTimeMillis(),
    isPaired = true,
)
