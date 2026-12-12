package com.example.telegramstorage.vault.keys

import androidx.biometric.BiometricPrompt

/** What came out of one biometric prompt. */
internal sealed class BiometricUnwrap {
    /** [secret] is the unwrapped vault key. The receiver wipes it. */
    class Success(val secret: ByteArray) : BiometricUnwrap()

    /** The user dismissed the prompt or it timed out. */
    object Cancelled : BiometricUnwrap()

    /** No usable strong biometric (none enrolled, hardware busy, locked out). Use the passphrase. */
    object Unavailable : BiometricUnwrap()

    /** The Keystore key died (a new fingerprint or face was enrolled). */
    object KeyInvalidated : BiometricUnwrap()

    class Failed(val message: String) : BiometricUnwrap()
}

/**
 * The Android-specific half of biometric unlock, behind an interface so [VaultKeyCore] stays pure.
 * The vault key is wrapped with the PUBLIC half of a Keystore RSA key (no authentication needed to
 * wrap, so setup works without a prompt); unwrapping needs the PRIVATE half, which the Keystore
 * only releases after a STRONG biometric (see [AndroidBiometricGateway]).
 */
internal interface BiometricGateway {
    /** A STRONG fingerprint or face is enrolled and the hardware is ready. */
    fun isStrongEnrolled(): Boolean

    /** The Keystore key exists and has not been invalidated. Never throws. */
    fun isKeyUsable(): Boolean

    /** Make a fresh Keystore key (replacing any old one) and return [secret] wrapped to it. */
    fun createKeyAndWrap(secret: ByteArray): ByteArray

    /** Delete the Keystore key. Never throws. */
    fun deleteKey()
}

/** Maps [BiometricPrompt] error codes to what the unlock should do. Pure. */
internal object BiometricErrors {
    fun toOutcome(code: Int): BiometricUnwrap = when (code) {
        BiometricPrompt.ERROR_USER_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        BiometricPrompt.ERROR_CANCELED,
        BiometricPrompt.ERROR_TIMEOUT,
        -> BiometricUnwrap.Cancelled

        BiometricPrompt.ERROR_NO_BIOMETRICS,
        BiometricPrompt.ERROR_HW_NOT_PRESENT,
        BiometricPrompt.ERROR_HW_UNAVAILABLE,
        BiometricPrompt.ERROR_LOCKOUT,
        BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
        -> BiometricUnwrap.Unavailable

        else -> BiometricUnwrap.Failed("Biometric unlock failed")
    }
}
