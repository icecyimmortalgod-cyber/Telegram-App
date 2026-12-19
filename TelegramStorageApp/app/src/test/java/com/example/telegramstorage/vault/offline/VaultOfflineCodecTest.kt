package com.example.telegramstorage.vault.offline

import com.example.telegramstorage.data.FileCategory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class VaultOfflineCodecTest {
    private val record = VaultOfflineCodec.Record(
        id = "entry-1", displayName = "holiday.mp4", mimeType = "video/mp4", category = FileCategory.VIDEOS,
        plainSize = 1234L, createdAt = 99L, wrappedFileKey = byteArrayOf(1, 2, 3, 4),
    )

    @Test fun recordRoundTrips() {
        val back = VaultOfflineCodec.decodeRecord(VaultOfflineCodec.encodeRecord(record))
        assertEquals(record.id, back.id)
        assertEquals(record.displayName, back.displayName)
        assertEquals(record.mimeType, back.mimeType)
        assertEquals(record.category, back.category)
        assertEquals(record.plainSize, back.plainSize)
        assertEquals(record.createdAt, back.createdAt)
        assertArrayEquals(record.wrappedFileKey, back.wrappedFileKey)
    }

    @Test fun missingMimeTypeStaysNull() {
        val back = VaultOfflineCodec.decodeRecord(VaultOfflineCodec.encodeRecord(
            VaultOfflineCodec.Record("e", "n", null, FileCategory.VIDEOS, 1L, 2L, byteArrayOf(9)),
        ))
        assertNull(back.mimeType)
    }

    @Test fun headerRoundTripsAndLeavesStreamAtCiphertext() {
        val sealed = ByteArray(40) { it.toByte() }
        val out = ByteArrayOutputStream()
        VaultOfflineCodec.writeHeader(out, sealed, 5L)
        out.write(byteArrayOf(7, 7, 7, 7, 7))
        val input = ByteArrayInputStream(out.toByteArray())
        val header = VaultOfflineCodec.readHeader(input)
        assertArrayEquals(sealed, header.sealedRecord)
        assertEquals(5L, header.cipherLength)
        assertArrayEquals(byteArrayOf(7, 7, 7, 7, 7), input.readBytes())
    }

    @Test fun wrongMagicIsRejected() {
        assertThrows(IOException::class.java) { VaultOfflineCodec.readHeader(ByteArrayInputStream("NOPE-not-a-vd-file".toByteArray())) }
    }

    @Test fun truncatedHeaderIsRejected() {
        val out = ByteArrayOutputStream()
        VaultOfflineCodec.writeHeader(out, ByteArray(40), 5L)
        val cut = out.toByteArray().copyOf(20)
        assertThrows(IOException::class.java) { VaultOfflineCodec.readHeader(ByteArrayInputStream(cut)) }
    }

    @Test fun unknownCategoryIsRejected() {
        val bytes = VaultOfflineCodec.encodeRecord(record)
        val text = String(bytes, Charsets.ISO_8859_1).replace("VIDEOS", "VIDEOX")
        assertThrows(IOException::class.java) { VaultOfflineCodec.decodeRecord(text.toByteArray(Charsets.ISO_8859_1)) }
    }

    private val digest = ByteArray(VaultOfflineCodec.DIGEST_LENGTH) { it.toByte() }

    @Test fun integrityTagRoundTrips() {
        val withTag = VaultOfflineCodec.Record("e", "n", null, FileCategory.VIDEOS, 1L, 2L, byteArrayOf(9), digest)
        val back = VaultOfflineCodec.decodeRecord(VaultOfflineCodec.encodeRecord(withTag))
        assertArrayEquals(digest, back.cipherSha256)
        assertArrayEquals(byteArrayOf(9), back.wrappedFileKey)
    }

    @Test fun versionOneRecordWithoutTagStillReads() {
        assertNull(VaultOfflineCodec.decodeRecord(VaultOfflineCodec.encodeRecord(record)).cipherSha256)
    }

    @Test fun recordWithAPartialTagIsRejected() {
        val withTag = VaultOfflineCodec.encodeRecord(
            VaultOfflineCodec.Record("e", "n", null, FileCategory.VIDEOS, 1L, 2L, byteArrayOf(9), digest),
        )
        assertThrows(IOException::class.java) { VaultOfflineCodec.decodeRecord(withTag.copyOf(withTag.size - 5)) }
    }

    @Test fun wrongSizedTagIsNotWritten() {
        assertThrows(IllegalArgumentException::class.java) {
            VaultOfflineCodec.encodeRecord(VaultOfflineCodec.Record("e", "n", null, FileCategory.VIDEOS, 1L, 2L, byteArrayOf(9), ByteArray(5)))
        }
    }

    @Test fun newerVersionIsRejectedAndOlderStillOpens() {
        fun fileWithVersion(v: Int): ByteArray {
            val out = ByteArrayOutputStream()
            VaultOfflineCodec.writeHeader(out, ByteArray(40), 5L)
            return out.toByteArray().also { it[4] = v.toByte() }
        }
        assertThrows(IOException::class.java) { VaultOfflineCodec.readHeader(ByteArrayInputStream(fileWithVersion(VaultOfflineCodec.VERSION + 1))) }
        assertThrows(IOException::class.java) { VaultOfflineCodec.readHeader(ByteArrayInputStream(fileWithVersion(0))) }
        assertEquals(5L, VaultOfflineCodec.readHeader(ByteArrayInputStream(fileWithVersion(1))).cipherLength)
    }

    @Test fun fullFileRoundTripsHeaderRecordAndCiphertext() {
        val cipher = ByteArray(300) { (it * 7).toByte() }
        val sealed = VaultOfflineCodec.encodeRecord(
            VaultOfflineCodec.Record("e", "n.mp4", "video/mp4", FileCategory.VIDEOS, 3L, 4L, byteArrayOf(1, 2), java.security.MessageDigest.getInstance("SHA-256").digest(cipher)),
        )
        val out = ByteArrayOutputStream()
        VaultOfflineCodec.writeHeader(out, sealed, cipher.size.toLong())
        out.write(cipher)
        val input = ByteArrayInputStream(out.toByteArray())
        val header = VaultOfflineCodec.readHeader(input)
        val rec = VaultOfflineCodec.decodeRecord(header.sealedRecord)
        val body = input.readBytes()
        assertEquals(header.cipherLength, body.size.toLong())
        assertArrayEquals(java.security.MessageDigest.getInstance("SHA-256").digest(body), rec.cipherSha256)
        // One flipped byte in the ciphertext no longer matches the tag.
        body[10] = (body[10].toInt() xor 1).toByte()
        org.junit.Assert.assertFalse(java.security.MessageDigest.isEqual(rec.cipherSha256, java.security.MessageDigest.getInstance("SHA-256").digest(body)))
    }
}
