package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import java.io.IOException
import java.io.InputStream

/**
 * Size-bucket and Padmé proportional padding applied inside authenticated Vault ciphertext so
 * Telegram only observes bucketed ciphertext sizes rather than exact original file lengths.
 * Bucket calculation executes inside the native Rust `libvault_crypto.so` engine.
 */
internal object VaultPadding {
    internal const val MAX_CONSECUTIVE_ZERO_READS = 16

    /** Returns the padded byte length (>= [plainSize]) computed by Rust `vault_crypto::padding`. */
    fun paddedTargetSize(plainSize: Long): Long {
        require(plainSize >= 0L) { "plainSize must be non-negative" }
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativePaddedTargetSize(plainSize)
    }
}

/**
 * Wraps a plaintext [InputStream] and appends zero-byte padding after EOF up to
 * [VaultPadding.paddedTargetSize] of the actual bytes read. Tracks the exact unpadded length in
 * [plainBytesRead] without buffering the file in memory.
 */
internal class PaddingInputStream(
    private val source: InputStream,
) : InputStream() {
    var plainBytesRead: Long = 0L
        private set

    private var sourceDone = false
    private var padRemaining = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        var zeroReads = 0
        while (true) {
            val n = read(one, 0, 1)
            if (n == 1) return one[0].toInt() and 0xFF
            if (n < 0) return -1
            zeroReads++
            if (zeroReads >= VaultPadding.MAX_CONSECUTIVE_ZERO_READS) {
                throw IOException("Input stream returned 0 bytes repeatedly")
            }
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!sourceDone) {
            val n = source.read(b, off, len)
            if (n >= 0) {
                plainBytesRead += n
                return n
            }
            sourceDone = true
            padRemaining = (VaultPadding.paddedTargetSize(plainBytesRead) - plainBytesRead).coerceAtLeast(0L)
        }
        if (padRemaining <= 0L) return -1
        val count = minOf(len.toLong(), padRemaining).toInt()
        b.fill(0, off, off + count)
        padRemaining -= count
        return count
    }

    override fun close() {
        source.close()
    }
}

/**
 * Wraps a decrypted [InputStream], yields at most [expectedPlainSize] bytes, and then drains all
 * remaining padding bytes to EOF to verify both that every padding byte is 0x00 and that Tink's
 * final authenticated segment tag succeeds.
 */
internal class UnpaddingInputStream(
    private val source: InputStream,
    private val expectedPlainSize: Long,
) : InputStream() {
    private var remaining: Long = expectedPlainSize
    private var trailerVerified: Boolean = false
    private var failed: VaultTamperException? = null

    init {
        require(expectedPlainSize >= 0L) { "expectedPlainSize must be non-negative" }
    }

    override fun read(): Int {
        val one = ByteArray(1)
        var zeroReads = 0
        while (true) {
            val n = read(one, 0, 1)
            if (n == 1) return one[0].toInt() and 0xFF
            if (n < 0) return -1
            zeroReads++
            if (zeroReads >= VaultPadding.MAX_CONSECUTIVE_ZERO_READS) {
                throw IOException("Decrypted stream returned 0 bytes repeatedly")
            }
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        failed?.let { throw it }
        if (len == 0) return 0
        if (remaining == 0L) {
            verifyTrailerOnce()
            return -1
        }
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = source.read(b, off, toRead)
        if (n < 0) {
            val err = VaultTamperException("Encrypted file ended before expected plaintext length")
            failed = err
            throw err
        }
        remaining -= n
        if (remaining == 0L) {
            verifyTrailerOnce()
        }
        return n
    }

    private fun verifyTrailerOnce() {
        if (trailerVerified) return
        val scratch = ByteArray(8 * 1024)
        var padCount = 0L
        val maxAllowedPad = (VaultPadding.paddedTargetSize(expectedPlainSize) - expectedPlainSize).coerceAtLeast(0L)
        try {
            while (true) {
                val n = source.read(scratch)
                if (n < 0) break
                padCount += n
                if (padCount > maxAllowedPad) {
                    val err = VaultTamperException("Unexpected trailing bytes beyond authenticated padding")
                    failed = err
                    throw err
                }
                for (i in 0 until n) {
                    if (scratch[i] != 0.toByte()) {
                        val err = VaultTamperException("Non-zero padding byte detected in decrypted stream")
                        failed = err
                        throw err
                    }
                }
            }
            trailerVerified = true
        } finally {
            scratch.fill(0)
        }
    }

    override fun close() {
        source.close()
    }
}
