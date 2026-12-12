package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.vaultAad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Random

class VaultPaddingTest {
    private val crypto = RustVaultCrypto()

    @Test
    fun bucketSizesRoundUpMonotonically() {
        assertEquals(64L * 1024, VaultPadding.paddedTargetSize(0L))
        assertEquals(64L * 1024, VaultPadding.paddedTargetSize(1L))
        assertEquals(64L * 1024, VaultPadding.paddedTargetSize(64L * 1024))
        assertEquals(128L * 1024, VaultPadding.paddedTargetSize(64L * 1024 + 1))
        assertEquals(1024L * 1024, VaultPadding.paddedTargetSize(1024L * 1024))
        assertEquals(1024L * 1024 + 256L * 1024, VaultPadding.paddedTargetSize(1024L * 1024 + 1))
        assertEquals(17L * 1024 * 1024, VaultPadding.paddedTargetSize(16L * 1024 * 1024 + 1))
        assertEquals(68L * 1024 * 1024, VaultPadding.paddedTargetSize(64L * 1024 * 1024 + 1))
    }

    @Test
    fun padmeAppliesProportionalBucketingAbove256MiB() {
        val sizes = longArrayOf(
            256L * 1024 * 1024 + 1,
            300L * 1024 * 1024 + 123,
            512L * 1024 * 1024 + 7,
            1024L * 1024 * 1024 + 999,
        )
        var prev = 0L
        for (size in sizes) {
            val padded = VaultPadding.paddedTargetSize(size)
            assertTrue("padded >= plain for $size", padded >= size)
            assertTrue("monotonic for $size", padded >= prev)
            assertTrue("overhead <= 12.5% for $size", padded - size <= size / 8)
            prev = padded
        }
    }

    @Test
    fun paddedEncryptDecryptRoundTripsExactPlaintext() = runBlocking {
        val random = Random(42L)
        for (size in intArrayOf(0, 1, 137, 65_536, 70_000, 1_100_000)) {
            val plain = ByteArray(size).also { random.nextBytes(it) }
            val key = crypto.newFileKey()
            val aad = vaultAad("entry-$size")
            try {
                val cipherOut = ByteArrayOutputStream()
                val padded = PaddingInputStream(ByteArrayInputStream(plain))
                val written = crypto.encryptStream(padded, cipherOut, key, aad)
                assertEquals(size.toLong(), padded.plainBytesRead)
                assertEquals(VaultPadding.paddedTargetSize(size.toLong()), written)
                assertTrue(cipherOut.size() >= VaultPadding.paddedTargetSize(size.toLong()))

                val decrypted = UnpaddingInputStream(
                    crypto.decryptingStream(ByteArrayInputStream(cipherOut.toByteArray()), key, aad),
                    padded.plainBytesRead,
                ).use { it.readBytes() }
                assertArrayEquals(plain, decrypted)
            } finally {
                key.wipe()
            }
        }
    }

    @Test
    fun unpaddingStreamReadsLegacyUnpaddedCiphertext() = runBlocking {
        val plain = "legacy-unpadded-entry".toByteArray()
        val key = crypto.newFileKey()
        val aad = vaultAad("legacy-entry")
        try {
            val cipherOut = ByteArrayOutputStream()
            crypto.encryptStream(ByteArrayInputStream(plain), cipherOut, key, aad)
            val decrypted = UnpaddingInputStream(
                crypto.decryptingStream(ByteArrayInputStream(cipherOut.toByteArray()), key, aad),
                plain.size.toLong(),
            ).use { it.readBytes() }
            assertArrayEquals(plain, decrypted)
        } finally {
            key.wipe()
        }
    }

    @Test
    fun unpaddingRejectsNonZeroPaddingAndTruncation() {
        val forged = ByteArray(64 * 1024)
        forged[0] = 0x41
        forged[100] = 0x01 // non-zero byte inside padding region
        assertThrows(VaultTamperException::class.java) {
            UnpaddingInputStream(ByteArrayInputStream(forged), expectedPlainSize = 1L).use { it.readBytes() }
        }
        assertThrows(VaultTamperException::class.java) {
            UnpaddingInputStream(ByteArrayInputStream(byteArrayOf(1, 2)), expectedPlainSize = 10L).use { it.readBytes() }
        }
    }

    @Test
    fun singleByteReadSkipsTransientZeroReadsAndGuardsInfiniteSpin() {
        val flakyBytes = byteArrayOf(0x41, 0x42)
        val flakySource = object : InputStream() {
            var calls = 0
            var idx = 0
            override fun read(): Int = if (idx < flakyBytes.size) flakyBytes[idx++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                calls++
                if (calls == 1) return 0
                if (idx >= flakyBytes.size) return -1
                b[off] = flakyBytes[idx++]
                return 1
            }
        }
        val padStream = PaddingInputStream(flakySource)
        assertEquals(0x41, padStream.read())
        assertEquals(0x42, padStream.read())

        val flakyUnpad = object : InputStream() {
            var calls = 0
            var idx = 0
            override fun read(): Int = if (idx < flakyBytes.size) flakyBytes[idx++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                calls++
                if (calls == 1) return 0
                if (idx >= flakyBytes.size) return -1
                b[off] = flakyBytes[idx++]
                return 1
            }
        }
        val unpadStream = UnpaddingInputStream(flakyUnpad, expectedPlainSize = 2L)
        assertEquals(0x41, unpadStream.read())
        assertEquals(0x42, unpadStream.read())
        assertEquals(-1, unpadStream.read())

        val stuck = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrows(IOException::class.java) { PaddingInputStream(stuck).read() }
        assertThrows(IOException::class.java) { UnpaddingInputStream(stuck, expectedPlainSize = 1L).read() }
    }
}
