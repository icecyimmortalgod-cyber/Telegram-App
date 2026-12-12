package com.example.telegramstorage.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SqlCipherSupportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val header = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)

    @Test
    fun plaintextSqliteFileIsDetected() {
        val f = tmp.newFile("plain.db").apply { writeBytes(header + ByteArray(100)) }
        assertTrue(SqlCipherSupport.isPlaintextSqlite(f))
    }

    @Test
    fun randomLookingBytesAreNotPlaintext() {
        val f = tmp.newFile("enc.db").apply { writeBytes(ByteArray(4096) { (it * 31 + 7).toByte() }) }
        assertFalse(SqlCipherSupport.isPlaintextSqlite(f))
    }

    @Test
    fun missingOrTinyFilesAreNotPlaintext() {
        assertFalse(SqlCipherSupport.isPlaintextSqlite(tmp.root.resolve("missing.db")))
        assertFalse(SqlCipherSupport.isPlaintextSqlite(tmp.newFile("empty.db")))
    }

    @Test
    fun rawKeyPassphraseIsHexWrappedInXQuotes() {
        val key = ByteArray(32) { it.toByte() }
        val expected = "x'" + (0 until 32).joinToString("") { "%02x".format(it) } + "'"
        assertEquals(expected, String(SqlCipherSupport.rawKeyPassphrase(key), Charsets.US_ASCII))
        assertEquals(67, SqlCipherSupport.rawKeyPassphrase(key).size)
    }

    @Test
    fun rawKeyPassphraseHandlesHighBytes() {
        val key = ByteArray(32) { 0xFF.toByte() }
        assertEquals("x'" + "ff".repeat(32) + "'", String(SqlCipherSupport.rawKeyPassphrase(key), Charsets.US_ASCII))
    }

    @Test
    fun rawKeyPassphraseRejectsWrongLength() {
        assertThrows(IllegalArgumentException::class.java) { SqlCipherSupport.rawKeyPassphrase(ByteArray(16)) }
    }

    @Test
    fun wipeDeletesTheDatabaseAndItsSidecars() {
        val db = tmp.newFile("telegram_storage.db").apply { writeBytes(header + ByteArray(20_000) { 9 }) }
        val wal = java.io.File(db.path + "-wal").apply { writeBytes(ByteArray(5000) { 7 }) }
        val shm = java.io.File(db.path + "-shm").apply { writeBytes(ByteArray(32768)) }
        SqlCipherSupport.wipe(db)
        assertFalse(db.exists())
        assertFalse(wal.exists())
        assertFalse(shm.exists())
    }

    @Test
    fun wipeOnMissingFileIsHarmless() {
        SqlCipherSupport.wipe(tmp.root.resolve("nothing.db"))
    }

    @Test
    fun databaseFilesListsSidecars() {
        val db = tmp.root.resolve("x.db")
        assertArrayEquals(
            arrayOf(db.path, db.path + "-wal", db.path + "-shm", db.path + "-journal"),
            SqlCipherSupport.databaseFiles(db).map { it.path }.toTypedArray(),
        )
    }

    @Test
    fun wipeDeletesReadOnlyFileWhenOverwriteCannotOpenRw() {
        val db = tmp.newFile("readonly.db").apply {
            writeBytes(header + ByteArray(256) { 5 })
            setReadOnly()
        }
        SqlCipherSupport.wipe(db)
        assertFalse(db.exists())
    }
}
