package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.release.RecoveryBundleCodec
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultPolicy
import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.keys.VaultKeyHeader
import com.example.telegramstorage.vault.vaultAad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random

/**
 * Deterministic fuzz tests that throw random, truncated, oversized, and bit-flipped byte streams at
 * the Vault decryption and bundle/header parsers to confirm they fail closed with expected typed
 * exceptions rather than crashing or leaking garbage plaintext.
 */
class VaultCryptoFuzzTest {
    private val crypto = RustVaultCrypto()

    @Test
    fun fuzzDecryptingStreamAndBlobOpenRejectAllRandomInputs() {
        val rng = Random(0x5EED_CAFE_1234L)
        val fileKey = crypto.newFileKey()
        val vaultKey = VaultKey(ByteArray(VaultPolicy.KEY_BYTES).also { rng.nextBytes(it) })
        val aad = vaultAad("fuzz-entry")
        try {
            val lengths = intArrayOf(0, 1, 2, 15, 16, 31, 32, 40, 64, 128, 1024, 8192)
            for (len in lengths) {
                repeat(12) {
                    val junk = ByteArray(len).also { rng.nextBytes(it) }
                    try {
                        crypto.decryptingStream(ByteArrayInputStream(junk), fileKey, aad).use { it.readBytes() }
                        fail("Random $len-byte input unexpectedly decrypted as a stream")
                    } catch (_: VaultTamperException) {
                        // expected fail-closed tamper error
                    }
                    try {
                        crypto.openBlob(junk, vaultKey, aad)
                        fail("Random $len-byte input unexpectedly opened as a blob")
                    } catch (_: VaultTamperException) {
                        // expected fail-closed tamper error
                    }
                    try {
                        crypto.unwrapFileKey(junk, vaultKey, aad)
                        fail("Random $len-byte input unexpectedly unwrapped as a file key")
                    } catch (_: VaultTamperException) {
                        // expected fail-closed tamper error
                    }
                }
            }
        } finally {
            fileKey.wipe()
            vaultKey.wipe()
        }
    }

    @Test
    fun fuzzBitFlipsAndTruncationsAcrossValidPaddedCiphertext() = runBlocking {
        val rng = Random(0xBAD_C0DE_77L)
        val plain = ByteArray(150_000).also { rng.nextBytes(it) }
        val fileKey = crypto.newFileKey()
        val aad = vaultAad("fuzz-valid-stream")
        try {
            val cipherOut = ByteArrayOutputStream()
            val padded = PaddingInputStream(ByteArrayInputStream(plain))
            crypto.encryptStream(padded, cipherOut, fileKey, aad)
            val validCipher = cipherOut.toByteArray()

            // Random single-bit flips anywhere in header, ciphertext, or final GCM tag.
            repeat(64) {
                val mutated = validCipher.copyOf()
                val idx = rng.nextInt(mutated.size)
                mutated[idx] = (mutated[idx].toInt() xor (1 shl rng.nextInt(8))).toByte()
                try {
                    UnpaddingInputStream(
                        crypto.decryptingStream(ByteArrayInputStream(mutated), fileKey, aad),
                        plain.size.toLong(),
                    ).use { it.readBytes() }
                    fail("Bit flip at byte $idx was not detected")
                } catch (_: VaultTamperException) {
                    // expected
                }
            }

            // Truncations at random offsets (including inside trailing padding).
            repeat(32) {
                val cut = rng.nextInt(validCipher.size)
                val truncated = validCipher.copyOf(cut)
                try {
                    UnpaddingInputStream(
                        crypto.decryptingStream(ByteArrayInputStream(truncated), fileKey, aad),
                        plain.size.toLong(),
                    ).use { it.readBytes() }
                    fail("Truncation at $cut bytes was not detected")
                } catch (_: VaultTamperException) {
                    // expected
                }
            }
        } finally {
            fileKey.wipe()
        }
    }

    @Test
    fun fuzzParsersRejectMalformedHeadersAndRecoveryBundles() {
        val rng = Random(0xF00D_BEEF_99L)
        repeat(200) { i ->
            val junk = ByteArray(rng.nextInt(512)).also { rng.nextBytes(it) }
            if (i % 4 == 0 && junk.size >= 8) {
                // Force valid-looking prefix bytes occasionally to exercise length-field bounds checks.
                junk[0] = 'V'.code.toByte()
                junk[1] = 'R'.code.toByte()
                junk[2] = 'B'.code.toByte()
                junk[3] = 1
            }
            try {
                VaultKeyHeader.decode(junk)
            } catch (_: IOException) {
                // expected
            } catch (_: IllegalArgumentException) {
                // expected
            }
            try {
                RecoveryBundleCodec.decode(junk)
            } catch (_: IOException) {
                // expected
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }
}
