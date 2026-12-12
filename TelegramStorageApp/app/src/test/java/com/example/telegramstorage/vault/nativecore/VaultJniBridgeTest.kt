package com.example.telegramstorage.vault.nativecore

import com.example.telegramstorage.vault.VaultTamperException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

class VaultJniBridgeTest {

    @Test
    fun singleShotInteractionsZeroAllInputByteArraysImmediately() = runBlocking {
        val dispatcher = RecordingIoDispatcher()
        val backend = RecordingNativeBackend()

        VaultJniBridge(ioDispatcher = dispatcher, backend = backend).use { bridge ->
            val plain = byteArrayOf(1, 2, 3, 4)
            val vk1 = ByteArray(32) { 0x11 }
            val aad1 = "entry-1".toByteArray()
            val sealed = bridge.sealBlob(plain, vk1, aad1)
            assertAllZero("plain", plain)
            assertAllZero("vk1", vk1)
            assertAllZero("aad1", aad1)
            assertTrue(sealed.isNotEmpty())

            val sealedIn = byteArrayOf(9, 8, 7, 6)
            val vk2 = ByteArray(32) { 0x22 }
            val aad2 = "entry-2".toByteArray()
            val opened = bridge.openBlob(sealedIn, vk2, aad2)
            assertAllZero("sealedIn", sealedIn)
            assertAllZero("vk2", vk2)
            assertAllZero("aad2", aad2)
            assertTrue(opened.isNotEmpty())

            val fk = ByteArray(32) { 0x33 }
            val vk3 = ByteArray(32) { 0x44 }
            val aad3 = "entry-3".toByteArray()
            bridge.wrapFileKey(fk, vk3, aad3)
            assertAllZero("fk", fk)
            assertAllZero("vk3", vk3)
            assertAllZero("aad3", aad3)

            val wrapped = ByteArray(48) { 0x55 }
            val vk4 = ByteArray(32) { 0x66 }
            val aad4 = "entry-4".toByteArray()
            bridge.unwrapFileKey(wrapped, vk4, aad4)
            assertAllZero("wrapped", wrapped)
            assertAllZero("vk4", vk4)
            assertAllZero("aad4", aad4)

            val wrapKey1 = ByteArray(32) { 0x77 }
            val keyPlain = ByteArray(32) { 0x78 }
            val aad5 = "wrap-1".toByteArray()
            bridge.keyWrapSeal(wrapKey1, keyPlain, aad5)
            assertAllZero("wrapKey1", wrapKey1)
            assertAllZero("keyPlain", keyPlain)
            assertAllZero("aad5", aad5)

            val wrapKey2 = ByteArray(32) { 0x79 }
            val keySealed = ByteArray(60) { 0x7A }
            val aad6 = "wrap-2".toByteArray()
            bridge.keyWrapOpen(wrapKey2, keySealed, aad6)
            assertAllZero("wrapKey2", wrapKey2)
            assertAllZero("keySealed", keySealed)
            assertAllZero("aad6", aad6)

            val streamFileKey = ByteArray(32) { 0x1A }
            val streamHeader = ByteArray(40) { 0x2B }
            val streamAad = "stream-aad".toByteArray()
            bridge.deriveStreamKey(streamFileKey, streamHeader, streamAad)
            assertAllZero("streamFileKey", streamFileKey)
            assertAllZero("streamHeader", streamHeader)
            assertAllZero("streamAad", streamAad)

            val fileKeyEnc = ByteArray(32) { 0x3C }
            val fileAadEnc = "file-enc".toByteArray()
            bridge.encryptFile(File("/tmp/in.bin"), File("/tmp/out.enc"), fileKeyEnc, fileAadEnc)
            assertAllZero("fileKeyEnc", fileKeyEnc)
            assertAllZero("fileAadEnc", fileAadEnc)

            val fileKeyDec = ByteArray(32) { 0x4D }
            val fileAadDec = "file-dec".toByteArray()
            bridge.decryptFile(File("/tmp/out.enc"), File("/tmp/plain.bin"), fileKeyDec, fileAadDec)
            assertAllZero("fileKeyDec", fileKeyDec)
            assertAllZero("fileAadDec", fileAadDec)

            val passArgon = "correct-horse-battery".toByteArray()
            val saltArgon = ByteArray(16) { 0x5E }
            bridge.deriveKeyArgon2id(passArgon, saltArgon)
            assertAllZero("passArgon", passArgon)
            assertAllZero("saltArgon", saltArgon)

            val passPbkdf2 = "legacy-passphrase".toByteArray()
            val saltPbkdf2 = ByteArray(16) { 0x6F }
            bridge.deriveKeyPbkdf2Sha256(passPbkdf2, saltPbkdf2, iterations = 1000)
            assertAllZero("passPbkdf2", passPbkdf2)
            assertAllZero("saltPbkdf2", saltPbkdf2)

            val recoveryCode = "ABCD-EFGH-JKLM-NPQR".toByteArray()
            val recoverySalt = ByteArray(16) { 0x7B }
            bridge.deriveRecoveryKey(recoveryCode, recoverySalt)
            assertAllZero("recoveryCode", recoveryCode)
            assertAllZero("recoverySalt", recoverySalt)

            val pairing1 = "PAIRING-SECRET-1".toByteArray()
            bridge.createRemoteLockCommand(pairing1, nowMs = 1_700_000_000_000L)
            assertAllZero("pairing1", pairing1)

            val pairing2 = "PAIRING-SECRET-2".toByteArray()
            bridge.verifyRemoteLockCommand(pairing2, "LOCK-CMD", nowMs = 1_700_000_000_000L, notBeforeMs = 0L)
            assertAllZero("pairing2", pairing2)
        }

        assertEquals(14, dispatcher.dispatchCount.get())
        assertEquals(14, backend.callCount.get())
    }

