package com.example.telegramstorage.vault.panic

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Pure-JVM core of the temp-file store (no android.* types, unit-tested).
 *
 * Owns one directory. [wipeAll] overwrites every file in it with zeros, flushes, then deletes it.
 * Symbolic links are deleted without being followed, so a link can never make us overwrite a file
 * outside [dir].
 */
class SecureTempDir(private val dir: File) {

    /** What one [wipeAll] pass did. [failed] counts entries that still exist afterwards. */
    class Report(val wiped: Int, val failed: Int)

    private val lock = Any()

    fun newFile(prefix: String): File = synchronized(lock) {
        require(prefix.length >= MIN_PREFIX) { "prefix must be at least $MIN_PREFIX characters" }
        // A prefix must never move the file out of [dir].
        val safe = prefix.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }.joinToString("")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create temp dir")
        File.createTempFile(safe, ".tmp", dir)
    }

    fun wipeAll(): Report = synchronized(lock) {
        var wiped = 0
        var failed = 0
        val children = dir.listFiles() ?: return Report(0, 0)
        for (child in children) {
            val (w, f) = wipeEntry(child)
            wiped += w
            failed += f
        }
        Report(wiped, failed)
    }

    private fun wipeEntry(entry: File): Pair<Int, Int> {
        if (isSymlink(entry)) {
            return if (entry.delete()) 1 to 0 else 0 to 1
        }
        if (entry.isDirectory) {
            var w = 0
            var f = 0
            for (child in entry.listFiles().orEmpty()) {
                val (cw, cf) = wipeEntry(child)
                w += cw
                f += cf
            }
            return if (entry.delete() || !entry.exists()) Pair(w + 1, f) else Pair(w, f + 1)
        }
        return if (overwriteAndDelete(entry)) 1 to 0 else 0 to 1
    }

    /** Overwrites with zeros via Rust `nativeSecureWipeFile`, then deletes. True if the file is gone afterwards. */
    private fun overwriteAndDelete(file: File): Boolean {
        if (com.example.telegramstorage.vault.nativecore.NativeVaultCore.isAvailable) {
            val wiped = runCatching {
                com.example.telegramstorage.vault.nativecore.NativeVaultCore.nativeSecureWipeFile(file.absolutePath)
            }.getOrDefault(false)
            if (wiped && !file.exists()) return true
        }
        try {
            overwriteWithZeros(file)
        } catch (_: Exception) {
            // Still try to delete below.
        }
        if (file.delete()) return true
        return !file.exists()
    }

    private fun overwriteWithZeros(file: File) {
        val length = file.length()
        if (length <= 0L) return
        RandomAccessFile(file, "rw").use { raf ->
            val zeros = ByteArray(CHUNK)
            var left = length
            raf.seek(0)
            while (left > 0) {
                val n = if (left > CHUNK) CHUNK else left.toInt()
                raf.write(zeros, 0, n)
                left -= n
            }
            raf.fd.sync()
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val parent = file.parentFile ?: return false
            file.canonicalFile != File(parent.canonicalFile, file.name)
        } catch (_: IOException) {
            true // cannot tell: treat as a link and never write through it
        }
    }

    companion object {
        const val MIN_PREFIX = 3
        private const val CHUNK = 64 * 1024
    }
}
