package com.example.telegramstorage.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.telegramstorage.api.RoomDatabaseKeyStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Moves a real plaintext `telegram_storage.db` into the SQLCipher database and checks the result.
 * Run with: ./gradlew connectedDebugAndroidTest (needs a device or emulator).
 *
 * Also run the same upgrade by hand once: install the previous release (plaintext database with
 * real data), update to this build, and confirm the file list is still there.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun reset() {
        context.deleteDatabase(EncryptedDatabase.LEGACY_NAME)
        context.deleteDatabase(EncryptedDatabase.NAME)
        context.getSharedPreferences("room_db_encryption", Context.MODE_PRIVATE).edit().clear().commit()
        RoomDatabaseKeyStore(context).clear()
    }

    /** A plaintext database at the current schema with 2 files and 1 queued upload, like an old install. */
    private fun createLegacyPlaintext() {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, EncryptedDatabase.LEGACY_NAME)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .build()
        val sql = db.openHelper.writableDatabase
        for (i in 1L..2L) {
            sql.execSQL(
                "INSERT INTO telegram_files (file_name, file_size, mime_type, category, channel_id, message_id, " +
                    "uploaded_at, status) VALUES (?, 1024, 'application/pdf', 'DOCUMENTS', 1, ?, 1700000000000, 'UPLOADED')",
                arrayOf<Any?>("secret-$i.pdf", i),
            )
        }
        sql.execSQL(
            "INSERT INTO pending_uploads (uri, category, display_name, size, status, source, created_at) " +
                "VALUES ('content://x/1', 'DOCUMENTS', 'queued.pdf', 10, 'QUEUED', 'manual', 1700000000000)",
        )
        db.close()
    }

    private fun count(db: AppDatabase, table: String): Long =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }

    @Test
    fun existingPlaintextDataIsMovedIntoTheEncryptedDatabase() {
        createLegacyPlaintext()
        val legacyFile = context.getDatabasePath(EncryptedDatabase.LEGACY_NAME)
        assertTrue(SqlCipherSupport.isPlaintextSqlite(legacyFile))

        val db = EncryptedDatabase.open(context)
        assertEquals(2L, count(db, "telegram_files"))
        assertEquals(1L, count(db, "pending_uploads"))
        db.close()

        val encFile = context.getDatabasePath(EncryptedDatabase.NAME)
        assertTrue(encFile.isFile)
        assertFalse("encrypted file must not start with the SQLite header", SqlCipherSupport.isPlaintextSqlite(encFile))
        assertFalse("plaintext file must be gone", legacyFile.exists())
        assertFalse(java.io.File(legacyFile.path + "-wal").exists())
    }

    @Test
    fun dataSurvivesReopeningTheEncryptedDatabase() {
        createLegacyPlaintext()
        EncryptedDatabase.open(context).close()

        val again = EncryptedDatabase.open(context)
        assertEquals(2L, count(again, "telegram_files"))
        again.close()
    }

    @Test
    fun freshInstallCreatesAnEmptyEncryptedDatabase() {
        val db = EncryptedDatabase.open(context)
        assertEquals(0L, count(db, "telegram_files"))
        db.close()
        assertFalse(SqlCipherSupport.isPlaintextSqlite(context.getDatabasePath(EncryptedDatabase.NAME)))
        assertFalse(context.getDatabasePath(EncryptedDatabase.LEGACY_NAME).exists())
    }
}
