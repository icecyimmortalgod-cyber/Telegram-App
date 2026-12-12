package com.example.telegramstorage.data

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Pure helpers for the plaintext -> SQLCipher migration. No Android types, so they are unit tested
 * on the JVM (`SqlCipherSupportTest`).
 */
object SqlCipherSupport {

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)

    /**
     * True if [file] starts with the standard SQLite header, i.e. it is NOT encrypted. An encrypted
     * SQLCipher file starts with random-looking bytes, so this is the check that proves the
     * migration really produced ciphertext.
     */
    fun isPlaintextSqlite(file: File): Boolean {
        if (!file.isFile || file.length() < SQLITE_MAGIC.size) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        return header.contentEquals(SQLITE_MAGIC)
    }

    /**
     * SQLCipher "raw key" passphrase for a random 256-bit [key]: `x'<64 hex chars>'`.
     * SQLCipher then uses the bytes directly instead of running PBKDF2 on every open, which is
     * safe because the key is 32 random bytes, not a human-chosen password.
     */
    fun rawKeyPassphrase(key: ByteArray): ByteArray {
        require(key.size == 32) { "Database key must be 32 bytes" }
        val out = ByteArray(key.size * 2 + 3)
        out[0] = 'x'.code.toByte()
        out[1] = '\''.code.toByte()
        var pos = 2
        for (b in key) {
            out[pos++] = HEX[(b.toInt() shr 4) and 0xF].code.toByte()
            out[pos++] = HEX[b.toInt() and 0xF].code.toByte()
        }
        out[pos] = '\''.code.toByte()
        return out
    }

    /** The database file plus the sidecar files SQLite may have next to it. */
    fun databaseFiles(db: File): List<File> =
        listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))

    /**
     * Overwrite with zeros, flush, then delete. Best effort: flash storage and file-system
     * journaling can keep old blocks, so this lowers the exposure but is not a guarantee.
     */
    fun wipe(db: File) {
        for (f in databaseFiles(db)) {
            if (!f.exists()) continue
            try {
                if (f.isFile) {
                    RandomAccessFile(f, "rw").use { raf ->
                        val zeros = ByteArray(8192)
                        var left = raf.length()
                        raf.seek(0)
                        while (left > 0) {
                            val n = minOf(left, zeros.size.toLong()).toInt()
                            raf.write(zeros, 0, n)
                            left -= n
                        }
                        raf.fd.sync()
                    }
                }
            } catch (_: Exception) {
                // Fall through to delete; a failed overwrite must not leave the file behind.
            }
            f.delete()
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
