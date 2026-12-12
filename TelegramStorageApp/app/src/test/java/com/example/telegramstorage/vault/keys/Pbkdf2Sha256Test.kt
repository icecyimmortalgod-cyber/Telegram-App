package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class Pbkdf2Sha256Test {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private val password = "password".toByteArray()
    private val salt = "salt".toByteArray()

    // Reference values from Python's hashlib.pbkdf2_hmac('sha256', ...).
    @Test fun oneIteration() {
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", hex(Pbkdf2Sha256.derive(password, salt, 1)))
    }

    @Test fun twoIterations() {
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43", hex(Pbkdf2Sha256.derive(password, salt, 2)))
    }

    @Test fun manyIterations() {
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", hex(Pbkdf2Sha256.derive(password, salt, 4096)))
    }

    @Test fun longerThanOneBlock() {
        val out = Pbkdf2Sha256.derive(
            "passwordPASSWORDpassword".toByteArray(),
            "saltSALTsaltSALTsaltSALTsaltSALTsalt".toByteArray(),
            4096,
            40,
        )
        assertEquals("348c89dbcbd32b2f32d814b8116e84cf2b17347ebc1800181c4e2a1fb8dd53e1c635518c7dac47e9", hex(out))
    }

    @Test fun shorterOutputIsAPrefix() {
        val full = Pbkdf2Sha256.derive(password, salt, 3)
        assertArrayEquals(full.copyOf(16), Pbkdf2Sha256.derive(password, salt, 3, 16))
    }

    @Test fun differentSaltOrPasswordGivesDifferentKey() {
        val base = hex(Pbkdf2Sha256.derive(password, salt, 10))
        assertEquals(false, base == hex(Pbkdf2Sha256.derive(password, "salt2".toByteArray(), 10)))
        assertEquals(false, base == hex(Pbkdf2Sha256.derive("password2".toByteArray(), salt, 10)))
    }

    @Test fun rejectsEmptyPasswordAndBadIterations() {
        try {
            Pbkdf2Sha256.derive(ByteArray(0), salt, 1)
            fail("empty password must be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            Pbkdf2Sha256.derive(password, salt, 0)
            fail("zero iterations must be rejected")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test fun doesNotChangeItsInputs() {
        val p = password.copyOf()
        val s = salt.copyOf()
        Pbkdf2Sha256.derive(p, s, 5)
        assertArrayEquals(password, p)
        assertArrayEquals(salt, s)
    }
}
