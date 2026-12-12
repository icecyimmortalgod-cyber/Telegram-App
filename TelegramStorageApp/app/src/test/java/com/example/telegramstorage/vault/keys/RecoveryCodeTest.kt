package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryCodeTest {
    private val format = Regex("^([0-9A-HJKMNP-TV-Z]{4}-){7}[0-9A-HJKMNP-TV-Z]{4}$")

    @Test fun hasTheShownFormat() {
        repeat(50) { assertTrue(format.matches(RecoveryCode.generate())) }
    }

    @Test fun codesAreUnique() {
        assertEquals(200, (1..200).map { RecoveryCode.generate() }.toSet().size)
    }

    @Test fun normalizeAcceptsTheGeneratedFormAndSloppyTyping() {
        val code = RecoveryCode.generate()
        val plain = code.replace("-", "")
        assertEquals(plain, RecoveryCode.normalize(code))
        assertEquals(plain, RecoveryCode.normalize(code.lowercase()))
        assertEquals(plain, RecoveryCode.normalize(code.replace("-", " ")))
        assertEquals(plain, RecoveryCode.normalize("  $plain  "))
    }

    @Test fun normalizeMapsLookAlikes() {
        val base = "0".repeat(16) + "1".repeat(16)
        assertEquals(base, RecoveryCode.normalize("O".repeat(16) + "I".repeat(8) + "l".repeat(8)))
    }

    @Test fun normalizeRejectsBadInput() {
        assertNull(RecoveryCode.normalize(""))
        assertNull(RecoveryCode.normalize("ABCD-EFGH"))
        assertNull(RecoveryCode.normalize("U".repeat(32))) // U is not in the alphabet
        assertNull(RecoveryCode.normalize("0".repeat(33)))
        assertNull(RecoveryCode.normalize("0".repeat(31) + "!"))
    }

    @Test fun deriveKeyIsStableAndBoundToCodeAndSalt() {
        val code = RecoveryCode.generate()
        val salt = ByteArray(32) { 5 }
        val k = RecoveryCode.deriveKey(code, salt)
        assertNotNull(k)
        assertEquals(32, k!!.size)
        assertArrayEquals(k, RecoveryCode.deriveKey(code, salt))
        assertArrayEquals(k, RecoveryCode.deriveKey(code.lowercase().replace("-", " "), salt))
        assertFalse(k.contentEquals(RecoveryCode.deriveKey(code, ByteArray(32) { 6 })))
        assertFalse(k.contentEquals(RecoveryCode.deriveKey(RecoveryCode.generate(), salt)))
    }

    @Test fun deriveKeyRejectsMalformedCode() {
        assertNull(RecoveryCode.deriveKey("not a code", ByteArray(32)))
    }
}
