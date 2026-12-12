package com.example.telegramstorage.vault.keys

import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import java.security.SecureRandom

/**
 * 160-bit recovery code formatted as 8 Crockford Base32 groups (`XXXX-XXXX-...`).
 * All CSPRNG generation and HMAC-SHA256 key derivation execute inside native Rust
 * (`libvault_crypto.so`) with zero cryptographic primitives in Kotlin/Java.
 */
internal object RecoveryCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ" // no I, L, O, U
    const val CHARS = 32

    @Suppress("UNUSED_PARAMETER")
    fun generate(random: SecureRandom? = null): String {
        NativeVaultCore.requireLoaded()
        val raw = NativeVaultCore.nativeGenerateRecoveryCodeBytes()
        return try {
            String(raw, Charsets.UTF_8)
        } finally {
            raw.fill(0)
        }
    }

    /** Normalizes [input] into [out] (must have length [CHARS]). Returns true iff valid. */
    private fun normalizeInto(input: CharSequence, out: CharArray): Boolean {
        var count = 0
        for (i in 0 until input.length) {
            val c = input[i]
            if (c == '-' || c.isWhitespace()) continue
            val u = when (val up = c.uppercaseChar()) {
                'I', 'L' -> '1'
                'O' -> '0'
                else -> up
            }
            if (ALPHABET.indexOf(u) < 0 || count >= CHARS) return false
            out[count++] = u
        }
        return count == CHARS
    }

    /**
     * Upper-cases, drops dashes and spaces, maps the look-alikes (I, L to 1; O to 0). Returns null if
     * the result is not exactly [CHARS] valid characters.
     */
    fun normalize(input: String): String? {
        val normalized = CharArray(CHARS)
        return try {
            if (normalizeInto(input, normalized)) String(normalized) else null
        } finally {
            normalized.fill('\u0000')
        }
    }

    /** 32-byte wrap key derived inside Rust: `HMAC-SHA256(key = salt, data = label || normalized_code)`. */
    fun deriveKey(code: String, salt: ByteArray): ByteArray? {
        val chars = code.toCharArray()
        return try { deriveKey(chars, salt) } finally { chars.fill('\u0000') }
    }

    /** CharArray overload keeps the recovery code out of immutable Strings across JNI. */
    fun deriveKey(code: CharArray, salt: ByteArray): ByteArray? {
        NativeVaultCore.requireLoaded()
        val rawBytes = KeyBytes.utf8(code)
        return try {
            NativeVaultCore.nativeDeriveRecoveryKey(rawBytes, salt)
        } finally {
            rawBytes.fill(0)
        }
    }
}
