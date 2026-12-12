package com.example.telegramstorage.ui.vault.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultSetupValidationTest {
    @Test fun rejectsShortPassphrase() {
        assertEquals("Use at least 10 characters.", VaultSetupValidation.validate("short".toCharArray(), "short".toCharArray()))
    }
    @Test fun rejectsMismatch() {
        assertEquals("The passphrases do not match.", VaultSetupValidation.validate("long-passphrase".toCharArray(), "different-value".toCharArray()))
    }
    @Test fun acceptsMatchingLongPassphrase() {
        assertNull(VaultSetupValidation.validate("long-passphrase".toCharArray(), "long-passphrase".toCharArray()))
    }
}
