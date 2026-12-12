package com.example.telegramstorage.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.telegramstorage.api.KeyLostException
import com.example.telegramstorage.api.RoomDatabaseKeyStore
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Opens the Room metadata database encrypted with SQLCipher, and on first run moves an existing
 * plaintext `telegram_storage.db` into it.
 *
 * ## Files
 *  - [LEGACY_NAME]: the old plaintext database (platform SQLite). Wiped after a verified migration.
 *  - [NAME]: the SQLCipher database. The 256-bit key is random, wrapped by the Android Keystore
 *    ([RoomDatabaseKeyStore]), and never leaves the device.
 *
 * ## Migration (runs once, only if a plaintext legacy file exists)
 *  1. Open the legacy file with Room so the normal migrations bring it to [AppDatabase.VERSION].
 *  2. Create the encrypted database at the same version (Room builds the schema).
 *  3. Copy every table row by row inside one transaction.
 *  4. Verify: row counts match, SQLite integrity check passes, and the new file does NOT start
 *     with the plaintext SQLite header.
 *  5. Record completion, then overwrite and delete the plaintext file and its -wal/-shm/-journal.
 *
 * Crash safety: until step 5 records completion, the plaintext file is untouched and a half-written
 * encrypted file is discarded on the next start, so the migration simply runs again.
 *
 * Failure policy: the Telegram channels are the source of truth (see [AppDatabase]), so if the
 * migration cannot complete the plaintext file is still wiped and the app starts with an empty
 * encrypted database that refills on pull-to-refresh. Leaving readable metadata behind would defeat
 * the point of the change. Lost for good in that case: queued uploads, download paths and the
 * duplicate-detection hashes listed on [AppDatabase].
 *
 * Do NOT put sensitive values in log messages here; only exception class names are logged.
 */
object EncryptedDatabase {
    const val LEGACY_NAME = "telegram_storage.db"
    const val NAME = "telegram_storage_enc.db"

    private const val TAG = "EncryptedDatabase"
    private const val STATE_PREFS = "room_db_encryption"
    private const val KEY_MIGRATED = "migrated"
    private const val KEY_MIGRATION_ATTEMPTS = "migration_attempts"
    private const val MAX_TRANSIENT_MIGRATION_ATTEMPTS = 3

    @Volatile private var libraryLoaded = false

    /** Build the app's single [AppDatabase]. Called once by Hilt (`AppModule.provideDatabase`). */
    @Synchronized
    fun open(context: Context): AppDatabase {
        val app = context.applicationContext
        loadNativeLibrary()
        val keys = RoomDatabaseKeyStore(app)
        val target = app.getDatabasePath(NAME)
        val legacy = app.getDatabasePath(LEGACY_NAME)
        val state = app.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

        val migrated = state.getBoolean(KEY_MIGRATED, false)
        val legacyPlaintext = SqlCipherSupport.isPlaintextSqlite(legacy)

        if (legacyPlaintext && !migrated) {
            // A half-finished earlier attempt must not be mistaken for a good database.
            SqlCipherSupport.wipe(target)
            val key = safeFreshKey(keys)
            var wipeLegacy = true
            try {
                migrateLegacy(app, legacy, target, key)
                state.edit().putBoolean(KEY_MIGRATED, true).remove(KEY_MIGRATION_ATTEMPTS).commit()
            } catch (e: Exception) {
                val transient = e is java.io.IOException || e is android.database.sqlite.SQLiteFullException
                val attempts = state.getInt(KEY_MIGRATION_ATTEMPTS, 0) + 1
                if (transient && attempts < MAX_TRANSIENT_MIGRATION_ATTEMPTS) {
                    Log.e(TAG, "Transient database encryption error (${e.javaClass.simpleName}); will retry next start")
                    SqlCipherSupport.wipe(target)
                    state.edit().putInt(KEY_MIGRATION_ATTEMPTS, attempts).commit()
                    wipeLegacy = false
                } else {
                    Log.e(TAG, "Metadata database encryption failed (${e.javaClass.simpleName}); starting empty")
                    SqlCipherSupport.wipe(target)
                    state.edit().putBoolean(KEY_MIGRATED, true).remove(KEY_MIGRATION_ATTEMPTS).commit()
                }
            }
            if (wipeLegacy) SqlCipherSupport.wipe(legacy)
            return buildAndVerifyEncrypted(app, keys, target, key)
        }

        // Normal start (or leftover plaintext after a crash between "migrated" and the wipe).
        if (SqlCipherSupport.databaseFiles(legacy).any { it.exists() }) {
            SqlCipherSupport.wipe(legacy)
        }
        if (!migrated) state.edit().putBoolean(KEY_MIGRATED, true).commit()

        val key = existingOrNewKey(keys, target)
        return buildAndVerifyEncrypted(app, keys, target, key)
    }

    // ---- keys ----------------------------------------------------------------------------

    private fun freshKey(keys: RoomDatabaseKeyStore): ByteArray {
        keys.clear()
        return keys.generate().also { keys.save(it) }
    }

