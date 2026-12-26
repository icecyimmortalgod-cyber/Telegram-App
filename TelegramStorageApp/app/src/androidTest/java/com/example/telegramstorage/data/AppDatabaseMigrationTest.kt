package com.example.telegramstorage.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

/**
 * Upgrades a real SQLite file from each old schema to the current one with the app's own
 * migrations. Room validates the migrated tables against the current entities when it opens the
 * database (no destructive fallback here), so a migration that leaves the schema wrong makes
 * these tests throw "Migration didn't properly handle ...".
 *
 * The old databases are built from their original DDL by hand (there are no exported schema files
 * for versions 1-3). From version 4 on, use MigrationTestHelper with the schemas Room exports to
 * app/schemas/.
 *
 * Run with: ./gradlew connectedDebugAndroidTest (needs a device or emulator).
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-test.db"

    @Before
    @After
    fun deleteDatabase() {
        context.deleteDatabase(dbName)
    }

    // ---- old schemas -------------------------------------------------------

    private val v1Columns = "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, file_name TEXT NOT NULL, " +
        "file_size INTEGER NOT NULL, mime_type TEXT NOT NULL, category TEXT NOT NULL, " +
        "channel_id INTEGER NOT NULL, message_id INTEGER NOT NULL, file_id TEXT, local_path TEXT, " +
        "uploaded_at INTEGER NOT NULL, status TEXT NOT NULL"

    private fun telegramFilesDdl(version: Int): String {
        var columns = v1Columns
        if (version >= 2) columns += ", thumb_file_id TEXT, mini_thumb TEXT"
        if (version >= 3) columns += ", taken_at INTEGER"
        if (version >= 4) columns += ", content_hash TEXT"
        if (version >= 5) columns += ", last_opened_at INTEGER, keep_forever INTEGER NOT NULL DEFAULT 0"
        return "CREATE TABLE IF NOT EXISTS telegram_files ($columns)"
    }

    /** Creates the database file at [version] with one stored PDF row per id in [messageIds], then closes it. */
    private fun createOldDatabase(version: Int, vararg messageIds: Long) {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(telegramFilesDdl(version))
                        if (version >= 4) {
                            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_telegram_files_content_hash ON telegram_files (content_hash)")
                            db.execSQL(
                                "CREATE TABLE IF NOT EXISTS pending_uploads (" +
                                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                    "uri TEXT NOT NULL, category TEXT NOT NULL, display_name TEXT NOT NULL, " +
                                    "size INTEGER NOT NULL, status TEXT NOT NULL, source TEXT NOT NULL, " +
                                    "error TEXT, created_at INTEGER NOT NULL)",
                            )
                            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_uploads_uri ON pending_uploads (uri)")
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        for (messageId in messageIds) {
            db.execSQL(
                "INSERT INTO telegram_files (file_name, file_size, mime_type, category, channel_id, message_id, " +
                    "file_id, local_path, uploaded_at, status) VALUES " +
                    "('old-$messageId.pdf', 1234, 'application/pdf', 'PDFS', 42, $messageId, 'remote-$messageId', " +
                    "NULL, 1700000000000, 'UPLOADED')",
            )
        }
        helper.close()
    }

    private fun openCurrent(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .build() // deliberately no destructive fallback: a broken migration must fail the test

    // ---- tests -------------------------------------------------------------

    @Test
    fun upgradeFromEveryOldVersionKeepsTheStoredFiles() = runBlocking {
        for (version in 1 until AppDatabase.VERSION) {
            context.deleteDatabase(dbName)
            createOldDatabase(version, 101L, 102L)

            val db = openCurrent()
            try {
                val files = db.telegramFileDao().filesInChannel(42L).sortedBy { it.messageId }
                assertEquals("rows kept when upgrading from v$version", listOf(101L, 102L), files.map { it.messageId })
                val first = files.first()
                assertEquals("old-101.pdf", first.fileName)
                assertEquals(FileCategory.PDFS, first.category)
                assertEquals("remote-101", first.fileId)
                assertEquals(Date(1_700_000_000_000L), first.uploadedAt)
                // Columns added by later versions start out empty.
                assertNull(first.thumbFileId)
                assertNull(first.takenAt)
                assertNull(first.contentHash)
            } finally {
                db.close()
            }
        }
    }

    @Test
    fun upgradedDatabaseHasTheDuplicateIndexAndTheUploadQueue() = runBlocking {
        createOldDatabase(1, 7L, 8L) // two rows with no hash: a unique index must still allow that

        val db = openCurrent()
        try {
            val dao = db.telegramFileDao()
            val template = TelegramFile(
                fileName = "a.pdf", fileSize = 1, mimeType = "application/pdf", category = FileCategory.PDFS,
                channelId = 42L, messageId = 900L, contentHash = "abc",
            )
            val inserted = dao.insertIfAbsent(template)
            assertNotEquals(-1L, inserted)
            // Same hash again is refused by the unique index created in the 3 -> 4 migration.
            assertEquals(-1L, dao.insertIfAbsent(template.copy(messageId = 901L)))

            val queue = db.pendingUploadDao()
            queue.upsert(PendingUpload(uri = "content://x/1", category = FileCategory.IMAGES, displayName = "1.jpg", size = 5))
            assertEquals("1.jpg", queue.nextQueued()?.displayName)
        } finally {
            db.close()
        }
    }

    @Test
    fun aDatabaseAlreadyAtTheCurrentVersionOpensWithoutMigrating() = runBlocking {
        // Create it fresh with Room, close, reopen: proves the current schema round-trips.
        openCurrent().apply {
            telegramFileDao().insert(
                TelegramFile(fileName = "n.pdf", fileSize = 1, mimeType = "application/pdf", category = FileCategory.PDFS, channelId = 1L, messageId = 1L),
            )
            close()
        }
        val db = openCurrent()
        try {
            assertEquals(1, db.telegramFileDao().countInChannel(1L))
        } finally {
            db.close()
        }
    }

    /** Queued uploads written by v8 (before the Private switch existed) must survive 8 -> 9 -> 10 as normal, non-private uploads. */
    @Test
    fun aQueuedUploadFromV8SurvivesAndStaysNonPrivate() = runBlocking {
        createOldDatabase(8, 101L)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper.writableDatabase.execSQL(
            "INSERT INTO pending_uploads (uri, category, display_name, size, status, source, error, created_at) " +
                "VALUES ('content://x/old', 'IMAGES', 'old.jpg', 7, 'QUEUED', 'MANUAL', NULL, 1700000000000)",
        )
        helper.close()

        val db = openCurrent()
        try {
            val queued = db.pendingUploadDao().nextQueued()
            assertEquals("old.jpg", queued?.displayName)
            assertEquals(0, queued?.privateTarget)
        } finally {
            db.close()
        }
    }

    /** The Private index created by 9 -> 10 must accept rows, refuse a duplicate message, and be searchable by label. */
    @Test
    fun thePrivateIndexAndLedgerWorkAfterUpgradingFromV8() = runBlocking {
        createOldDatabase(8, 101L)
        val db = openCurrent()
        try {
            val index = db.privateIndexDao()
            val entry = PrivateIndexEntry(messageId = 5L, chatId = -100L, labels = "size:large anatomy:tits", score = 0.8f, durationMs = 0L, indexedAt = 1L, thumbPath = null)
            assertNotEquals(-1L, index.insert(entry))
            assertEquals(-1L, index.insert(entry.copy(id = 0L))) // same chat + message: refused by the unique index
            assertEquals(1, index.search(listOf("anatomy:tits")).size)
            assertEquals(1, index.countByMessage(-100L, 5L))
            db.privateSentLedgerDao().insert(PrivateSentEntry("hash-1", 1L))
            assertEquals(1, db.privateSentLedgerDao().count("hash-1"))
        } finally {
            db.close()
        }
    }
}
