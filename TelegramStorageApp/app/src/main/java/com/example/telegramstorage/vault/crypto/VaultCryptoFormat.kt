package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.vault.VaultPolicy

/**
 * Constants of the on-disk / on-wire formats written by [TinkVaultCrypto]. Changing any of them
 * makes everything already stored in Telegram unreadable, so treat them as frozen once released.
 */
internal object VaultCryptoFormat {
    /** Ciphertext bytes per streaming segment (Tink AES256_GCM_HKDF_1MB). */
    const val STREAM_SEGMENT_BYTES = 1024 * 1024

    /** HKDF hash used by Tink's AesGcmHkdfStreaming to derive the per-segment keys. */
    const val STREAM_HKDF_ALGORITHM = "HmacSha256"

    const val GCM_TAG_BYTES = 16
    const val GCM_IV_BYTES = 12

    /** First byte of every sealed blob / wrapped key, and also bound into the AEAD associated data. */
    const val FORMAT_VERSION: Byte = 1

    // Domain separation: the same vault key protects three kinds of data. Each kind gets its own
    // label inside the associated data, so a sealed blob can never be passed off as a wrapped file
    // key (or the other way round) even when the caller uses the same `aad` for both.
    const val DOMAIN_FILE_STREAM: Byte = 1
    const val DOMAIN_FILE_KEY: Byte = 2
    const val DOMAIN_BLOB: Byte = 3

    /** version byte + GCM nonce + GCM tag: the smallest possible sealed blob (empty plaintext). */
    const val MIN_SEALED_BYTES = 1 + GCM_IV_BYTES + GCM_TAG_BYTES

    /**
     * A LOWER bound on the size of any valid encrypted stream (Tink's random salt + one tag). The real
     * minimum is a few bytes higher, so this can never reject a valid stream; it only catches input
     * that is cut off inside the header.
     */
    const val MIN_STREAM_BYTES = VaultPolicy.KEY_BYTES + GCM_TAG_BYTES

    const val COPY_BUFFER_BYTES = 64 * 1024

    /** Lowercase letters and digits: 36 symbols, so a 24 character name carries about 124 bits. */
    const val NAME_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
}