    @Test
    fun closeWipesAllReturnedAndStreamingSessionByteArraysAndRejectsReuse() = runBlocking {
        val dispatcher = RecordingIoDispatcher()
        val backend = RecordingNativeBackend()

        lateinit var randomBuf: ByteArray
        lateinit var argonDerived: ByteArray
        lateinit var streamHeader: ByteArray
        lateinit var derivedStreamKey: ByteArray
        lateinit var encryptedSeg: ByteArray
        lateinit var decryptedSeg: ByteArray
        lateinit var recoveryCode: ByteArray
        lateinit var pairingCode: ByteArray
        lateinit var manuallyTracked: ByteArray

        val bridge = VaultJniBridge(ioDispatcher = dispatcher, backend = backend)
        bridge.use { active ->
            randomBuf = active.randomBytes(32)
            argonDerived = active.deriveKeyArgon2id("secret-pin".toByteArray(), ByteArray(16) { 1 })
            streamHeader = active.newStreamHeader()
            derivedStreamKey = active.deriveStreamKey(
                ByteArray(32) { 2 },
                streamHeader.copyOf(),
                "aad".toByteArray(),
            )
            val segPlain = byteArrayOf(10, 20, 30, 40)
            encryptedSeg = active.encryptSegment(derivedStreamKey, streamHeader, 0, true, segPlain)
            assertAllZero("segPlain immediately wiped", segPlain)
            // derivedStreamKey & streamHeader stay intact during the active session for subsequent segments
            assertFalse(derivedStreamKey.all { it == 0.toByte() })
            assertFalse(streamHeader.all { it == 0.toByte() })

            val segCipher = encryptedSeg.copyOf()
            decryptedSeg = active.decryptSegment(derivedStreamKey, streamHeader, 0, true, segCipher)
            assertAllZero("segCipher immediately wiped", segCipher)

            recoveryCode = active.generateRecoveryCodeBytes()
            pairingCode = active.newPairingCodeBytes()
            manuallyTracked = active.track(byteArrayOf(0x41, 0x42, 0x43))

            assertEquals("abc123.enc", active.generateVaultFilename())
            assertEquals("remotename0123456789abcd", active.randomRemoteName())
            assertEquals(4096L, active.paddedTargetSize(1234L))
            assertTrue(active.secureWipeFile(File("/tmp/temp.bin")))
            assertFalse(active.isClosed)
        }

        // After AutoCloseable.close(), every returned & tracked ByteArray is wiped via fill(0)
        assertTrue(bridge.isClosed)
        assertAllZero("randomBuf", randomBuf)
        assertAllZero("argonDerived", argonDerived)
        assertAllZero("streamHeader", streamHeader)
        assertAllZero("derivedStreamKey", derivedStreamKey)
        assertAllZero("encryptedSeg", encryptedSeg)
        assertAllZero("decryptedSeg", decryptedSeg)
        assertAllZero("recoveryCode", recoveryCode)
        assertAllZero("pairingCode", pairingCode)
        assertAllZero("manuallyTracked", manuallyTracked)

        // close() is idempotent
        bridge.close()

        // Using a closed bridge fails closed and still wipes any passed input buffer
        val postCloseSecret = byteArrayOf(7, 7, 7, 7)
        try {
            bridge.deriveKeyArgon2id(postCloseSecret, ByteArray(16) { 9 })
            fail("Expected IllegalStateException on closed VaultJniBridge")
        } catch (_: IllegalStateException) {
            assertAllZero("postCloseSecret wiped even when bridge is closed", postCloseSecret)
        }
    }