    private fun safeFreshKey(keys: RoomDatabaseKeyStore): ByteArray = try {
        freshKey(keys)
    } catch (e: Exception) {
        Log.e(TAG, "Keystore save failed (${e.javaClass.simpleName}); retrying fresh key")
        keys.clear()
        keys.generate().also {
            try {
                keys.save(it)
            } catch (inner: Exception) {
                Log.e(TAG, "Keystore retry failed (${inner.javaClass.simpleName}); using ephemeral key")
            }
        }
    }

    /**
     * The saved key, or a new one if there is none or it can't be read back (Keystore wiped or
     * threw a transient/permanent crypto error). In that case an existing encrypted file is
     * unreadable, so it is discarded and rebuilt from the channels.
     */
    private fun existingOrNewKey(keys: RoomDatabaseKeyStore, target: java.io.File): ByteArray {
        val saved = try {
            keys.load()
        } catch (e: Exception) {
            Log.e(TAG, "Metadata database key unreadable (${e.javaClass.simpleName}); recreating the local database")
            null
        }
        if (saved != null) return saved
        SqlCipherSupport.wipe(target)
        return safeFreshKey(keys)
    }

    // ---- building --------------------------------------------------------------------------

    /**
     * Builds the encrypted Room DB and eagerly opens it so a corrupted file or key mismatch is
     * caught and recovered here instead of crashing on the first query.
     */
    private fun buildAndVerifyEncrypted(
        context: Context,
        keys: RoomDatabaseKeyStore,
        target: java.io.File,
        key: ByteArray,
    ): AppDatabase {
        val first = buildEncrypted(context, key)
        return try {
            first.openHelper.writableDatabase
            first
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted database failed to open (${e.javaClass.simpleName}); recreating empty database")
            try { first.close() } catch (_: Exception) {}
            SqlCipherSupport.wipe(target)
            val replacementKey = safeFreshKey(keys)
            buildEncrypted(context, replacementKey)
        }
    }

    private fun buildEncrypted(context: Context, key: ByteArray): AppDatabase {
        val factory = SupportOpenHelperFactory(SqlCipherSupport.rawKeyPassphrase(key))
        return Room.databaseBuilder(context, AppDatabase::class.java, NAME)
            .openHelperFactory(factory)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            // Same deliberate policy as before: the channels are the source of truth.
            .fallbackToDestructiveMigration()
            .build()
    }

    @Synchronized
    private fun loadNativeLibrary() {
        if (!libraryLoaded) {
            System.loadLibrary("sqlcipher")
            libraryLoaded = true
        }
    }

    // ---- migration -------------------------------------------------------------------------

    private fun migrateLegacy(context: Context, legacy: java.io.File, target: java.io.File, key: ByteArray) {
        // 1. Bring the plaintext file to the current schema with the normal Room migrations.
        val upgrade = Room.databaseBuilder(context, AppDatabase::class.java, LEGACY_NAME)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .fallbackToDestructiveMigration()
            .build()
        try {
            upgrade.openHelper.writableDatabase
        } finally {
            upgrade.close()
        }

        // 2. Create the encrypted database (Room writes the current schema).
        val encrypted = buildEncrypted(context, key)
        val source = SQLiteDatabase.openDatabase(legacy.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            val dest = encrypted.openHelper.writableDatabase

            // 3. Copy all tables in one transaction.
            val tables = userTables(source)
            val copied = HashMap<String, Long>()
            dest.beginTransaction()
            try {
                for (table in tables) copied[table] = copyTable(source, dest, table)
                dest.setTransactionSuccessful()
            } finally {
                dest.endTransaction()
            }

            // 4. Verify.
            for (table in tables) {
                val inDest = count(dest, table)
                check(inDest == copied.getValue(table) && inDest == countFramework(source, table)) {
                    "Row count mismatch after copy"
                }
            }
            dest.query("PRAGMA integrity_check").use { c ->
                check(c.moveToFirst() && c.getString(0) == "ok") { "Encrypted database failed integrity check" }
            }
        } finally {
            source.close()
            encrypted.close()
        }
        check(target.isFile && !SqlCipherSupport.isPlaintextSqlite(target)) {
            "Encrypted database file is missing or still plaintext"
        }
    }

    private fun userTables(db: SQLiteDatabase): List<String> {
        val result = ArrayList<String>()
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')",
            null,
        ).use { c -> while (c.moveToNext()) result.add(c.getString(0)) }
        return result
    }

    private fun quote(identifier: String) = "\"" + identifier.replace("\"", "\"\"") + "\""

    private fun copyTable(source: SQLiteDatabase, dest: SupportSQLiteDatabase, table: String): Long {
        var rows = 0L
        source.rawQuery("SELECT * FROM ${quote(table)}", null).use { c ->
            val names = c.columnNames
            val sql = "INSERT INTO ${quote(table)} (${names.joinToString(",") { quote(it) }}) " +
                "VALUES (${names.joinToString(",") { "?" }})"
            while (c.moveToNext()) {
                val args = arrayOfNulls<Any?>(names.size)
                for (i in names.indices) {
                    args[i] = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> c.getString(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> null
                    }
                }
                dest.execSQL(sql, args)
                rows++
            }
        }
        return rows
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Long =
        db.query("SELECT COUNT(*) FROM ${quote(table)}").use { c -> c.moveToFirst(); c.getLong(0) }

    private fun countFramework(db: SQLiteDatabase, table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM ${quote(table)}", null).use { c -> c.moveToFirst(); c.getLong(0) }
}
