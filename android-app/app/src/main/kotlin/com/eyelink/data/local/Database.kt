package com.eyelink.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

// ─── Entities ────────────────────────────────────────────────────────────────

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val publicKeyBase64: String,
    val sessionToken: String,
    val sessionExpiresAt: Long,
    val lastConnectedAt: Long,
    val isPaired: Boolean,
)

@Entity(tableName = "file_transfers")
data class FileTransferEntity(
    @PrimaryKey val id: String,
    val deviceId: String,
    val fileName: String,
    val filePath: String,
    val totalBytes: Long,
    val bytesTransferred: Long,
    val chunksTotal: Int,
    val chunksDone: Int,
    val direction: String,   // "SEND" | "RECEIVE"
    val state: String,       // TransferState.name
    val sha256: String,
    val startedAt: Long,
    val completedAt: Long?,
    val error: String?,
)

@Entity(
    tableName = "received_chunks",
    primaryKeys = ["transferId", "chunkIndex"],
)
data class ReceivedChunkEntity(
    val transferId: String,
    val chunkIndex: Int,
)

// ─── DAOs ────────────────────────────────────────────────────────────────────

@Dao
interface DeviceDao {
    @Query("SELECT * FROM devices WHERE isPaired = 1 ORDER BY lastConnectedAt DESC")
    fun observePairedDevices(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices WHERE id = :deviceId")
    suspend fun getDevice(deviceId: String): DeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: DeviceEntity)

    @Query("DELETE FROM devices WHERE id = :deviceId")
    suspend fun delete(deviceId: String)

    @Query("UPDATE devices SET lastConnectedAt = :timestamp WHERE id = :deviceId")
    suspend fun updateLastConnected(deviceId: String, timestamp: Long)

    @Query("""
        UPDATE devices 
        SET sessionToken = :token, sessionExpiresAt = :expiresAt 
        WHERE id = :deviceId
    """)
    suspend fun updateSession(deviceId: String, token: String, expiresAt: Long)
}

@Dao
interface FileTransferDao {
    @Query("""
        SELECT * FROM file_transfers 
        WHERE state IN ('PENDING', 'IN_PROGRESS') 
        ORDER BY startedAt DESC
    """)
    fun observeActiveTransfers(): Flow<List<FileTransferEntity>>

    @Query("SELECT * FROM file_transfers WHERE id = :id")
    suspend fun getTransfer(id: String): FileTransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(transfer: FileTransferEntity)

    @Query("""
        UPDATE file_transfers 
        SET bytesTransferred = :bytes, chunksDone = :chunks 
        WHERE id = :id
    """)
    suspend fun updateProgress(id: String, bytes: Long, chunks: Int)

    @Query("UPDATE file_transfers SET state = 'COMPLETED', completedAt = :time WHERE id = :id")
    suspend fun markCompleted(id: String, time: Long)

    @Query("UPDATE file_transfers SET state = 'FAILED', error = :error WHERE id = :id")
    suspend fun markFailed(id: String, error: String)

    @Query("UPDATE file_transfers SET state = 'CANCELLED' WHERE id = :id")
    suspend fun markCancelled(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReceivedChunk(chunk: ReceivedChunkEntity)

    @Query("SELECT chunkIndex FROM received_chunks WHERE transferId = :transferId")
    suspend fun getReceivedChunks(transferId: String): List<Int>
}

// ─── Database ─────────────────────────────────────────────────────────────────

@Database(
    entities = [
        DeviceEntity::class,
        FileTransferEntity::class,
        ReceivedChunkEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class EyeLinkDatabase : RoomDatabase() {
    abstract fun deviceDao(): DeviceDao
    abstract fun fileTransferDao(): FileTransferDao
}
