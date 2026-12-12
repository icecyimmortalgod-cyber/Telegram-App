package com.example.telegramstorage.vault.keys

import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Where the encoded [VaultKeyHeader] lives. An interface so the logic can be tested on the JVM. */
internal interface HeaderStore {
    fun exists(): Boolean

    /** Throws [IOException] if the data cannot be read. */
    fun load(): ByteArray

    /** Must be atomic: after a crash the old or the new bytes are there, never a mix. */
    fun save(bytes: ByteArray)

    fun delete()
}

/**
 * One small file. Callers pass a path under `noBackupFilesDir`: the header is only useful together
 * with the Keystore keys, which do not travel in a backup, so it must not either.
 * Contents are not secret (salts and wrapped keys), so a plain file is fine.
 */
internal class FileHeaderStore(private val file: File) : HeaderStore {
    private val tmp: File get() = File(file.parentFile, file.name + ".tmp")

    override fun exists(): Boolean = file.exists()

    override fun load(): ByteArray = file.readBytes()

    override fun save(bytes: ByteArray) {
        val parent = file.parentFile
        parent?.mkdirs()
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw IOException("Could not replace the vault header")
            if (parent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
                }
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    override fun delete() {
        tmp.delete()
        file.delete()
    }
}
