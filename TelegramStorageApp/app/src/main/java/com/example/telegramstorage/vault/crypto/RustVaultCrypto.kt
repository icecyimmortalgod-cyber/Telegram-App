package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.vault.FileKey
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultPolicy
import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import com.example.telegramstorage.vault.nativecore.VaultJniBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sole production [VaultCrypto] implementation backed exclusively by the native Rust crate
 * (`libvault_crypto.so`). Zero cryptographic primitives execute in Kotlin/Java.
 *
 * - Direct file-to-file streaming encryption/decryption ([encryptFile] / [decryptFile]) executes
 *   in 64 KiB buffered Rust `EncryptorBE32<XChaCha20Poly1305>` / `DecryptorBE32` chunks on
 *   [Dispatchers.IO].
 * - Stream-based [encryptStream] / [decryptingStream] supports wire-compatible
 *   `AES256_GCM_HKDF_1MB` decryption & encryption inside Rust (`vault_crypto::streaming`).
 * - All Kotlin-side `ByteArray` key copies are zeroed (`fill(0)`) immediately in `finally`.
 */
@Singleton
class RustVaultCrypto @Inject constructor() : VaultCrypto {

    override fun newFileKey(): FileKey {
        NativeVaultCore.requireLoaded()
        val raw = NativeVaultCore.nativeRandomBytes(VaultPolicy.KEY_BYTES)
        try {
            return FileKey(raw)
        } finally {
            raw.fill(0)
        }
    }

    override fun randomRemoteName(): String {
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativeRandomRemoteName()
    }

    /** Randomized `<uuid>.enc` filename from Rust `OsRng`. No longer used for uploads: VaultDisguise.newBlobName() gives a plain `.dat` name instead. */
    fun randomVaultFilename(): String {
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativeGenerateVaultFilename()
    }