    @Test
    fun inputsAreStillZeroedWhenNativeCallThrows() = runBlocking {
        val dispatcher = RecordingIoDispatcher()
        val backend = RecordingNativeBackend(throwOnOpen = true)
        val secretKey = ByteArray(32) { 0x5A }
        val sealed = byteArrayOf(1, 2, 3, 4, 5)
        val aad = "tampered-entry".toByteArray()

        VaultJniBridge(ioDispatcher = dispatcher, backend = backend).use { bridge ->
            try {
                bridge.openBlob(sealed, secretKey, aad)
                fail("Expected VaultTamperException")
            } catch (_: VaultTamperException) {
                // Expected
            }
        }

        assertAllZero("secretKey wiped on native failure", secretKey)
        assertAllZero("sealed wiped on native failure", sealed)
        assertAllZero("aad wiped on native failure", aad)
    }

    @Test
    fun defaultDispatcherIsDispatchersIoAndExecutesOffCallerThread() = runBlocking {
        val callerThread = Thread.currentThread().name
        val executedThread = AtomicReference<String>()
        val backend = RecordingNativeBackend(onCall = {
            executedThread.set(Thread.currentThread().name)
        })

        VaultJniBridge(backend = backend).use { bridge ->
            assertEquals(Dispatchers.IO, bridge.dispatcher)
            val pass = "off-main-thread-pass".toByteArray()
            val salt = ByteArray(16) { 0x2A }
            bridge.deriveKeyArgon2id(pass, salt)
            assertAllZero("pass", pass)
            assertAllZero("salt", salt)
        }

        val workerName = executedThread.get()
        assertNotEquals("Native crypto must not run on caller thread", callerThread, workerName)
        assertTrue(
            "Expected Dispatchers.IO worker thread, got: $workerName",
            workerName.contains("DefaultDispatcher-worker"),
        )
    }

    @Test
    fun verifyRemoteLockCanReturnNullWhileWipingSecret() = runBlocking {
        val dispatcher = RecordingIoDispatcher()
        val backend = RecordingNativeBackend(returnNullVerify = true)
        val pairing = "INVALID-PAIRING".toByteArray()

        VaultJniBridge(ioDispatcher = dispatcher, backend = backend).use { bridge ->
            assertNull(bridge.verifyRemoteLockCommand(pairing, "BAD", 10L, 0L))
        }
        assertAllZero("pairing", pairing)
        assertEquals(1, dispatcher.dispatchCount.get())
    }

