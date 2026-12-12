package com.example.telegramstorage.vault.keys

import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the real key logic with an in-memory header file, device secret and biometric key. */
class VaultKeyCoreTest {

    private class Rig {
        val store = MemoryHeaderStore()
        val device = TestDeviceSecret()
        val bio = TestBiometricGateway()

        /** A fresh manager over the same "disk" and "Keystore": what a process restart looks like. */
        fun core() = VaultKeyCore(store, device, bio, kdfIterations = 1_000)

        fun header() = VaultKeyHeader.decode(store.data!!)
    }

    private fun pass() = "correct horse battery".toCharArray()

    private suspend fun VaultKeyCore.setUpOk(): String = (setUp(pass()) as SetupResult.Success).recoveryCode

    private suspend fun VaultKeyCore.scanUnlock(rig: Rig): UnlockResult = unlockWithBiometric { rig.bio.scan(it) }

    // ---- Set up ----

    @Test fun setUpUnlocksStoresAHeaderAndReturnsTheRecoveryCode() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        assertFalse(core.isSetUp())

        val result = core.setUp(pass())
        assertTrue(result is SetupResult.Success)
        val code = (result as SetupResult.Success).recoveryCode
        assertTrue(Regex("^([0-9A-HJKMNP-TV-Z]{4}-){7}[0-9A-HJKMNP-TV-Z]{4}$").matches(code))
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
        assertTrue(core.isSetUp())
        assertEquals(VaultPolicy.KEY_BYTES, core.currentKey()!!.bytes().size)
        assertTrue(rig.store.exists())
        assertTrue(rig.device.exists())
        assertEquals(1_000, rig.header().iterations)
    }

    @Test fun theStoredHeaderRevealsNeitherTheCodeNorTheKeys() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        val code = core.setUpOk()
        val stored = rig.store.data!!
        val keyBytes = core.currentKey()!!.bytes()
        assertFalse(containsBytes(stored, code.toByteArray()))
        assertFalse(containsBytes(stored, code.replace("-", "").toByteArray()))
        assertFalse(containsBytes(stored, keyBytes))
        assertFalse(containsBytes(stored, "correct horse battery".toByteArray()))
    }

    @Test fun theRecoveryCodeOpensTheStoredRecoveryWrapAndNothingElseDoes() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        val code = core.setUpOk()
        val vaultKey = core.currentKey()!!.bytes()
        val header = rig.header()

        val recoveryKey = RecoveryCode.deriveKey(code, header.recoverySalt)!!
        assertArrayEquals(vaultKey, KeyWrap.open(recoveryKey, header.wrapRecovery, header.aadRecovery()))

        val wrongKey = RecoveryCode.deriveKey(RecoveryCode.generate(), header.recoverySalt)!!
        try {
            KeyWrap.open(wrongKey, header.wrapRecovery, header.aadRecovery())
            org.junit.Assert.fail("a wrong code must not open the wrap")
        } catch (expected: KeyWrapAuthException) {
        }
    }

    @Test fun shortPassphraseIsRefusedAndLeavesNothingBehind() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        assertTrue(core.setUp("short".toCharArray()) is SetupResult.Failure)
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        assertFalse(rig.store.exists())
        assertFalse(rig.device.exists())
    }

    @Test fun settingUpTwiceIsRefused() = runBlocking {
        val core = Rig().core()
        core.setUpOk()
        assertTrue(core.setUp(pass()) is SetupResult.AlreadySetUp)
    }

    @Test fun aFailedSaveLeavesNoKeystoreKeysAndNoVault() = runBlocking {
        val rig = Rig()
        rig.store.failSaves = true
        val core = rig.core()
        assertTrue(core.setUp(pass()) is SetupResult.Failure)
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        assertNull(core.currentKey())
        assertFalse(rig.device.exists())
        assertFalse(rig.bio.keyAlive)
    }

    @Test fun setUpWorksWithoutBiometricWhenNoneIsEnrolled() = runBlocking {
        val rig = Rig()
        rig.bio.enrolled = false
        val core = rig.core()
        assertTrue(core.setUp(pass()) is SetupResult.Success)
        assertFalse(core.biometricAvailable())
        assertEquals(0, rig.header().wrapBiometric.size)
    }

    @Test fun setUpSurvivesTheBiometricKeyFailing() = runBlocking {
        val rig = Rig()
        rig.bio.createFails = true
        val core = rig.core()
        assertTrue(core.setUp(pass()) is SetupResult.Success)
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
        assertFalse(core.biometricAvailable())
        assertFalse(rig.bio.keyAlive)
    }

    @Test fun recoveryHeaderRestoresOnANewPhoneWithRecoveryCodeAndPassphrase() = runBlocking {
        val sourceRig = Rig()
        val source = sourceRig.core()
        val recoveryCode = source.setUpOk()
        val expectedKey = source.currentKey()!!.bytes()
        val bundleHeader = source.exportRecoveryHeader()!!

        val newPhone = Rig().core()
        assertTrue(newPhone.restoreFromRecoveryHeader(bundleHeader, "new phone passphrase".toCharArray(), recoveryCode.toCharArray()) is UnlockResult.Success)
        assertArrayEquals(expectedKey, newPhone.currentKey()!!.bytes())
        newPhone.lock()
        assertTrue(newPhone.unlockWithPassphrase("new phone passphrase".toCharArray()) is UnlockResult.Success)
    }

    @Test fun recoveryHeaderRejectsAnIncorrectRecoveryCode() = runBlocking {
        val source = Rig().core()
        source.setUpOk()
        val header = source.exportRecoveryHeader()!!
        val newPhone = Rig().core()
        val result = newPhone.restoreFromRecoveryHeader(header, pass(), "not-a-valid-code".toCharArray())
        assertTrue(result is UnlockResult.Failure)
        assertEquals(VaultLockState.NOT_SET_UP, newPhone.state.value)
    }

    @Test fun recoveryHeaderCannotReplaceAWorkingVaultOnThisPhone() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        val code = core.setUpOk()
        val header = core.exportRecoveryHeader()!!
        assertTrue(core.restoreFromRecoveryHeader(header, pass(), code.toCharArray()) is UnlockResult.Failure)
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
    }

    @Test fun hardPanicCanBeRecoveredWithPreviouslyExportedHeader() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        val code = core.setUpOk()
        val header = core.exportRecoveryHeader()!!
        core.panic(hard = true)
        assertEquals(VaultLockState.PANICKED, core.state.value)
        assertTrue(core.restoreFromRecoveryHeader(header, pass(), code.toCharArray()) is UnlockResult.Success)
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
    }

    // ---- Lock and the handed-out key ----

    @Test fun currentKeyIsTheSameInstanceUntilLockThenItIsWiped() = runBlocking {
        val core = Rig().core()
        core.setUpOk()
        val first = core.currentKey()!!
        assertSame(first, core.currentKey())
        core.lock()
        assertTrue(first.isWiped)
        assertNull(core.currentKey())
        assertEquals(VaultLockState.LOCKED, core.state.value)
    }

    @Test fun lockIsSafeInEveryState() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.lock()
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        core.setUpOk()
        core.lock()
        core.lock()
        assertEquals(VaultLockState.LOCKED, core.state.value)
        core.panic(false)
        core.lock()
        assertEquals(VaultLockState.PANICKED, core.state.value)
    }

    // ---- Passphrase unlock ----

    @Test fun passphraseUnlocksAfterARestartWithTheSameKey() = runBlocking {
        val rig = Rig()
        val first = rig.core()
        first.setUpOk()
        val keyBytes = first.currentKey()!!.bytes()

        val restarted = rig.core()
        assertEquals(VaultLockState.LOCKED, restarted.state.value)
        assertNull(restarted.currentKey())
        assertTrue(restarted.unlockWithPassphrase(pass()) is UnlockResult.Success)
        assertEquals(VaultLockState.UNLOCKED, restarted.state.value)
        assertArrayEquals(keyBytes, restarted.currentKey()!!.bytes())
    }

    @Test fun wrongPassphraseStaysLocked() = runBlocking {
        val rig = Rig()
        rig.core().setUpOk()
        val core = rig.core()
        assertTrue(core.unlockWithPassphrase("not the passphrase".toCharArray()) is UnlockResult.WrongPassphrase)
        assertEquals(VaultLockState.LOCKED, core.state.value)
        assertNull(core.currentKey())
    }

    @Test fun unlockingWhenAlreadyUnlockedKeepsTheSameKeyInstance() = runBlocking {
        val core = Rig().core()
        core.setUpOk()
        val key = core.currentKey()!!
        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.Success)
        assertSame(key, core.currentKey())
        assertFalse(key.isWiped)
    }

    @Test fun unlockBeforeSetUpSaysNotSetUp() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.NotSetUp)
        assertTrue(core.scanUnlock(rig) is UnlockResult.NotSetUp)
    }

    @Test fun thePassphraseAloneIsNotEnoughWithoutThisPhonesDeviceSecret() = runBlocking {
        val rig = Rig()
        rig.core().setUpOk()

        // The key was destroyed (for example the Keystore was wiped): restore is needed.
        rig.device.destroy()
        val gone = rig.core().unlockWithPassphrase(pass())
        assertTrue(gone is UnlockResult.Failure)
        assertTrue((gone as UnlockResult.Failure).message.contains("Restore"))

        // A different device key (the header copied to another phone): the right passphrase fails.
        rig.device.create()
        assertTrue(rig.core().unlockWithPassphrase(pass()) is UnlockResult.WrongPassphrase)
    }

    @Test fun changePassphraseRewrapsMasterKeyWithoutChangingIt() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        val originalKey = core.currentKey()!!.bytes()
        val newPass = "rotated-vault-passphrase-2026".toCharArray()

        assertTrue(core.changePassphrase("wrong-current-pass".toCharArray(), newPass) is UnlockResult.WrongPassphrase)
        assertTrue(core.changePassphrase(pass(), "short".toCharArray()) is UnlockResult.Failure)
        assertTrue(core.changePassphrase(pass(), newPass) is UnlockResult.Success)

        core.lock()
        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.WrongPassphrase)
        assertTrue(core.unlockWithPassphrase(newPass) is UnlockResult.Success)
        assertArrayEquals(originalKey, core.currentKey()!!.bytes())
    }

    @Test fun changingTheIterationCountOnDiskDoesNotWeakenTheUnlock() = runBlocking {
        val rig = Rig()
        rig.core().setUpOk()
        val h = rig.header()
        val weakened = VaultKeyHeader(h.flags, 1, h.salt, h.wrapPassphrase, h.recoverySalt, h.wrapRecovery, h.wrapBiometric)
        rig.store.data = weakened.encode()
        assertTrue(rig.core().unlockWithPassphrase(pass()) is UnlockResult.WrongPassphrase)
    }

    @Test fun aDamagedHeaderIsStillSetUpAndNeverOffersANewSetUp() = runBlocking {
        val rig = Rig()
        rig.store.data = ByteArray(40) { 1 }
        val core = rig.core()
        assertEquals(VaultLockState.LOCKED, core.state.value)
        assertTrue(core.isSetUp())
        assertTrue(core.setUp(pass()) is SetupResult.AlreadySetUp)
        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.Failure)
        assertFalse(core.biometricAvailable())
        assertEquals(40, rig.store.data!!.size) // the damaged file was not overwritten
    }

    // ---- Biometric unlock ----

    @Test fun biometricUnlocksWithTheSameKey() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        val keyBytes = core.currentKey()!!.bytes()
        assertTrue(core.biometricAvailable())
        core.lock()
        assertTrue(core.scanUnlock(rig) is UnlockResult.Success)
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
        assertArrayEquals(keyBytes, core.currentKey()!!.bytes())
    }

    @Test fun biometricOutcomesMapToUnlockResults() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.lock()
        assertTrue(core.unlockWithBiometric { BiometricUnwrap.Cancelled } is UnlockResult.Cancelled)
        assertTrue(core.unlockWithBiometric { BiometricUnwrap.Unavailable } is UnlockResult.BiometricUnavailable)
        assertTrue(core.unlockWithBiometric { BiometricUnwrap.Failed("x") } is UnlockResult.Failure)
        assertTrue(core.unlockWithBiometric { BiometricUnwrap.Success(ByteArray(5)) } is UnlockResult.Failure)
        assertEquals(VaultLockState.LOCKED, core.state.value)
        assertNull(core.currentKey())
    }

    @Test fun noStrongBiometricMeansUnavailableWithoutShowingAPrompt() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.lock()
        rig.bio.enrolled = false
        val result = core.unlockWithBiometric { org.junit.Assert.fail("the prompt must not be shown"); BiometricUnwrap.Cancelled }
        assertTrue(result is UnlockResult.BiometricUnavailable)
        assertFalse(core.biometricAvailable())
    }

    @Test fun aNewEnrollmentKillsBiometricAndAPassphraseUnlockBringsItBack() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.lock()
        rig.bio.invalidated = true // a new fingerprint was enrolled
        assertFalse(core.biometricAvailable())

        assertTrue(core.scanUnlock(rig) is UnlockResult.BiometricUnavailable)
        assertEquals(0, rig.header().wrapBiometric.size)
        assertFalse(rig.bio.keyAlive)
        assertEquals(VaultLockState.LOCKED, core.state.value)

        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.Success)
        assertTrue(core.biometricAvailable())
        core.lock()
        assertTrue(core.scanUnlock(rig) is UnlockResult.Success)
    }

    @Test fun biometricEnrolledAfterSetUpIsArmedByTheNextPassphraseUnlock() = runBlocking {
        val rig = Rig()
        rig.bio.enrolled = false
        val core = rig.core()
        core.setUpOk()
        core.lock()
        assertFalse(core.biometricAvailable())

        rig.bio.enrolled = true
        assertTrue(core.unlockWithPassphrase(pass()) is UnlockResult.Success)
        assertTrue(core.biometricAvailable())
        core.lock()
        assertTrue(core.scanUnlock(rig) is UnlockResult.Success)
    }

    // ---- Panic ----

    @Test fun softPanicWipesTheKeyAndTheBiometricButThePassphraseStillWorks() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        val handedOut = core.currentKey()!!

        core.panic(hard = false)
        assertEquals(VaultLockState.PANICKED, core.state.value)
        assertTrue(handedOut.isWiped)
        assertNull(core.currentKey())
        assertFalse(core.biometricAvailable())
        assertFalse(rig.bio.keyAlive)
        assertTrue(rig.device.exists())
        assertTrue(core.scanUnlock(rig) is UnlockResult.BiometricUnavailable)

        // It survives a restart.
        val restarted = rig.core()
        assertEquals(VaultLockState.PANICKED, restarted.state.value)
        assertTrue(restarted.scanUnlock(rig) is UnlockResult.BiometricUnavailable)

        // The passphrase ends panic mode; the biometric stays off for good.
        assertTrue(restarted.unlockWithPassphrase(pass()) is UnlockResult.Success)
        assertEquals(VaultLockState.UNLOCKED, restarted.state.value)
        assertFalse(rig.header().panicked)
        assertTrue(rig.header().biometricRevoked)
        restarted.lock()
        assertEquals(VaultLockState.LOCKED, restarted.state.value)
        assertFalse(restarted.biometricAvailable())
        assertFalse(rig.bio.keyAlive)
        assertEquals(VaultLockState.LOCKED, rig.core().state.value)
        assertFalse(rig.core().biometricAvailable())
    }

    @Test fun hardPanicAlsoDestroysTheDeviceSecretSoThePassphraseNoLongerOpensIt() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.panic(hard = true)
        assertEquals(VaultLockState.PANICKED, core.state.value)
        assertFalse(rig.device.exists())
        assertTrue(rig.header().deviceSecretWiped)

        val result = rig.core().unlockWithPassphrase(pass())
        assertTrue(result is UnlockResult.Failure)
        assertEquals(VaultLockState.PANICKED, rig.core().state.value)
    }

    @Test fun panicBeforeSetUpDoesNothing() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.panic(hard = true)
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        assertFalse(rig.store.exists())
    }

    @Test fun panicCarriesOnPastFailingSteps() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        rig.bio.deleteThrows = true
        rig.store.failSaves = true

        core.panic(hard = true) // must not throw

        assertEquals(VaultLockState.PANICKED, core.state.value)
        assertNull(core.currentKey())
        assertFalse(rig.device.exists()) // still destroyed although the biometric delete and the save failed
        assertFalse(core.biometricAvailable()) // in-memory header already says revoked and empty
    }

    @Test fun anUnlockThatFinishesAfterAPanicIsRefused() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.lock()
        rig.device.onMac = {
            rig.device.onMac = null
            runBlocking { core.panic(hard = false) }
        }

        val result = core.unlockWithPassphrase(pass())

        assertTrue(result is UnlockResult.Failure)
        assertEquals(VaultLockState.PANICKED, core.state.value)
        assertNull(core.currentKey())
    }

    @Test fun aSetUpThatFinishesAfterAPanicIsRefusedAndCleansUp() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        rig.device.onMac = {
            rig.device.onMac = null
            runBlocking { core.panic(hard = false) }
        }

        val result = core.setUp(pass())

        assertTrue(result is SetupResult.Failure)
        assertEquals(VaultLockState.NOT_SET_UP, core.state.value)
        assertNull(core.currentKey())
        assertFalse(rig.store.exists())
        assertFalse(rig.device.exists())
        assertFalse(rig.bio.keyAlive)
    }

    @Test fun anUnlockThatFinishesAfterALockIsRefused() = runBlocking {
        val rig = Rig()
        val core = rig.core()
        core.setUpOk()
        core.lock()
        rig.device.onMac = {
            rig.device.onMac = null
            core.lock()
        }

        val result = core.unlockWithPassphrase(pass())

        assertTrue(result is UnlockResult.Failure)
        assertEquals(VaultLockState.LOCKED, core.state.value)
        assertNull(core.currentKey())
    }

    @Test fun restoreSucceedsWhenLocalHeaderIsDamagedAndUsesFreshSalt() = runBlocking {
        val sourceRig = Rig()
        val source = sourceRig.core()
        val code = source.setUpOk()
        val exported = source.exportRecoveryHeader()!!
        val oldSalt = sourceRig.header().salt

        val brokenRig = Rig()
        brokenRig.store.data = ByteArray(24) { 9 }
        val core = VaultKeyCore(brokenRig.store, brokenRig.device, brokenRig.bio, kdfIterations = 2_000)
        assertTrue(core.restoreFromRecoveryHeader(exported, pass(), code.toCharArray()) is UnlockResult.Success)
        assertEquals(VaultLockState.UNLOCKED, core.state.value)
        assertEquals(2_000, brokenRig.header().iterations)
        assertFalse(brokenRig.header().salt.contentEquals(oldSalt))
    }
}
