package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class KeyWrapTest {
    private val key = ByteArray(32) { it.toByte() }
    private val plain = ByteArray(32) { (it * 3).toByte() }
    private val aad = "aad".toByteArray()

    private fun assertAuthFails(block: () -> Unit) {
        try {
            block()
            fail("Expected KeyWrapAuthException")
        } catch (expected: KeyWrapAuthException) {
        }
    }

    @Test fun roundTrip() {
        assertArrayEquals(plain, KeyWrap.open(key, KeyWrap.seal(key, plain, aad), aad))
    }

    @Test fun twoSealsOfTheSameDataDiffer() {
        assertFalse(KeyWrap.seal(key, plain, aad).contentEquals(KeyWrap.seal(key, plain, aad)))
    }

    @Test fun wrongKeyFails() {
        val sealed = KeyWrap.seal(key, plain, aad)
        assertAuthFails { KeyWrap.open(ByteArray(32) { 9 }, sealed, aad) }
    }

    @Test fun wrongAadFails() {
        val sealed = KeyWrap.seal(key, plain, aad)
        assertAuthFails { KeyWrap.open(key, sealed, "other".toByteArray()) }
    }

    @Test fun anyFlippedByteFails() {
        val sealed = KeyWrap.seal(key, plain, aad)
        for (i in sealed.indices) {
            val bad = sealed.copyOf()
            bad[i] = (bad[i].toInt() xor 1).toByte()
            assertAuthFails { KeyWrap.open(key, bad, aad) }
        }
    }

    @Test fun truncatedOrTooShortFails() {
        val sealed = KeyWrap.seal(key, plain, aad)
        assertAuthFails { KeyWrap.open(key, sealed.copyOf(sealed.size - 1), aad) }
        assertAuthFails { KeyWrap.open(key, ByteArray(10), aad) }
        assertAuthFails { KeyWrap.open(key, ByteArray(0), aad) }
    }
}
