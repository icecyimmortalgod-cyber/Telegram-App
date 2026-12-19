package com.example.telegramstorage.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import java.util.Date

/**
 * Local Room database, encrypted at rest with SQLCipher. The single instance is provided by Hilt
 * (`AppModule.provideDatabase` -> `EncryptedDatabase.open`), which also moves an old plaintext
 * `telegram_storage.db` over on first run. Never build a second Room database anywhere else (the
 * security preflight checks this); do not build another instance, two instances of the same file would not share invalidation.
 *
 * ## Migrations
 * Every schema bump needs: a new `MIGRATION_x_y` here, an entry in [ALL_MIGRATIONS], a bump of
 * [VERSION], and the new `app/schemas/.../<version>.json` that the build exports (commit it).
 * `AppDatabaseMigrationsTest` (plain JVM) fails if a version has no migration, and
 * `AppDatabaseMigrationTest` (instrumented) upgrades a real database from every old version.
 *
 * `AppModule` also calls `fallbackToDestructiveMigration()` on purpose: the Telegram channels are the source of
 * truth, so if a migration is ever missing it is acceptable to wipe the table and re-import
 * (pull-to-refresh rebuilds the file list, see `TelegramRepository.importNew`).
 *
 * What a wipe does NOT bring back, because it only ever lived in this table:
 *  - `pending_uploads`: queued/failed uploads that had not been sent yet;
 *  - `local_path` / downloaded status (the saved copies stay in Downloads, the app just forgets them);
 *  - `content_hash`: comes back on the next refresh for every file whose Telegram caption has a
 *    "SHA-256: ..." line (written by uploads since cross-device duplicate detection was added).
 *    Older files have no such line, so re-picking one of those uploads it a second time.
 */
@Database(entities = [TelegramFile::class, PendingUpload::class, PrivateSentEntry::class, PrivateIndexEntry::class], version = AppDatabase.VERSION, exportSchema = true)
@TypeConverters(FileCategoryTypeConverter::class, FileStatusTypeConverter::class, DateTypeConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun telegramFileDao(): TelegramFileDao
    abstract fun pendingUploadDao(): PendingUploadDao
    abstract fun privateSentLedgerDao(): PrivateSentLedgerDao
    abstract fun privateIndexDao(): PrivateIndexDao

    companion object {
        /** Current schema version. Keep in step with [ALL_MIGRATIONS]. */
        const val VERSION = 10

        /** v2: preview thumbnails. Keeps existing rows. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN thumb_file_id TEXT")
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN mini_thumb TEXT")
            }
        }

        /** v3: date the photo/video was taken. Keeps existing rows (they fall back to the upload date). */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN taken_at INTEGER")
            }
        }

        /** v4: duplicate detection (content hash + unique index) and the persisted upload queue. */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN content_hash TEXT")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_telegram_files_content_hash ON telegram_files (content_hash)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_uploads (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "uri TEXT NOT NULL, category TEXT NOT NULL, display_name TEXT NOT NULL, " +
                        "size INTEGER NOT NULL, status TEXT NOT NULL, source TEXT NOT NULL, " +
                        "error TEXT, created_at INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_uploads_uri ON pending_uploads (uri)")
            }
        }

        /** v5: dust (last opened in the app) and "keep forever". Keeps existing rows. */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN last_opened_at INTEGER")
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN keep_forever INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v6: enforce unique (channel_id, message_id) and index file_id for fast lookups. */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                // Remove any historical duplicate rows for the same (channel_id, message_id), keeping
                // the row with the lowest id.
                db.execSQL(
                    "DELETE FROM telegram_files WHERE id NOT IN (" +
                        "SELECT MIN(id) FROM telegram_files GROUP BY channel_id, message_id" +
                        ")",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_telegram_files_channel_id_message_id " +
                        "ON telegram_files (channel_id, message_id)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_telegram_files_file_id ON telegram_files (file_id)",
                )
            }
        }

        /** v7: words found inside photos (on-device text recognition), searchable. Keeps existing rows (not scanned yet). */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN ocr_text TEXT")
            }
        }

        /** v8: where a file came from ("Camera", "Snapchat"...). Keeps existing rows (unknown source). */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE telegram_files ADD COLUMN source_tag TEXT")
            }
        }

        /** v9: Private channel uploads: a private flag on queued uploads and the hash-only sent ledger. Keeps existing rows. */
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_uploads ADD COLUMN private_target INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS private_sent_ledger (" +
                        "identity_hash TEXT NOT NULL, sent_at INTEGER NOT NULL, PRIMARY KEY(identity_hash))",
                )
            }
        }

        /** v10: searchable index of Private channel uploads (codes, score, duration). Keeps existing rows. */
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `private_index` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `message_id` INTEGER NOT NULL, " +
                        "`chat_id` INTEGER NOT NULL, `labels` TEXT NOT NULL, `score` REAL NOT NULL, " +
                        "`duration_ms` INTEGER NOT NULL, `indexed_at` INTEGER NOT NULL, `thumb_path` TEXT, `scanner_version` INTEGER NOT NULL DEFAULT 0)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_private_index_labels` ON `private_index` (`labels`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_private_index_indexed_at` ON `private_index` (`indexed_at`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_private_index_chat_id_message_id` ON `private_index` (`chat_id`, `message_id`)")
            }
        }

        /** Every migration, oldest first. `AppModule` registers exactly this list. */
        val ALL_MIGRATIONS: Array<androidx.room.migration.Migration> =
            arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
    }
}

/** Converts FileCategory <-> String for Room storage. */
object FileCategoryTypeConverter {
    @JvmStatic
    @androidx.room.TypeConverter
    fun toDb(category: FileCategory?): String? = category?.name

    @JvmStatic
    @androidx.room.TypeConverter
    fun fromDb(value: String?): FileCategory? =
        value?.let { runCatching { FileCategory.valueOf(it) }.getOrDefault(FileCategory.OTHER) }
}

/** Converts FileStatus <-> String for Room storage. */
object FileStatusTypeConverter {
    @JvmStatic
    @androidx.room.TypeConverter
    fun toDb(status: FileStatus?): String? = status?.name

    @JvmStatic
    @androidx.room.TypeConverter
    fun fromDb(value: String?): FileStatus? =
        value?.let { runCatching { FileStatus.valueOf(it) }.getOrDefault(FileStatus.UPLOADED) }
}

/** Converts java.util.Date <-> Long (epoch millis) for Room storage. */
object DateTypeConverter {
    @JvmStatic
    @androidx.room.TypeConverter
    fun toDb(date: Date?): Long? = date?.time

    @JvmStatic
    @androidx.room.TypeConverter
    fun fromDb(value: Long?): Date? = value?.let { Date(it) }
}
