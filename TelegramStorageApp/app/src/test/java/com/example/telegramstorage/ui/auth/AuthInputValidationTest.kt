package com.example.telegramstorage.ui.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthInputValidationTest {
    @Test fun apiIdMustBePositiveAsciiInteger() {
        assertEquals(12345, AuthInputValidation.apiId(" 12345 "))
        assertNull(AuthInputValidation.apiId("0"))
        assertNull(AuthInputValidation.apiId("-5"))
        assertNull(AuthInputValidation.apiId("12x"))
        assertNull(AuthInputValidation.apiId("१२३४५"))
    }

    @Test fun apiHashMustBe32HexCharacters() {
        assertTrue(AuthInputValidation.apiHash("0123456789abcdef0123456789ABCDEF"))
        assertFalse(AuthInputValidation.apiHash("not-a-real-hash"))
    }

    @Test fun phoneRequiresLeadingPlusAnd7To15AsciiDigits() {
        assertEquals("+919876543210", AuthInputValidation.phone("+91 98765-43210"))
        assertEquals("+14155552671", AuthInputValidation.phone("+1 (415) 555-2671"))
        assertNull("leading + is required", AuthInputValidation.phone("919876543210"))
        assertNull("too short", AuthInputValidation.phone("+123456"))
        assertNull("too long", AuthInputValidation.phone("+1234567890123456"))
        assertNull("letters rejected", AuthInputValidation.phone("+91abc"))
        assertNull("non-ASCII Devanagari digits rejected", AuthInputValidation.phone("+९१९८७६५४३२१०"))
        assertNull("non-ASCII Arabic-Indic digits rejected", AuthInputValidation.phone("+٩١٩٨٧٦٥٤٣٢١٠"))
    }

    @Test fun codeMustBe4To10Digits() {
        assertTrue(AuthInputValidation.code("12345"))
        assertFalse(AuthInputValidation.code("12ab"))
        assertFalse(AuthInputValidation.code("१२३४५"))
    }

    @Test fun passwordIsNotTrimmedOrTransformed() {
        assertTrue(AuthInputValidation.password(" pass word "))
        assertFalse(AuthInputValidation.password(""))
        assertFalse(AuthInputValidation.password("x".repeat(1025)))
    }
}