    /**
     * Encrypts [input] directly to [output] in 64 KiB streaming chunks inside Rust
     * (`EncryptorBE32<XChaCha20Poly1305>` + Padmé padding) via [VaultJniBridge] on [Dispatchers.IO].
     */
    suspend fun encryptFile(input: File, output: File, key: FileKey, aad: ByteArray): Long =
        VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
            val keyBytes = requireKeyBytes(key.bytes(), "File key")
            bridge.encryptFile(input, output, keyBytes, aad.copyOf())
        }

    /**
     * Decrypts and authenticates [input] directly to [output] in 64 KiB streaming chunks inside
     * Rust (`DecryptorBE32<XChaCha20Poly1305>`) via [VaultJniBridge] on [Dispatchers.IO]. If
     * authentication fails, Rust securely wipes and unlinks [output] before throwing [VaultTamperException].
     */
    suspend fun decryptFile(input: File, output: File, key: FileKey, aad: ByteArray): Long =
        VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
            val keyBytes = requireKeyBytes(key.bytes(), "File key")
            bridge.decryptFile(input, output, keyBytes, aad.copyOf())
        }

    override suspend fun encryptStream(
        input: InputStream,
        output: OutputStream,
        key: FileKey,
        aad: ByteArray,
    ): Long = withContext(Dispatchers.IO) {
        VaultJniBridge(Dispatchers.IO).use { bridge ->
            val keyBytes = requireKeyBytes(key.bytes(), "File key")
            val header = bridge.newStreamHeader()
            val derivedKey = bridge.deriveStreamKey(keyBytes, header.copyOf(), aad.copyOf())
            val buffer = bridge.track(ByteArray(LATER_SEGMENT_PLAIN_CAP))
            var pendingByte: Int = -1
            output.write(header)
            var segmentIndex = 0
            var totalPlain = 0L
            while (true) {
                ensureActive()
                val cap = if (segmentIndex == 0) FIRST_SEGMENT_PLAIN_CAP else LATER_SEGMENT_PLAIN_CAP
                var filled = 0
                if (pendingByte >= 0) {
                    buffer[0] = pendingByte.toByte()
                    pendingByte = -1
                    filled = 1
                }
                var zeroReads = 0
                var eof = false
                while (filled < cap) {
                    ensureActive()
                    val n = input.read(buffer, filled, cap - filled)
                    if (n < 0) {
                        eof = true
                        break
                    }
                    if (n == 0) {
                        zeroReads++
                        if (zeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                            throw IOException("Input stream returned 0 bytes repeatedly")
                        }
                        continue
                    }
                    zeroReads = 0
                    filled += n
                }
                var isLast = eof
                if (!isLast) {
                    val next = readOneNonZeroSpin(input)
                    if (next < 0) {
                        isLast = true
                    } else {
                        pendingByte = next
                    }
                }
                val plainSlice = buffer.copyOf(filled)
                val cipherSeg = bridge.encryptSegment(derivedKey, header, segmentIndex, isLast, plainSlice)
                output.write(cipherSeg)
                totalPlain += filled.toLong()
                if (isLast) break
                segmentIndex++
            }
            output.flush()
            totalPlain
        }
    }

    override fun decryptingStream(input: InputStream, key: FileKey, aad: ByteArray): InputStream {
        NativeVaultCore.requireLoaded()
        val keyCopy = requireKeyBytes(key.bytes(), "File key")
        return RustDecryptingInputStream(
            source = input,
            fileKeyCopy = keyCopy,
            aad = aad.copyOf(),
        )
    }

    override fun wrapFileKey(fileKey: FileKey, vaultKey: VaultKey, aad: ByteArray): ByteArray {
        NativeVaultCore.requireLoaded()
        val fk = requireKeyBytes(fileKey.bytes(), "File key")
        val vk = requireKeyBytes(vaultKey.bytes(), "Vault key")
        try {
            return NativeVaultCore.nativeWrapFileKey(fk, vk, aad)
        } finally {
            fk.fill(0)
            vk.fill(0)
        }
    }

    override fun unwrapFileKey(wrapped: ByteArray, vaultKey: VaultKey, aad: ByteArray): FileKey {
        NativeVaultCore.requireLoaded()
        val vk = requireKeyBytes(vaultKey.bytes(), "Vault key")
        val plain = try {
            NativeVaultCore.nativeUnwrapFileKey(wrapped, vk, aad)
        } finally {
            vk.fill(0)
        }
        try {
            if (plain.size != VaultPolicy.KEY_BYTES) {
                throw VaultTamperException("Wrapped file key has the wrong length")
            }
            return FileKey(plain)
        } finally {
            plain.fill(0)
        }
    }

    override fun sealBlob(plain: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray {
        NativeVaultCore.requireLoaded()
        val vk = requireKeyBytes(vaultKey.bytes(), "Vault key")
        try {
            return NativeVaultCore.nativeSealBlob(plain, vk, aad)
        } finally {
            vk.fill(0)
        }
    }

    override fun openBlob(sealed: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray {
        NativeVaultCore.requireLoaded()
        val vk = requireKeyBytes(vaultKey.bytes(), "Vault key")
        try {
            return NativeVaultCore.nativeOpenBlob(sealed, vk, aad)
        } finally {
            vk.fill(0)
        }
    }

    private fun readOneNonZeroSpin(input: InputStream): Int {
        val one = ByteArray(1)
        var zeroReads = 0
        while (true) {
            val n = input.read(one, 0, 1)
            if (n == 1) return one[0].toInt() and 0xFF
            if (n < 0) return -1
            zeroReads++
            if (zeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                throw IOException("Input stream returned 0 bytes repeatedly")
            }
        }
    }

    private fun requireKeyBytes(bytes: ByteArray, what: String): ByteArray {
        if (bytes.size != VaultPolicy.KEY_BYTES) {
            bytes.fill(0)
            throw IllegalArgumentException("$what must be ${VaultPolicy.KEY_BYTES} bytes")
        }
        return bytes
    }

    private class RustDecryptingInputStream(
        source: InputStream,
        private val fileKeyCopy: ByteArray,
        private val aad: ByteArray,
    ) : InputStream() {
        private val ciphertext = SourceTrackingInputStream(source)
        private var header: ByteArray? = null
        private var derivedKey: ByteArray? = null
        private var segmentIndex = 0
        private var finished = false
        private var pendingByte: Int = -1
        private var currentPlain: ByteArray = ByteArray(0)
        private var currentPos = 0
        private var stickyFailure: IOException? = null
        private var closed = false

        override fun read(): Int {
            val one = ByteArray(1)
            while (true) {
                val n = read(one, 0, 1)
                if (n == 1) return one[0].toInt() and 0xFF
                if (n < 0) return -1
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            stickyFailure?.let { throw it }
            if (closed) throw IOException("Stream closed")
            if (len == 0) return 0
            try {
                while (currentPos >= currentPlain.size) {
                    if (finished) return -1
                    loadNextSegment()
                }
                val available = currentPlain.size - currentPos
                val toCopy = minOf(len, available)
                System.arraycopy(currentPlain, currentPos, b, off, toCopy)
                currentPos += toCopy
                if (currentPos >= currentPlain.size) {
                    currentPlain.fill(0)
                    currentPlain = ByteArray(0)
                    currentPos = 0
                }
                return toCopy
            } catch (e: IOException) {
                throw fail(e)
            } catch (e: RuntimeException) {
                throw fail(e)
            }
        }

        override fun available(): Int = 0

        override fun close() {
            if (closed) return
            closed = true
            try {
                ciphertext.close()
            } finally {
                currentPlain.fill(0)
                currentPlain = ByteArray(0)
                derivedKey?.fill(0)
                derivedKey = null
                fileKeyCopy.fill(0)
            }
        }

        private fun ensureHeaderInitialized() {
            if (derivedKey != null) return
            val hdr = ByteArray(STREAM_HEADER_BYTES)
            val got = readFullyUpTo(hdr, STREAM_HEADER_BYTES)
            if (got < STREAM_HEADER_BYTES || hdr[0] != STREAM_HEADER_BYTES.toByte()) {
                throw VaultTamperException("Encrypted data is too short")
            }
            derivedKey = NativeVaultCore.nativeDeriveStreamKey(fileKeyCopy, hdr, aad)
            fileKeyCopy.fill(0)
            header = hdr
        }

        private fun loadNextSegment() {
            ensureHeaderInitialized()
            val hdr = header ?: throw VaultTamperException("Encrypted header missing")
            val dk = derivedKey ?: throw VaultTamperException("Stream key missing")
            val segCipherCap = if (segmentIndex == 0) {
                VaultCryptoFormat.STREAM_SEGMENT_BYTES - STREAM_HEADER_BYTES
            } else {
                VaultCryptoFormat.STREAM_SEGMENT_BYTES
            }
            val buf = ByteArray(segCipherCap)
            var filled = 0
            if (pendingByte >= 0) {
                buf[0] = pendingByte.toByte()
                pendingByte = -1
                filled = 1
            }
            filled += readFullyUpTo(buf, segCipherCap - filled, offset = filled)
            if (filled < VaultCryptoFormat.GCM_TAG_BYTES) {
                throw VaultTamperException("Encrypted data is truncated")
            }
            var isLast = filled < segCipherCap
            if (!isLast) {
                val peek = ciphertext.read()
                if (peek < 0) {
                    isLast = true
                } else {
                    pendingByte = peek
                }
            }
            val slice = if (filled == buf.size) buf else buf.copyOf(filled)
            val plain = NativeVaultCore.nativeDecryptSegment(dk, hdr, segmentIndex, isLast, slice)
            currentPlain.fill(0)
            currentPlain = plain
            currentPos = 0
            segmentIndex++
            if (isLast) {
                finished = true
            }
        }

        private fun readFullyUpTo(dest: ByteArray, maxBytes: Int, offset: Int = 0): Int {
            var total = 0
            var zeroReads = 0
            while (total < maxBytes) {
                val n = ciphertext.read(dest, offset + total, maxBytes - total)
                if (n < 0) break
                if (n == 0) {
                    zeroReads++
                    if (zeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                        throw IOException("Ciphertext stream returned 0 bytes repeatedly")
                    }
                    continue
                }
                zeroReads = 0
                total += n
            }
            return total
        }

        private fun fail(cause: Exception): IOException {
            val sourceFailure = ciphertext.failure
            val result: IOException = when {
                cause is VaultTamperException -> cause
                sourceFailure != null -> sourceFailure
                else -> VaultTamperException("Encrypted data failed authentication", cause)
            }
            stickyFailure = result
            return result
        }
    }

    private companion object {
        const val STREAM_HEADER_BYTES = 1 + VaultPolicy.KEY_BYTES + 7 // 40
        const val FIRST_SEGMENT_PLAIN_CAP =
            VaultCryptoFormat.STREAM_SEGMENT_BYTES - STREAM_HEADER_BYTES - VaultCryptoFormat.GCM_TAG_BYTES
        const val LATER_SEGMENT_PLAIN_CAP =
            VaultCryptoFormat.STREAM_SEGMENT_BYTES - VaultCryptoFormat.GCM_TAG_BYTES
        const val MAX_CONSECUTIVE_ZERO_READS = 16
    }
}
