package com.example.telegramstorage.vault.nativecore

import kotlinx.coroutines.Dispatchers
import java.io.File

/**
 * JNI bridge to the native Rust cryptography core (`libvault_crypto.so`, built from
 * `TelegramStorageApp/rust/vault_crypto`).
 *
 * Boundary rules:
 * - Zero cryptographic primitives are implemented in Kotlin/Java. All AEAD encryption, streaming
 *   file encryption/decryption, Argon2id/PBKDF2 key derivation, CSPRNG generation, Padmé padding,
 *   HMAC authentication, and secure file wiping execute inside memory-safe Rust (no `unsafe` blocks).
 * - Secrets (passphrases, keys, recovery codes, pairing secrets) NEVER cross JNI as JVM `String`
 *   objects; they cross strictly as `ByteArray` buffers that callers zeroize (`fill(0)`) in `finally`.
 * - Fails closed (`UnsatisfiedLinkError`) if `libvault_crypto.so` is not present.
 */
object NativeVaultCore {
    private const val LIB_NAME = "vault_crypto"

    val isAvailable: Boolean
    val loadError: Throwable?

    init {
        var loaded = false
        var failure: Throwable? = null
        try {
            System.loadLibrary(LIB_NAME)
            loaded = true
        } catch (t: Throwable) {
            failure = t
        }
        isAvailable = loaded
        loadError = failure
    }

    /** Fails closed when `libvault_crypto.so` is unavailable. */
    fun requireLoaded() {
        if (!isAvailable) {
            throw UnsatisfiedLinkError(
                "Required native Rust cryptography core (lib$LIB_NAME.so) failed to load: ${loadError?.message}",
            )
        }
    }

    // ---- Suspend helpers dispatched strictly on Dispatchers.IO via AutoCloseable VaultJniBridge ----

    suspend fun encryptFile(
        input: File,
        output: File,
        fileKey: ByteArray,
        aad: ByteArray,
    ): Long = VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
        bridge.encryptFile(input, output, fileKey, aad)
    }

    suspend fun decryptFile(
        input: File,
        output: File,
        fileKey: ByteArray,
        aad: ByteArray,
    ): Long = VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
        bridge.decryptFile(input, output, fileKey, aad)
    }

    suspend fun deriveKeyArgon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int = ARGON2_M_COST_KIB,
        tCost: Int = ARGON2_T_COST,
        pCost: Int = ARGON2_P_COST,
        dkLen: Int = 32,
    ): ByteArray = VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
        bridge.deriveKeyArgon2id(password, salt, mCostKib, tCost, pCost, dkLen).copyOf()
    }

    suspend fun secureWipe(file: File): Boolean = VaultJniBridge.withBridge(Dispatchers.IO) { bridge ->
        bridge.secureWipeFile(file)
    }

    const val ARGON2_M_COST_KIB = 65_536
    const val ARGON2_T_COST = 3
    const val ARGON2_P_COST = 4

    // ---- JNI entry points (1-to-1 with rust/vault_crypto/src/jni_bridge.rs) ----------------

    @JvmStatic external fun nativeRandomBytes(len: Int): ByteArray

    @JvmStatic external fun nativeRandomRemoteName(): String

    @JvmStatic external fun nativeGenerateVaultFilename(): String

    @JvmStatic external fun nativeSealBlob(plain: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeOpenBlob(sealed: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeWrapFileKey(fileKey: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeUnwrapFileKey(wrapped: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeKeyWrapSeal(wrapKey: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeKeyWrapOpen(wrapKey: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeNewStreamHeader(): ByteArray

    @JvmStatic external fun nativeDeriveStreamKey(fileKey: ByteArray, header: ByteArray, aad: ByteArray): ByteArray

    @JvmStatic external fun nativeEncryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        plain: ByteArray,
    ): ByteArray

    @JvmStatic external fun nativeDecryptSegment(
        derivedKey: ByteArray,
        header: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
        cipher: ByteArray,
    ): ByteArray

    @JvmStatic external fun nativeEncryptFile(
        inputPath: String,
        outputPath: String,
        fileKey: ByteArray,
        aad: ByteArray,
    ): Long

    @JvmStatic external fun nativeDecryptFile(
        inputPath: String,
        outputPath: String,
        fileKey: ByteArray,
        aad: ByteArray,
    ): Long

    @JvmStatic external fun nativeSecureWipeFile(path: String): Boolean

    @JvmStatic external fun nativeArgon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int,
        tCost: Int,
        pCost: Int,
        dkLen: Int,
    ): ByteArray

    @JvmStatic external fun nativePbkdf2Sha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int,
    ): ByteArray

    @JvmStatic external fun nativeGenerateRecoveryCodeBytes(): ByteArray

    @JvmStatic external fun nativeDeriveRecoveryKey(codeUtf8: ByteArray, salt: ByteArray): ByteArray?

    @JvmStatic external fun nativePaddedTargetSize(plainSize: Long): Long

    @JvmStatic external fun nativeNewPairingCodeBytes(): ByteArray

    @JvmStatic external fun nativeCreateRemoteLockCommand(pairingCodeUtf8: ByteArray, nowMs: Long): String

    @JvmStatic external fun nativeVerifyRemoteLockCommand(
        pairingCodeUtf8: ByteArray,
        command: String,
        nowMs: Long,
        notBeforeMs: Long,
    ): String?
}
