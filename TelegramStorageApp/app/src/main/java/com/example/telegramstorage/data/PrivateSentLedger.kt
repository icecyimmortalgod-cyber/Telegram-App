package com.example.telegramstorage.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.security.MessageDigest

/**
 * Hash-only record of what was already sent to the Private channel, so a re-queue or a repeated
 * backup scan does not upload the same video twice. Holds no name, no path and no thumbnail: just a
 * SHA-256 of the file's identity and the time it was sent. Deliberately NOT a files-table row, so no
 * screen can list it.
 */
@Entity(tableName = "private_sent_ledger")
data class PrivateSentEntry(
    @PrimaryKey @ColumnInfo(name = "identity_hash") val identityHash: String,
    @ColumnInfo(name = "sent_at") val sentAt: Long,
)

@Dao
interface PrivateSentLedgerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: PrivateSentEntry): Long

    @Query("SELECT COUNT(*) FROM private_sent_ledger WHERE identity_hash = :hash")
    suspend fun count(hash: String): Int

    /** Panic / reset: forget everything. */
    @Query("DELETE FROM private_sent_ledger")
    suspend fun clear()
}

/** Identity hash of a file: SHA-256 over "uri|size|modifiedMillis". Never logged. */
object PrivateIdentity {
    fun hash(uri: String, size: Long, modifiedMillis: Long): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("$uri|$size|$modifiedMillis".toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
