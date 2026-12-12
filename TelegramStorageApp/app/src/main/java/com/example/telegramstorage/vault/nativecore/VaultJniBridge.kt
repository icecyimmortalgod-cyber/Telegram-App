package com.example.telegramstorage.vault.nativecore

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Raw JNI call contract to `libvault_crypto.so` (`TelegramStorageApp/rust/vault_crypto`).
 *
 * Extracted as an interface so [VaultJniBridge] can run directly against [NativeVaultCore] in
 * production while allowing JVM unit tests to deterministically verify `ByteArray` zeroization
 * and [Dispatchers.IO] execution for every entry point.
 */
interface NativeVaultBackend {
    fun requireLoaded()

    fun randomBytes(len: Int): ByteArray
    fun randomRemoteName(): String
    fun generateVaultFilename(): String

    fun sealBlob(plain: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray
    fun openBlob(sealed: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    fun wrapFileKey(fileKey: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray
    fun unwrapFileKey(wrapped: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    fun keyWrapSeal(wrapKey: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray
    fun keyWrapOpen(wrapKey: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray

    fun newStreamHeader(): ByteArray
    fun deriveStreamKey(fileKey: ByteArray, header: ByteArray, aad: ByteArray): ByteArray
    fun encryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        plain: ByteArray,
    ): ByteArray

    fun decryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        cipher: ByteArray,
    ): ByteArray

    fun encryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long
    fun decryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long
    fun secureWipeFile(path: String): Boolean

    fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int,
        tCost: Int,
        pCost: Int,
        dkLen: Int,
    ): ByteArray

    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int): ByteArray
    fun generateRecoveryCodeBytes(): ByteArray
    fun deriveRecoveryKey(codeUtf8: ByteArray, salt: ByteArray): ByteArray?
    fun paddedTargetSize(plainSize: Long): Long
    fun newPairingCodeBytes(): ByteArray
    fun createRemoteLockCommand(pairingCodeUtf8: ByteArray, nowMs: Long): String
    fun verifyRemoteLockCommand(
        pairingCodeUtf8: ByteArray,
        command: String,
        nowMs: Long,
        notBeforeMs: Long,
    ): String?
}

/** Production [NativeVaultBackend] backed fail-closed by `libvault_crypto.so` via [NativeVaultCore]. */
object SystemNativeVaultBackend : NativeVaultBackend {
    override fun requireLoaded() = NativeVaultCore.requireLoaded()
    override fun randomBytes(len: Int): ByteArray = NativeVaultCore.nativeRandomBytes(len)
    override fun randomRemoteName(): String = NativeVaultCore.nativeRandomRemoteName()
    override fun generateVaultFilename(): String = NativeVaultCore.nativeGenerateVaultFilename()

    override fun sealBlob(plain: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeSealBlob(plain, vaultKey, aad)

    override fun openBlob(sealed: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeOpenBlob(sealed, vaultKey, aad)

    override fun wrapFileKey(fileKey: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeWrapFileKey(fileKey, vaultKey, aad)

    override fun unwrapFileKey(wrapped: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeUnwrapFileKey(wrapped, vaultKey, aad)

    override fun keyWrapSeal(wrapKey: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeKeyWrapSeal(wrapKey, plain, aad)

    override fun keyWrapOpen(wrapKey: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeKeyWrapOpen(wrapKey, sealed, aad)

    override fun newStreamHeader(): ByteArray = NativeVaultCore.nativeNewStreamHeader()

    override fun deriveStreamKey(fileKey: ByteArray, header: ByteArray, aad: ByteArray): ByteArray =
        NativeVaultCore.nativeDeriveStreamKey(fileKey, header, aad)

    override fun encryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        plain: ByteArray,
    ): ByteArray = NativeVaultCore.nativeEncryptSegment(derivedKey, header, segmentIndex, isLast, plain)

    override fun decryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        cipher: ByteArray,
    ): ByteArray = NativeVaultCore.nativeDecryptSegment(derivedKey, header, segmentIndex, isLast, cipher)

    override fun encryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long =
        NativeVaultCore.nativeEncryptFile(inputPath, outputPath, fileKey, aad)

    override fun decryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long =
        NativeVaultCore.nativeDecryptFile(inputPath, outputPath, fileKey, aad)

    override fun secureWipeFile(path: String): Boolean = NativeVaultCore.nativeSecureWipeFile(path)

    override fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int,
        tCost: Int,
        pCost: Int,
        dkLen: Int,
    ): ByteArray = NativeVaultCore.nativeArgon2id(password, salt, mCostKib, tCost, pCost, dkLen)

    override fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int): ByteArray =
        NativeVaultCore.nativePbkdf2Sha256(password, salt, iterations, dkLen)

    override fun generateRecoveryCodeBytes(): ByteArray = NativeVaultCore.nativeGenerateRecoveryCodeBytes()

    override fun deriveRecoveryKey(codeUtf8: ByteArray, salt: ByteArray): ByteArray? =
        NativeVaultCore.nativeDeriveRecoveryKey(codeUtf8, salt)

    override fun paddedTargetSize(plainSize: Long): Long = NativeVaultCore.nativePaddedTargetSize(plainSize)

    override fun newPairingCodeBytes(): ByteArray = NativeVaultCore.nativeNewPairingCodeBytes()

    override fun createRemoteLockCommand(pairingCodeUtf8: ByteArray, nowMs: Long): String =
        NativeVaultCore.nativeCreateRemoteLockCommand(pairingCodeUtf8, nowMs)

    override fun verifyRemoteLockCommand(
        pairingCodeUtf8: ByteArray,
        command: String,
        nowMs: Long,
        notBeforeMs: Long,
    ): String? = NativeVaultCore.nativeVerifyRemoteLockCommand(pairingCodeUtf8, command, nowMs, notBeforeMs)
}

/**
 * [AutoCloseable] Kotlin ↔ Rust JNI bridge wrapping every interaction with `libvault_crypto.so`.
 *
 * Security & threading invariants enforced on every call:
 * 1. **Zeroization after every JNI interaction:** Every `ByteArray` input buffer passed into a
 *    single-shot JNI method is zeroed via `fill(0)` in a `finally` block as soon as the native
 *    call returns (including on exception or coroutine cancellation). For multi-segment streaming
 *    calls ([encryptSegment] / [decryptSegment]), the segment payload and temporary per-call JNI
 *    copies of `derivedKey` / `header` are zeroed immediately in `finally`, while the caller's
 *    session buffers are registered and zeroed on [close].
 * 2. **Session-scoped buffer cleanup ([AutoCloseable.close]):** Every `ByteArray` returned from
 *    `libvault_crypto.so` (and any buffer registered via [track]) is retained in an internal
 *    registry and deterministically overwritten with zeros (`fill(0)`) when [close] runs. Callers
 *    should scope usage with `VaultJniBridge().use { bridge -> ... }` and copy any non-secret
 *    ciphertext bytes they intend to persist beyond the `use` block.
 * 3. **Strict [Dispatchers.IO] execution:** Every native call switches unconditionally onto
 *    [ioDispatcher] (defaults to [Dispatchers.IO], never [Dispatchers.Main]) so Rust crypto and
 *    file I/O never block the Android UI thread.
 * 4. **Fail-closed lifecycle:** Any invocation after [close] throws [IllegalStateException].
 */
class VaultJniBridge(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backend: NativeVaultBackend = SystemNativeVaultBackend,
) : AutoCloseable {

    private val bufferLock = Any()
    private val trackedBuffers = mutableListOf<ByteArray>()
    private val closed = AtomicBoolean(false)

    init {
        require(!isMainDispatcher(ioDispatcher)) {
            "VaultJniBridge must dispatch on Dispatchers.IO, never Dispatchers.Main"
        }
    }

    /** The [CoroutineDispatcher] used for all native `libvault_crypto.so` interactions. */
    val dispatcher: CoroutineDispatcher get() = ioDispatcher

    /** True once [close] has wiped all tracked `ByteArray` buffers. */
    val isClosed: Boolean get() = closed.get()

    /**
     * Registers an arbitrary [ByteArray] buffer with this bridge session so [close] guarantees
     * `buffer.fill(0)` even if an exception unwinds the caller.
     */
    fun track(buffer: ByteArray): ByteArray {
        synchronized(bufferLock) {
            if (closed.get()) {
                buffer.fill(0)
                throw IllegalStateException("VaultJniBridge is already closed")
            }
            trackedBuffers.add(buffer)
        }
        return buffer
    }

    // ---- CSPRNG & filename generation --------------------------------------------------------

    suspend fun randomBytes(len: Int): ByteArray = dispatchIo {
        track(backend.randomBytes(len))
    }

    suspend fun randomRemoteName(): String = dispatchIo {
        backend.randomRemoteName()
    }

    suspend fun generateVaultFilename(): String = dispatchIo {
        backend.generateVaultFilename()
    }

    // ---- Authenticated blobs & key wrapping --------------------------------------------------

    /**
     * Seals [plain] under [vaultKey] and [aad] in Rust AES-256-GCM.
     * Zeros [plain], [vaultKey], and [aad] immediately via `fill(0)` after the JNI call.
     */
    suspend fun sealBlob(plain: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(plain, vaultKey, aad) {
            track(backend.sealBlob(plain, vaultKey, aad))
        }

    /**
     * Opens [sealed] under [vaultKey] and [aad] in Rust AES-256-GCM.
     * Zeros [sealed], [vaultKey], and [aad] immediately via `fill(0)` after the JNI call;
     * the returned plaintext buffer is tracked and zeroed on [close].
     */
    suspend fun openBlob(sealed: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(sealed, vaultKey, aad) {
            track(backend.openBlob(sealed, vaultKey, aad))
        }

    /**
     * Wraps [fileKey] under [vaultKey] and [aad].
     * Zeros [fileKey], [vaultKey], and [aad] immediately via `fill(0)` after the JNI call.
     */
    suspend fun wrapFileKey(fileKey: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(fileKey, vaultKey, aad) {
            track(backend.wrapFileKey(fileKey, vaultKey, aad))
        }

    /**
     * Unwraps [wrapped] under [vaultKey] and [aad].
     * Zeros [wrapped], [vaultKey], and [aad] immediately via `fill(0)` after the JNI call;
     * the returned raw file key is tracked and zeroed on [close].
     */
    suspend fun unwrapFileKey(wrapped: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(wrapped, vaultKey, aad) {
            track(backend.unwrapFileKey(wrapped, vaultKey, aad))
        }

    /**
     * Key-wraps [plain] under [wrapKey] and [aad].
     * Zeros [wrapKey], [plain], and [aad] immediately via `fill(0)` after the JNI call.
     */
    suspend fun keyWrapSeal(wrapKey: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(wrapKey, plain, aad) {
            track(backend.keyWrapSeal(wrapKey, plain, aad))
        }

    /**
     * Opens a key-wrapped [sealed] envelope under [wrapKey] and [aad].
     * Zeros [wrapKey], [sealed], and [aad] immediately via `fill(0)` after the JNI call;
     * the returned key bytes are tracked and zeroed on [close].
     */
    suspend fun keyWrapOpen(wrapKey: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(wrapKey, sealed, aad) {
            track(backend.keyWrapOpen(wrapKey, sealed, aad))
        }

    // ---- Streaming AEAD segments & 64 KiB file-to-file crypto --------------------------------

    suspend fun newStreamHeader(): ByteArray = dispatchIo {
        track(backend.newStreamHeader())
    }

    /**
     * Derives the HKDF stream key from [fileKey], [header], and [aad].
     * Zeros [fileKey], [header], and [aad] immediately via `fill(0)` after the JNI call;
     * callers reusing [header] across segments should pass `header.copyOf()`.
     */
    suspend fun deriveStreamKey(fileKey: ByteArray, header: ByteArray, aad: ByteArray): ByteArray =
        dispatchIoAndWipe(fileKey, header, aad) {
            track(backend.deriveStreamKey(fileKey, header, aad))
        }

    /**
     * Encrypts one streaming AEAD segment.
     * Zeros [plain] and the temporary JNI copies of [derivedKey] and [header] immediately via
     * `fill(0)` after the JNI call, and registers [derivedKey] and [header] for deterministic
     * zeroization on [close] so multi-segment loops remain ergonomic and leak-free.
     */
    suspend fun encryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        plain: ByteArray,
    ): ByteArray {
        ensureOpen()
        track(derivedKey)
        track(header)
        val keySlice = derivedKey.copyOf()
        val headerSlice = header.copyOf()
        return dispatchIoAndWipe(keySlice, headerSlice, plain) {
            track(backend.encryptSegment(keySlice, headerSlice, segmentIndex, isLast, plain))
        }
    }

    /**
     * Decrypts and authenticates one streaming AEAD segment.
     * Zeros [cipher] and the temporary JNI copies of [derivedKey] and [header] immediately via
     * `fill(0)` after the JNI call, and registers [derivedKey], [header], and the returned
     * plaintext for deterministic zeroization on [close].
     */
    suspend fun decryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        cipher: ByteArray,
    ): ByteArray {
        ensureOpen()
        track(derivedKey)
        track(header)
        val keySlice = derivedKey.copyOf()
        val headerSlice = header.copyOf()
        return dispatchIoAndWipe(keySlice, headerSlice, cipher) {
            track(backend.decryptSegment(keySlice, headerSlice, segmentIndex, isLast, cipher))
        }
    }

    /**
     * Encrypts [input] directly to [output] in 64 KiB streaming XChaCha20-Poly1305 chunks inside
     * Rust on [Dispatchers.IO]. Zeros [fileKey] and [aad] immediately via `fill(0)` in `finally`.
     */
    suspend fun encryptFile(input: File, output: File, fileKey: ByteArray, aad: ByteArray): Long =
        dispatchIoAndWipe(fileKey, aad) {
            backend.encryptFile(input.absolutePath, output.absolutePath, fileKey, aad)
        }

    /**
     * Decrypts and authenticates [input] directly to [output] in 64 KiB streaming chunks inside
     * Rust on [Dispatchers.IO]. Zeros [fileKey] and [aad] immediately via `fill(0)` in `finally`.
     */
    suspend fun decryptFile(input: File, output: File, fileKey: ByteArray, aad: ByteArray): Long =
        dispatchIoAndWipe(fileKey, aad) {
            backend.decryptFile(input.absolutePath, output.absolutePath, fileKey, aad)
        }

    /** Overwrites [file] with zeros and unlinks it inside Rust on [Dispatchers.IO]. */
    suspend fun secureWipeFile(file: File): Boolean = dispatchIo {
        backend.secureWipeFile(file.absolutePath)
    }

    // ---- Passphrase KDF, recovery codes, padding, and remote lock ----------------------------

    /**
     * Runs Argon2id (`m_cost >= 65536 KiB`, `t_cost >= 3`, `p_cost >= 4`) inside Rust on
     * [Dispatchers.IO]. Zeros [password] and [salt] immediately via `fill(0)` in `finally`;
     * the derived key is tracked and zeroed on [close].
     */
    suspend fun deriveKeyArgon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int = NativeVaultCore.ARGON2_M_COST_KIB,
        tCost: Int = NativeVaultCore.ARGON2_T_COST,
        pCost: Int = NativeVaultCore.ARGON2_P_COST,
        dkLen: Int = 32,
    ): ByteArray = dispatchIoAndWipe(password, salt) {
        track(backend.argon2id(password, salt, mCostKib, tCost, pCost, dkLen))
    }

    /**
     * Runs RFC 8018 PBKDF2-HMAC-SHA256 inside Rust on [Dispatchers.IO].
     * Zeros [password] and [salt] immediately via `fill(0)` in `finally`;
     * the derived key is tracked and zeroed on [close].
     */
    suspend fun deriveKeyPbkdf2Sha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int = 32,
    ): ByteArray = dispatchIoAndWipe(password, salt) {
        track(backend.pbkdf2Sha256(password, salt, iterations, dkLen))
    }

    suspend fun generateRecoveryCodeBytes(): ByteArray = dispatchIo {
        track(backend.generateRecoveryCodeBytes())
    }

    /**
     * Derives the 256-bit recovery key from [codeUtf8] and [salt] inside Rust on [Dispatchers.IO].
     * Zeros [codeUtf8] and [salt] immediately via `fill(0)` in `finally`.
     */
    suspend fun deriveRecoveryKey(codeUtf8: ByteArray, salt: ByteArray): ByteArray? =
        dispatchIoAndWipe(codeUtf8, salt) {
            backend.deriveRecoveryKey(codeUtf8, salt)?.also { track(it) }
        }

    suspend fun paddedTargetSize(plainSize: Long): Long = dispatchIo {
        backend.paddedTargetSize(plainSize)
    }

    suspend fun newPairingCodeBytes(): ByteArray = dispatchIo {
        track(backend.newPairingCodeBytes())
    }

    /**
     * Signs a remote-lock command inside Rust HMAC-SHA256 on [Dispatchers.IO].
     * Zeros [pairingCodeUtf8] immediately via `fill(0)` in `finally`.
     */
    suspend fun createRemoteLockCommand(pairingCodeUtf8: ByteArray, nowMs: Long): String =
        dispatchIoAndWipe(pairingCodeUtf8) {
            backend.createRemoteLockCommand(pairingCodeUtf8, nowMs)
        }

    /**
     * Verifies a remote-lock command in constant time inside Rust on [Dispatchers.IO].
     * Zeros [pairingCodeUtf8] immediately via `fill(0)` in `finally`.
     */
    suspend fun verifyRemoteLockCommand(
        pairingCodeUtf8: ByteArray,
        command: String,
        nowMs: Long,
        notBeforeMs: Long,
    ): String? = dispatchIoAndWipe(pairingCodeUtf8) {
        backend.verifyRemoteLockCommand(pairingCodeUtf8, command, nowMs, notBeforeMs)
    }

    // ---- AutoCloseable lifecycle -------------------------------------------------------------

    /**
     * Deterministically overwrites every tracked `ByteArray` buffer with zeros (`fill(0)`) and
     * marks this bridge closed. Safe to invoke multiple times.
     */
    override fun close() {
        val snapshot: List<ByteArray>
        synchronized(bufferLock) {
            if (!closed.compareAndSet(false, true)) return
            snapshot = trackedBuffers.toList()
            trackedBuffers.clear()
        }
        for (buffer in snapshot) {
            buffer.fill(0)
        }
    }

    private fun ensureOpen() {
        check(!closed.get()) { "VaultJniBridge is already closed" }
    }

    private suspend inline fun <T> dispatchIo(crossinline block: () -> T): T {
        ensureOpen()
        return withContext(ioDispatcher) {
            ensureOpen()
            backend.requireLoaded()
            block()
        }
    }

    private suspend inline fun <T> dispatchIoAndWipe(
        vararg buffers: ByteArray,
        crossinline block: () -> T,
    ): T {
        try {
            ensureOpen()
            return withContext(ioDispatcher) {
                ensureOpen()
                backend.requireLoaded()
                block()
            }
        } finally {
            for (buffer in buffers) {
                buffer.fill(0)
            }
        }
    }

    companion object {
        /** Opens a scoped [VaultJniBridge] on [Dispatchers.IO] and guarantees [close] wipes all tracked buffers. */
        suspend inline fun <T> withBridge(
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            backend: NativeVaultBackend = SystemNativeVaultBackend,
            block: (VaultJniBridge) -> T,
        ): T = VaultJniBridge(ioDispatcher = ioDispatcher, backend = backend).use { bridge ->
            block(bridge)
        }

        private fun isMainDispatcher(dispatcher: CoroutineDispatcher): Boolean {
            val main = runCatching { Dispatchers.Main }.getOrNull()
            val mainImmediate = runCatching { Dispatchers.Main.immediate }.getOrNull()
            return dispatcher === main || dispatcher === mainImmediate
        }
    }
}
