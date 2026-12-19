package com.example.telegramstorage.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(
    tableName = "private_index",
    indices = [
        Index(value = ["labels"]),
        Index(value = ["indexed_at"]),
        Index(value = ["chat_id", "message_id"], unique = true),
    ],
)
data class PrivateIndexEntry(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "message_id") val messageId: Long,
    @ColumnInfo(name = "chat_id") val chatId: Long,
    @ColumnInfo(name = "labels") val labels: String,
    @ColumnInfo(name = "score") val score: Float,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "indexed_at") val indexedAt: Long,
    @ColumnInfo(name = "thumb_path") val thumbPath: String?,
    @ColumnInfo(name = "scanner_version", defaultValue = "0") val scannerVersion: Int = 0,
)

@Dao
abstract class PrivateIndexDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(entry: PrivateIndexEntry): Long

    @Query("DELETE FROM private_index WHERE chat_id = :chatId AND message_id = :messageId")
    abstract suspend fun deleteByMessage(chatId: Long, messageId: Long): Int

    @Query("SELECT * FROM private_index ORDER BY indexed_at DESC")
    abstract suspend fun all(): List<PrivateIndexEntry>

    @Query("SELECT COUNT(*) FROM private_index")
    abstract suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM private_index WHERE chat_id = :chatId AND message_id = :messageId")
    abstract suspend fun countByMessage(chatId: Long, messageId: Long): Int

    @Query("SELECT * FROM private_index WHERE instr(' ' || labels || ' ', ' ' || :code || ' ') > 0")
    protected abstract suspend fun byCode(code: String): List<PrivateIndexEntry>

    @Query("DELETE FROM private_index")
    abstract suspend fun clear()

    suspend fun search(codes: List<String>): List<PrivateIndexEntry> =
        codes.distinct().flatMap { byCode(it) }.distinctBy { it.id }
}
