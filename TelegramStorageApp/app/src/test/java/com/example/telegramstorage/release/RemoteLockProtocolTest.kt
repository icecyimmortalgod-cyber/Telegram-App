package com.example.telegramstorage.release

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteLockProtocolTest {
    @Test
    fun signedCommandVerifiesForTheMatchingPairingCode() {
        val code = RemoteLockProtocol.newPairingCode()
        val now = 1_800_000_000_000L
        val command = RemoteLockProtocol.createCommand(code, now)

        val verified = RemoteLockProtocol.verify(code, command, now = now, notBefore = now - 1_000L)

        assertNotNull(verified)
        assertEquals(now, verified!!.first)
    }

    @Test
    fun commandDoesNotVerifyWithAnotherPairingCode() {
        val commandCode = RemoteLockProtocol.newPairingCode()
        val otherCode = RemoteLockProtocol.newPairingCode()
        val now = 1_800_000_000_000L

        val command = RemoteLockProtocol.createCommand(commandCode, now)

        assertNull(RemoteLockProtocol.verify(otherCode, command, now = now))
    }

    @Test
    fun staleAndFutureCommandsAreRejected() {
        val code = RemoteLockProtocol.newPairingCode()
        val now = 1_800_000_000_000L
        val stale = RemoteLockProtocol.createCommand(code, now - 10 * 60 * 1000L)
        val future = RemoteLockProtocol.createCommand(code, now + 10 * 60 * 1000L)

        assertNull(RemoteLockProtocol.verify(code, stale, now = now, notBefore = now))
        assertNull(RemoteLockProtocol.verify(code, future, now = now, notBefore = 0L))
    }

    @Test
    fun alteredCommandIsRejected() {
        val code = RemoteLockProtocol.newPairingCode()
        val now = 1_800_000_000_000L
        val command = RemoteLockProtocol.createCommand(code, now)
        val altered = command.replaceFirst(":$now:", ":${now + 1}:")

        assertNull(RemoteLockProtocol.verify(code, altered, now = now))
    }
}
