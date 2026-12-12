package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VaultKeyHeaderTest {
    private fun sample(flags: Int = 0, bio: ByteArray = ByteArray(256) { 7 }) = VaultKeyHeader(
        flags = flags,
        iterations = 600_000,
        salt = ByteArray(32) { 1 },
        wrapPassphrase = ByteArray(60) { 2 },
        recoverySalt = ByteArray(32) { 3 },
        wrapRecovery = ByteArray(60) { 4 },
        wrapBiometric = bio,
    )

    private fun assertRejected(bytes: ByteArray) {
        try {
            VaultKeyHeader.decode(bytes)
            fail("Expected HeaderFormatException")
        } catch (expected: HeaderFormatException) {
        }
    }

    @Test fun roundTrip() {
        val h = sample(flags = VaultKeyHeader.FLAG_PANICKED)
        val d = VaultKeyHeader.decode(h.encode())
        assertEquals(h.flags, d.flags)
        assertEquals(600_000, d.iterations)
        assertArrayEquals(h.salt, d.salt)
        assertArrayEquals(h.wrapPassphrase, d.wrapPassphrase)
        assertArrayEquals(h.recoverySalt, d.recoverySalt)
        assertArrayEquals(h.wrapRecovery, d.wrapRecovery)
        assertArrayEquals(h.wrapBiometric, d.wrapBiometric)
    }

    @Test fun emptyBiometricWrapIsAllowed() {
        assertEquals(0, VaultKeyHeader.decode(sample(bio = ByteArray(0)).encode()).wrapBiometric.size)
    }

    @Test fun flagsAreReadable() {
        val all = sample(
            VaultKeyHeader.FLAG_PANICKED or VaultKeyHeader.FLAG_DEVICE_SECRET_WIPED or VaultKeyHeader.FLAG_BIOMETRIC_REVOKED,
        )
        assertTrue(all.panicked && all.deviceSecretWiped && all.biometricRevoked)
        val none = sample(0)
        assertFalse(none.panicked || none.deviceSecretWiped || none.biometricRevoked)
    }

    @Test fun copyChangesOnlyWhatIsAsked() {
        val h = sample()
        val c = h.copy(flags = VaultKeyHeader.FLAG_BIOMETRIC_REVOKED, wrapBiometric = ByteArray(0))
        assertTrue(c.biometricRevoked)
        assertEquals(0, c.wrapBiometric.size)
        assertArrayEquals(h.wrapPassphrase, c.wrapPassphrase)
        assertEquals(h.iterations, c.iterations)
    }

    @Test fun everyTruncationIsRejected() {
        val bytes = sample().encode()
        for (len in 0 until bytes.size) assertRejected(bytes.copyOf(len))
    }

    @Test fun badMagicVersionAndTrailingBytesAreRejected() {
        val ok = sample().encode()
        assertRejected(ok.copyOf().also { it[0] = 'X'.code.toByte() })
        assertRejected(ok.copyOf().also { it[4] = 2 }) // version
        assertRejected(ok + byteArrayOf(0))
    }

    @Test fun absurdIterationCountsAreRejected() {
        val ok = sample().encode()
        val zero = ok.copyOf().also { for (i in 6..9) it[i] = 0 }
        assertRejected(zero)
        val huge = ok.copyOf().also { for (i in 6..9) it[i] = 0x7F.toByte() }
        assertRejected(huge)
    }

    @Test fun associatedDataBindsIterationsAndSalts() {
        val h = sample()
        val moreIterations = VaultKeyHeader(0, h.iterations + 1, h.salt, h.wrapPassphrase, h.recoverySalt, h.wrapRecovery, h.wrapBiometric)
        val otherSalt = VaultKeyHeader(0, h.iterations, ByteArray(32) { 9 }, h.wrapPassphrase, h.recoverySalt, h.wrapRecovery, h.wrapBiometric)
        assertFalse(h.aadPassphrase().contentEquals(moreIterations.aadPassphrase()))
        assertFalse(h.aadPassphrase().contentEquals(otherSalt.aadPassphrase()))
        assertFalse(h.aadPassphrase().contentEquals(h.aadRecovery()))
    }
}