    private fun assertAllZero(label: String, bytes: ByteArray) {
        assertTrue(
            "Expected $label to be completely zeroed via fill(0)",
            bytes.all { it == 0.toByte() },
        )
    }

    private class RecordingIoDispatcher : CoroutineDispatcher() {
        val dispatchCount = AtomicInteger(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount.incrementAndGet()
            Dispatchers.IO.dispatch(context, block)
        }
    }

    private class RecordingNativeBackend(
        private val throwOnOpen: Boolean = false,
        private val returnNullVerify: Boolean = false,
        private val onCall: () -> Unit = {},
    ) : NativeVaultBackend {
        val callCount = AtomicInteger(0)

        private fun record() {
            callCount.incrementAndGet()
            onCall()
        }

        override fun requireLoaded() {}
        override fun randomBytes(len: Int): ByteArray { record(); return ByteArray(len) { 0x42 } }
        override fun randomRemoteName(): String { record(); return "remotename0123456789abcd" }
        override fun generateVaultFilename(): String { record(); return "abc123.enc" }
        override fun sealBlob(plain: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray { record(); return byteArrayOf(1, 2, 3) }
        override fun openBlob(sealed: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray {
            record()
            if (throwOnOpen) throw VaultTamperException("simulated tamper")
            return byteArrayOf(4, 5, 6)
        }
        override fun wrapFileKey(fileKey: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray { record(); return ByteArray(48) { 0x12 } }
        override fun unwrapFileKey(wrapped: ByteArray, vaultKey: ByteArray, aad: ByteArray): ByteArray { record(); return ByteArray(32) { 0x34 } }
        override fun keyWrapSeal(wrapKey: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray { record(); return ByteArray(60) { 0x56 } }
        override fun keyWrapOpen(wrapKey: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray { record(); return ByteArray(32) { 0x78 } }
        override fun newStreamHeader(): ByteArray { record(); return ByteArray(40) { 0x28 } }
        override fun deriveStreamKey(fileKey: ByteArray, header: ByteArray, aad: ByteArray): ByteArray { record(); return ByteArray(32) { 0x29 } }
        override fun encryptSegment(derivedKey: ByteArray, header: ByteArray, segmentIndex: Int, isLast: Boolean, plain: ByteArray): ByteArray {
            record(); return ByteArray(plain.size + 16) { 0x3A }
        }
        override fun decryptSegment(derivedKey: ByteArray, header: ByteArray, segmentIndex: Int, isLast: Boolean, cipher: ByteArray): ByteArray {
            record(); return ByteArray(16) { 0x3B }
        }
        override fun encryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long { record(); return 1024L }
        override fun decryptFile(inputPath: String, outputPath: String, fileKey: ByteArray, aad: ByteArray): Long { record(); return 1024L }
        override fun secureWipeFile(path: String): Boolean { record(); return true }
        override fun argon2id(password: ByteArray, salt: ByteArray, mCostKib: Int, tCost: Int, pCost: Int, dkLen: Int): ByteArray {
            record(); return ByteArray(dkLen) { 0x5C }
        }
        override fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int): ByteArray {
            record(); return ByteArray(dkLen) { 0x5D }
        }
        override fun generateRecoveryCodeBytes(): ByteArray { record(); return "ABCD-EFGH-JKLM-NPQR".toByteArray() }
        override fun deriveRecoveryKey(codeUtf8: ByteArray, salt: ByteArray): ByteArray { record(); return ByteArray(32) { 0x6E } }
        override fun paddedTargetSize(plainSize: Long): Long { record(); return 4096L }
        override fun newPairingCodeBytes(): ByteArray { record(); return "PAIRING-CODE-BYTES".toByteArray() }
        override fun createRemoteLockCommand(pairingCodeUtf8: ByteArray, nowMs: Long): String { record(); return "LOCK-SIGNED" }
        override fun verifyRemoteLockCommand(pairingCodeUtf8: ByteArray, command: String, nowMs: Long, notBeforeMs: Long): String? {
            record()
            return if (returnNullVerify) null else "nonce-ok"
        }
    }
}
