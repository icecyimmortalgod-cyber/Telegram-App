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
}
