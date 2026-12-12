package com.example.telegramstorage.vault.keys

import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import java.security.GeneralSecurityException
import java.security.SecureRandom

/** The authentication tag did not match: wrong key, wrong associated data, or damaged data. */
internal class KeyWrapAuthException(cause: Throwable? = null) : GeneralSecurityException("Key wrap failed authentication", cause)

/**
 * AES-256-GCM key wrapping delegating exclusively to the native Rust `libvault_crypto.so` engine.
 * Output layout: `[12-byte OsRng nonce][ciphertext][16-byte GCM tag]`. Zero crypto executes in Kotlin.
 */
internal object KeyWrap {
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16

    @Suppress("UNUSED_PARAMETER")
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray, random: SecureRandom? = null): ByteArray {
        require(key.size == VaultKeyConfig.KEY_BYTES) { "Wrap key must be 256-bit" }
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativeKeyWrapSeal(key, plain, aad)
    }

    /** Throws [KeyWrapAuthException] when authentication fails. The caller wipes the returned bytes. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == VaultKeyConfig.KEY_BYTES) { "Wrap key must be 256-bit" }
        if (sealed.size < IV_BYTES + TAG_BYTES) throw KeyWrapAuthException()
        NativeVaultCore.requireLoaded()
        return try {
            NativeVaultCore.nativeKeyWrapOpen(key, sealed, aad)
        } catch (e: VaultTamperException) {
            throw KeyWrapAuthException(e)
        }
    }
}
