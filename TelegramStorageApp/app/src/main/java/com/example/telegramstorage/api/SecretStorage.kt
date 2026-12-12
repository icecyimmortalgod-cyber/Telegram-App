package com.example.telegramstorage.api

import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.IllegalBlockSizeException

/**
 * Thrown by [SecretCipher.decrypt] when the stored blob is malformed or its wrapping key is
 * permanently gone or invalidated (as opposed to a transient Keystore/HAL failure).
 */
class KeyPermanentFailureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * True only for errors that indicate permanent key loss or blob corruption. Transient Keystore
 * failures (e.g. `KeyStoreException`, `ProviderException`, daemon timeouts) return false so
 * callers do not wipe valid secrets or force a destructive reset.
 */
internal fun isPermanentKeyFailure(e: Throwable): Boolean = when (e) {
    is KeyPermanentFailureException,
    is UnrecoverableKeyException,
    is AEADBadTagException,
    is BadPaddingException,
    is IllegalBlockSizeException,
    -> true
    else -> e.cause?.let { it !== e && isPermanentKeyFailure(it) } ?: false
}

/** Encrypts small secrets into a printable blob. The real one is [KeystoreCrypto]; tests use a fake. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): String

    /**
     * Decrypts a blob produced by [encrypt].
     *
     * Throws [KeyPermanentFailureException] (or a JCA permanent-loss exception) if the blob is
     * malformed or the wrapping key is permanently gone / invalidated. Transient Keystore errors
     * are propagated as-is.
     */
    fun decrypt(blob: String): ByteArray

    fun deleteKey()
}

/** One persisted blob. The real one is [PrefsBlobStorage]; tests use an in-memory fake. */
interface BlobStorage {
    fun read(): String?

    /** True if the blob is durably written. */
    fun write(blob: String): Boolean

    fun clear()
}

/** Legacy plain-text API credentials from older builds (see [CredentialVault]). */
interface LegacyCredentialSource {
    val apiId: Int
    val apiHash: String?
    fun clear()
}
