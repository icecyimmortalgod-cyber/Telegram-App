package com.example.telegramstorage.vault.offline

import com.example.telegramstorage.data.FileCategory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Layout of a `.vd` (Vault data) file, one per Vault file, kept by the user outside Telegram:
 *
 *     "TGVD" | version (1 byte) | sealedLength (int) | sealed record | cipherLength (long) | ciphertext
 *
 * The sealed record is the entry's details (name, type, size, wrapped file key, ...) encrypted under the
 * Vault key, so the file name, type and size are not readable without the Vault key. The ciphertext is
 * the same encrypted blob that sits in the Vault channel. Nothing in a `.vd` is readable without the
 * passphrase and recovery code (or the existing key header from the offline recovery bundle).
 *
 * Version 2 adds an integrity tag: the sealed record also carries the SHA-256 of the ciphertext. The record is
 * authenticated by the Vault key, so swapping, truncating or editing the ciphertext inside a `.vd` is detected
 * before anything is uploaded. Version 1 files (no tag) are still read.
 * Pure Kotlin on purpose: no Android classes, so it is unit-testable.
 */
object VaultOfflineCodec {
    private val MAGIC = byteArrayOf('T'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), 'D'.code.toByte())
    const val VERSION: Int = 2
    private const val MIN_VERSION: Int = 1
    const val DIGEST_LENGTH = 32
    const val EXTENSION = "vd"

    /** Associated data for sealing the record, so a record can only be opened as a `.vd` record. */
    val RECORD_AAD: ByteArray = "tgvd-record-v1".toByteArray(Charsets.UTF_8)

    private const val MAX_FIELD = 1 shl 20
    private const val MAX_SEALED = 4 shl 20

    class Record(
        val id: String,
        val displayName: String,
        val mimeType: String?,
        val category: FileCategory,
        val plainSize: Long,
        val createdAt: Long,
        val wrappedFileKey: ByteArray,
        /** SHA-256 of the ciphertext (version 2). Null when read from a version 1 file. */
        val cipherSha256: ByteArray? = null,
    )

    fun encodeRecord(record: Record): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeString(record.id)
            out.writeString(record.displayName)
            out.writeBoolean(record.mimeType != null)
            record.mimeType?.let { out.writeString(it) }
            out.writeString(record.category.name)
            out.writeLong(record.plainSize)
            out.writeLong(record.createdAt)
            out.writeInt(record.wrappedFileKey.size)
            out.write(record.wrappedFileKey)
            record.cipherSha256?.let {
                require(it.size == DIGEST_LENGTH) { "Bad integrity tag" }
                out.write(it)
            }
        }
        return bytes.toByteArray()
    }

    fun decodeRecord(bytes: ByteArray): Record {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val id = input.readString()
            val name = input.readString()
            val mime = if (input.readBoolean()) input.readString() else null
            val category = runCatching { FileCategory.valueOf(input.readString()) }
                .getOrElse { throw IOException("Unknown file type in the offline file") }
            val size = input.readLong()
            val created = input.readLong()
            val keyLength = input.readInt()
            if (keyLength !in 1..MAX_FIELD) throw IOException("Invalid offline file")
            val key = ByteArray(keyLength).also { input.readFully(it) }
            if (id.isEmpty() || size < 0) throw IOException("Invalid offline file")
            // Version 1 records end here; version 2 records carry the 32-byte ciphertext digest.
            val digest = when (input.available()) {
                0 -> null
                DIGEST_LENGTH -> ByteArray(DIGEST_LENGTH).also { input.readFully(it) }
                else -> throw IOException("Invalid offline file")
            }
            return Record(id, name, mime, category, size, created, key, digest)
        }
    }

    /** Writes everything up to the ciphertext. The caller then writes exactly [cipherLength] bytes. */
    fun writeHeader(out: OutputStream, sealedRecord: ByteArray, cipherLength: Long) {
        require(cipherLength > 0) { "Empty ciphertext" }
        val data = DataOutputStream(out)
        data.write(MAGIC)
        data.writeByte(VERSION)
        data.writeInt(sealedRecord.size)
        data.write(sealedRecord)
        data.writeLong(cipherLength)
        data.flush()
    }

    class Header(val sealedRecord: ByteArray, val cipherLength: Long)

    /** Reads up to the ciphertext; the stream is then positioned at its first byte. */
    fun readHeader(input: InputStream): Header {
        val data = DataInputStream(input)
        val magic = ByteArray(4)
        try {
            data.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw IOException("This is not an offline Vault file")
            val version = data.readUnsignedByte()
            if (version > VERSION) throw IOException("This offline file is from a newer version of the app")
            if (version < MIN_VERSION) throw IOException("This is not an offline Vault file")
            val sealedLength = data.readInt()
            if (sealedLength !in 1..MAX_SEALED) throw IOException("Invalid offline file")
            val sealed = ByteArray(sealedLength).also { data.readFully(it) }
            val cipherLength = data.readLong()
            if (cipherLength <= 0) throw IOException("Invalid offline file")
            return Header(sealed, cipherLength)
        } catch (e: java.io.EOFException) {
            throw IOException("The offline file is incomplete", e)
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val b = value.toByteArray(Charsets.UTF_8)
        require(b.size <= MAX_FIELD)
        writeInt(b.size)
        write(b)
    }

    private fun DataInputStream.readString(): String {
        val n = readInt()
        if (n !in 0..MAX_FIELD) throw IOException("Invalid offline file")
        return ByteArray(n).also { readFully(it) }.toString(Charsets.UTF_8)
    }
}
