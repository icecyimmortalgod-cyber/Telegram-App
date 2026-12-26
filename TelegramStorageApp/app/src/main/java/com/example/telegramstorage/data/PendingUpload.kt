package com.example.telegramstorage.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.util.Date

/**
 * One file waiting to be uploaded (or that failed). Persisted so uploads survive leaving the
 * screen and process death. Uses FileStatus.QUEUED / UPLOADING / FAILED.
 */
@Entity(tableName = "pending_uploads", indices = [Index(value = ["uri"], unique = true)])
data class PendingUpload(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "uri") val uri: String,
    @ColumnInfo(name = "category") val category: FileCategory,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "size") val size: Long,
    @ColumnInfo(name = "status") val status: FileStatus = FileStatus.QUEUED,
    @ColumnInfo(name = "source") val source: String = SOURCE_MANUAL,
    @ColumnInfo(name = "error") val error: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Date = Date(),
    /** 1 = goes to the Private channel and is never recorded in the files table (see PrivateUploader). */
    @ColumnInfo(name = "private_target", defaultValue = "0") val privateTarget: Int = 0,
) {
    companion object {
        const val SOURCE_MANUAL = "manual"
        const val SOURCE_BACKUP = "backup"
        const val SOURCE_FOLDER = "folder"

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_UPLOADING = "UPLOADING"
        const val STATUS_FAILED = "FAILED"
    }
}

@Dao
interface PendingUploadDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(item: PendingUpload): Long

    @Query(
        "UPDATE pending_uploads SET status = '${PendingUpload.STATUS_QUEUED}', error = NULL, " +
            "category = :category, display_name = :displayName, size = :size, source = :source " +
            "WHERE uri = :uri AND status = '${PendingUpload.STATUS_FAILED}'",
    )
    suspend fun requeueIfFailed(
        uri: String,
        category: FileCategory,
        displayName: String,
        size: Long,
        source: String,
    ): Int

    @Query("SELECT id FROM pending_uploads WHERE uri = :uri LIMIT 1")
    suspend fun idByUri(uri: String): Long?

    /** How many queue rows have [status] (STATUS_QUEUED / STATUS_UPLOADING / STATUS_FAILED); used by the home-screen widget. */
    @Query("SELECT COUNT(*) FROM pending_uploads WHERE status = :status")
    suspend fun countWithStatus(status: String): Int

    /**
     * Insert a new queued upload, or re-queue it only if the existing row for that URI is FAILED.
     * Never overwrites or resets an in-flight (UPLOADING) or already-QUEUED row.
     */
    @Transaction
    suspend fun upsert(item: PendingUpload): Long {
        val inserted = insertIfAbsent(item)
        if (inserted != -1L) return inserted
        requeueIfFailed(item.uri, item.category, item.displayName, item.size, item.source)
        return idByUri(item.uri) ?: -1L
    }

    @Query("SELECT * FROM pending_uploads WHERE status = '${PendingUpload.STATUS_QUEUED}' ORDER BY created_at ASC, id ASC LIMIT 1")
    suspend fun nextQueued(): PendingUpload?

    /** Atomically transition [id] from QUEUED -> UPLOADING; returns 1 if claimed, 0 if already claimed/gone. */
    @Query("UPDATE pending_uploads SET status = '${PendingUpload.STATUS_UPLOADING}' WHERE id = :id AND status = '${PendingUpload.STATUS_QUEUED}'")
    suspend fun claim(id: Long): Int

    @Query("SELECT * FROM pending_uploads WHERE id = :id LIMIT 1")
    suspend fun byId(id: Long): PendingUpload?

    @Query("UPDATE pending_uploads SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: Long, status: FileStatus, error: String?)

    @Query("UPDATE pending_uploads SET status = '${PendingUpload.STATUS_QUEUED}' WHERE status = '${PendingUpload.STATUS_UPLOADING}'")
    suspend fun requeueInterrupted()

    @Query("UPDATE pending_uploads SET status = '${PendingUpload.STATUS_QUEUED}', error = NULL WHERE status = '${PendingUpload.STATUS_FAILED}'")
    suspend fun retryFailed(): Int

    @Query("SELECT * FROM pending_uploads WHERE status = '${PendingUpload.STATUS_FAILED}'")
    suspend fun failed(): List<PendingUpload>

    @Query("DELETE FROM pending_uploads WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM pending_uploads WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM pending_uploads WHERE status = '${PendingUpload.STATUS_FAILED}'")
    suspend fun deleteFailed()

    @Query("DELETE FROM pending_uploads")
    suspend fun deleteAll()

    @Query("SELECT * FROM pending_uploads WHERE status IN ('${PendingUpload.STATUS_QUEUED}', '${PendingUpload.STATUS_UPLOADING}')")
    suspend fun active(): List<PendingUpload>

    /** Waiting and running files, oldest first, for the upload queue sheet. */
    @Query("SELECT * FROM pending_uploads WHERE status IN ('${PendingUpload.STATUS_QUEUED}', '${PendingUpload.STATUS_UPLOADING}') ORDER BY created_at ASC, id ASC")
    fun observeActive(): Flow<List<PendingUpload>>

    @Query("SELECT * FROM pending_uploads WHERE status = '${PendingUpload.STATUS_FAILED}' ORDER BY created_at ASC, id ASC")
    fun observeFailed(): Flow<List<PendingUpload>>

    @Query("SELECT count(*) FROM pending_uploads WHERE id = :id")
    suspend fun count(id: Long): Int

    /** Backup files still waiting or running (used to know when "back up existing" is really finished). */
    @Query("SELECT count(*) FROM pending_uploads WHERE source = '${PendingUpload.SOURCE_BACKUP}' AND status IN ('${PendingUpload.STATUS_QUEUED}', '${PendingUpload.STATUS_UPLOADING}')")
    suspend fun activeBackupCount(): Int

    /** Backup files that have not started yet (running ones are left to finish). */
    @Query("SELECT * FROM pending_uploads WHERE source = '${PendingUpload.SOURCE_BACKUP}' AND status = '${PendingUpload.STATUS_QUEUED}'")
    suspend fun queuedBackup(): List<PendingUpload>

    @Query("SELECT count(*) FROM pending_uploads WHERE status = '${PendingUpload.STATUS_FAILED}'")
    fun failedCount(): Flow<Int>

    @Query("SELECT count(*) FROM pending_uploads WHERE status IN ('${PendingUpload.STATUS_QUEUED}', '${PendingUpload.STATUS_UPLOADING}')")
    fun activeCount(): Flow<Int>
}
