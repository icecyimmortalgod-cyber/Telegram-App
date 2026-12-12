package com.example.telegramstorage.vault.keys

import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricErrorsTest {
    @Test fun dismissingThePromptIsCancelled() {
        assertSame(BiometricUnwrap.Cancelled, BiometricErrors.toOutcome(BiometricPrompt.ERROR_USER_CANCELED))
        assertSame(BiometricUnwrap.Cancelled, BiometricErrors.toOutcome(BiometricPrompt.ERROR_NEGATIVE_BUTTON))
        assertSame(BiometricUnwrap.Cancelled, BiometricErrors.toOutcome(BiometricPrompt.ERROR_CANCELED))
        assertSame(BiometricUnwrap.Cancelled, BiometricErrors.toOutcome(BiometricPrompt.ERROR_TIMEOUT))
    }

    @Test fun noUsableBiometricMeansUseThePassphrase() {
        assertSame(BiometricUnwrap.Unavailable, BiometricErrors.toOutcome(BiometricPrompt.ERROR_NO_BIOMETRICS))
        assertSame(BiometricUnwrap.Unavailable, BiometricErrors.toOutcome(BiometricPrompt.ERROR_HW_NOT_PRESENT))
        assertSame(BiometricUnwrap.Unavailable, BiometricErrors.toOutcome(BiometricPrompt.ERROR_HW_UNAVAILABLE))
        assertSame(BiometricUnwrap.Unavailable, BiometricErrors.toOutcome(BiometricPrompt.ERROR_LOCKOUT))
        assertSame(BiometricUnwrap.Unavailable, BiometricErrors.toOutcome(BiometricPrompt.ERROR_LOCKOUT_PERMANENT))
    }

    @Test fun anythingElseIsAFailureWithoutDetails() {
        val outcome = BiometricErrors.toOutcome(BiometricPrompt.ERROR_UNABLE_TO_PROCESS)
        assertTrue(outcome is BiometricUnwrap.Failed)
    }
}
