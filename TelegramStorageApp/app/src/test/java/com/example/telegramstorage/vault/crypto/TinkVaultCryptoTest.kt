package com.example.telegramstorage.vault.crypto

import com.example.telegramstorage.vault.FileKey
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultPolicy
import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.vaultAad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays
import java.util.Random

/**
 * JVM tests for the real crypto engine (Tink on the desktop JCE here, Conscrypt on a phone).
 *
 * Layout numbers used below come from Tink's AES256_GCM_HKDF_1MB format: a 40-byte header
 * (1 length byte + 32 byte salt + 7 byte nonce prefix), every segment carries a 16-byte tag, the
 * first segment is [segment] bytes including the header.
 */
class TinkVaultCryptoTest {

    private val crypto = RustVaultCrypto()
    private val aad = vaultAad("entry-1")

    private val segment = VaultCryptoFormat.STREAM_SEGMENT_BYTES
    private val tag = VaultCryptoFormat.GCM_TAG_BYTES
    private val header = 1 + VaultPolicy.KEY_BYTES + 7

    /** Plaintext that exactly fills the first segment. */
    private val firstCapacity = segment - header - tag

    /** Plaintext that exactly fills every later segment. */
    private val laterCapacity = segment - tag

    // ---------------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------------

    private fun data(size: Int, seed: Long = 1L): ByteArray = ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun encrypt(plain: ByteArray, key: FileKey, forAad: ByteArray = aad): ByteArray = runBlocking {
        val out = ByteArrayOutputStream()
        val count = crypto.encryptStream(ByteArrayInputStream(plain), out, key, forAad)
        assertEquals("encryptStream must return the plaintext byte count", plain.size.toLong(), count)
        out.toByteArray()
    }

    private fun decrypt(cipher: ByteArray, key: FileKey, forAad: ByteArray = aad): ByteArray =
        crypto.decryptingStream(ByteArrayInputStream(cipher), key, forAad).use { it.readBytes() }

    private fun flip(bytes: ByteArray, position: Int): ByteArray {
        val copy = bytes.copyOf()
        copy[position] = (copy[position].toInt() xor 0x01).toByte()
        return copy
    }

    private fun assertTamper(what: String, block: () -> Unit) {
        try {
            block()
        } catch (expected: VaultTamperException) {
            return
        }
        fail("Expected VaultTamperException for: $what")
    }

    private inline fun <reified T : Throwable> assertThrowsType(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw e
        }
        fail("Expected ${T::class.java.simpleName} for: $what")
    }

    private fun vaultKey(seed: Int = 1) = VaultKey(ByteArray(VaultPolicy.KEY_BYTES) { (it * 7 + seed).toByte() })

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    // ---------------------------------------------------------------------------------------------
    // streaming: round trips
    // ---------------------------------------------------------------------------------------------

    @Test fun emptyFileRoundTrips() {
        val key = crypto.newFileKey()
        val cipher = encrypt(ByteArray(0), key)
        assertTrue("an empty file still has a header and a tag", cipher.isNotEmpty())
        assertEquals(0, decrypt(cipher, key).size)
    }

    @Test fun oneByteRoundTrips() {
        val key = crypto.newFileKey()
        val plain = byteArrayOf(42)
        assertArrayEquals(plain, decrypt(encrypt(plain, key), key))
    }

    @Test fun exactlyOneSegmentRoundTrips() {
        val key = crypto.newFileKey()
        val plain = data(firstCapacity)
        assertArrayEquals(plain, decrypt(encrypt(plain, key), key))
    }

    @Test fun manySegmentsRoundTrip() {
        val key = crypto.newFileKey()
        val plain = data(3 * segment + 12_345)
        assertArrayEquals(plain, decrypt(encrypt(plain, key), key))
    }

    @Test fun roundTripAroundEverySegmentBoundary() {
        val key = crypto.newFileKey()
        val sizes = listOf(
            0, 1, 15, 16, 17, 4096,
            firstCapacity - 1, firstCapacity, firstCapacity + 1,
            firstCapacity + laterCapacity - 1, firstCapacity + laterCapacity, firstCapacity + laterCapacity + 1,
            firstCapacity + 2 * laterCapacity, 3 * segment + 12_345,
        )
        for (size in sizes) {
            val plain = data(size, size.toLong())
            assertArrayEquals("size $size", plain, decrypt(encrypt(plain, key), key))
        }
    }

    /** Pins the Tink layout the NOTES.md format description relies on. */
    @Test fun ciphertextLayoutMatchesTheDocumentedFormat() {
        val key = crypto.newFileKey()
        assertEquals(header + tag, encrypt(ByteArray(0), key).size)
        assertEquals("exactly one segment", segment, encrypt(data(firstCapacity), key).size)
        assertEquals("one byte spills into a second segment", segment + 1 + tag, encrypt(data(firstCapacity + 1), key).size)
        assertEquals("exactly two segments", 2 * segment, encrypt(data(firstCapacity + laterCapacity), key).size)
    }

    @Test fun readingOneByteAtATimeGivesTheSameData() {
        val key = crypto.newFileKey()
        val plain = data(2 * segment + 5)
        val cipher = encrypt(plain, key)
        val out = ByteArrayOutputStream()
        crypto.decryptingStream(ByteArrayInputStream(cipher), key, aad).use { stream ->
            while (true) {
                val b = stream.read()
                if (b < 0) break
                out.write(b)
            }
        }
        assertArrayEquals(plain, out.toByteArray())
    }

    @Test fun readingWithOddBufferSizesGivesTheSameData() {
        val key = crypto.newFileKey()
        val plain = data(segment + 999)
        val cipher = encrypt(plain, key)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(7_777)
        crypto.decryptingStream(ByteArrayInputStream(cipher), key, aad).use { stream ->
            while (true) {
                val n = stream.read(buffer, 0, buffer.size)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
        assertArrayEquals(plain, out.toByteArray())
    }

    @Test fun ciphertextHidesPlaintextAndIsDifferentEveryTime() {
        val key = crypto.newFileKey()
        val plain = data(1000)
        val first = encrypt(plain, key)
        val second = encrypt(plain, key)
        assertFalse("same key and data must still give different ciphertext (random salt)", first.contentEquals(second))
        assertFalse(contains(first, plain.copyOfRange(0, 32)))
    }

    @Test fun streamsAreNotClosedByEncryptStreamAndOutputIsFlushed() {
        val key = crypto.newFileKey()
        var inputClosed = false
        var outputClosed = false
        var flushed = false
        val input = object : ByteArrayInputStream(data(100)) {
            override fun close() {
                inputClosed = true
            }
        }
        val output = object : ByteArrayOutputStream() {
            override fun close() {
                outputClosed = true
            }

            override fun flush() {
                flushed = true
            }
        }
        runBlocking { crypto.encryptStream(input, output, key, aad) }
        assertFalse("input must stay open", inputClosed)
        assertFalse("output must stay open", outputClosed)
        assertTrue("output must be flushed", flushed)
        assertTrue(output.size() > 0)
    }

    @Test fun encryptStreamStopsWhenTheCoroutineIsCancelled() {
        val key = crypto.newFileKey()
        val endless = object : InputStream() {
            override fun read(): Int = 0

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                Arrays.fill(b, off, off + len, 0)
                return len
            }
        }
        val sink = object : OutputStream() {
            override fun write(b: Int) {}

            override fun write(b: ByteArray, off: Int, len: Int) {}
        }
        runBlocking {
            val job = launch(Dispatchers.Default) { crypto.encryptStream(endless, sink, key, aad) }
            delay(100)
            withTimeout(10_000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        }
    }

    @Test fun aSourceThatFailsWhileEncryptingKeepsItsOwnException() {
        val key = crypto.newFileKey()
        val input = FailingInputStream(data(5000), failAt = 1000)
        assertThrowsType<IOException>("source failure") {
            runBlocking { crypto.encryptStream(input, ByteArrayOutputStream(), key, aad) }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // streaming: tamper, truncate, wrong key, swapped aad
    // ---------------------------------------------------------------------------------------------

    @Test fun anyFlippedByteInASingleSegmentFileIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(1000), key)
        val positions = listOf(0, 1, 16, 32, header - 1, header, header + 1, cipher.size / 2, cipher.size - tag, cipher.size - 1)
        for (position in positions) {
            assertTamper("flip at $position") { decrypt(flip(cipher, position), key) }
        }
    }

    @Test fun everyByteOfAShortFileIsProtected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(20), key)
        for (position in cipher.indices) {
            assertTamper("flip at $position of ${cipher.size}") { decrypt(flip(cipher, position), key) }
        }
    }

    @Test fun aFlippedByteInALaterSegmentIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(3 * segment + 5), key)
        val positions = listOf(segment - 1, segment, segment + 100, 2 * segment + 7, 3 * segment, cipher.size - 1)
        for (position in positions) {
            assertTamper("flip at $position") { decrypt(flip(cipher, position), key) }
        }
    }

    @Test fun truncationIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(1000), key)
        val cuts = listOf(0, 1, 16, header - 1, header, header + 1, cipher.size - tag, cipher.size - 1)
        for (cut in cuts) {
            assertTamper("cut to $cut of ${cipher.size}") { decrypt(cipher.copyOf(cut), key) }
        }
    }

    @Test fun truncationOfAnEmptyFileIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(ByteArray(0), key)
        for (cut in 0 until cipher.size) {
            assertTamper("cut empty-file ciphertext to $cut") { decrypt(cipher.copyOf(cut), key) }
        }
    }

    @Test fun truncationOfAMultiSegmentFileIsDetectedEvenOnASegmentBoundary() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(2 * segment + 777), key)
        val cuts = listOf(segment, segment + 1, 2 * segment, cipher.size - 17, cipher.size - 1)
        for (cut in cuts) {
            assertTamper("cut to $cut of ${cipher.size}") { decrypt(cipher.copyOf(cut), key) }
        }
    }

    @Test fun truncationOfAnExactlyFullLastSegmentIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(firstCapacity + laterCapacity), key) // exactly two full segments
        assertEquals(2 * segment, cipher.size)
        assertTamper("dropped the whole last segment") { decrypt(cipher.copyOf(segment), key) }
    }

    @Test fun extraBytesAtTheEndAreDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(1000), key)
        assertTamper("one extra byte") { decrypt(cipher + byteArrayOf(0), key) }
        assertTamper("a whole extra segment") { decrypt(cipher + ByteArray(segment), key) }
        val full = encrypt(data(firstCapacity), key)
        assertTamper("extra tag-sized tail after a full segment") { decrypt(full + ByteArray(tag), key) }
    }

    @Test fun emptyAndGarbageInputAreDetected() {
        val key = crypto.newFileKey()
        assertTamper("empty input") { decrypt(ByteArray(0), key) }
        assertTamper("zeros") { decrypt(ByteArray(500), key) }
        assertTamper("random bytes") { decrypt(data(500, 99), key) }
        assertTamper("tiny input") { decrypt(byteArrayOf(1, 2, 3), key) }
    }

    @Test fun wrongKeyIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(1000), key)
        assertTamper("other random key") { decrypt(cipher, crypto.newFileKey()) }
        // Guards against a key that is silently zeroed before Tink uses it: if that happened,
        // encryption and decryption would both use an all-zero key and this would succeed.
        assertTamper("all-zero key") { decrypt(cipher, FileKey(ByteArray(VaultPolicy.KEY_BYTES))) }
        val multi = encrypt(data(2 * segment), key)
        assertTamper("other key, multi segment") { decrypt(multi, crypto.newFileKey()) }
    }

    @Test fun swappedAadIsDetected() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(1000), key, vaultAad("entry-A"))
        assertArrayEquals(data(1000), decrypt(cipher, key, vaultAad("entry-A")))
        assertTamper("other entry id") { decrypt(cipher, key, vaultAad("entry-B")) }
        assertTamper("prefix of the id") { decrypt(cipher, key, vaultAad("entry-")) }
        assertTamper("id with a suffix") { decrypt(cipher, key, vaultAad("entry-A0")) }
        assertTamper("empty aad") { decrypt(cipher, key, ByteArray(0)) }
    }

    @Test fun emptyAadIsAValidBindingToo() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(100), key, ByteArray(0))
        assertArrayEquals(data(100), decrypt(cipher, key, ByteArray(0)))
        assertTamper("non-empty aad") { decrypt(cipher, key, vaultAad("x")) }
    }

    @Test fun aFileMovedToAnotherEntryIsRefused() {
        val key = crypto.newFileKey()
        val cipherOfA = encrypt(data(5000, 1), key, vaultAad("entry-A"))
        // The attacker re-labels the remote file so that entry B points at A's ciphertext.
        assertTamper("A's ciphertext opened as entry B") { decrypt(cipherOfA, key, vaultAad("entry-B")) }
    }

    @Test fun afterATamperFailureTheStreamKeepsFailing() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(3 * segment), key)
        val bad = flip(cipher, 2 * segment + 10) // third segment
        val stream = crypto.decryptingStream(ByteArrayInputStream(bad), key, aad)
        val buffer = ByteArray(64 * 1024)
        var failed = false
        try {
            while (stream.read(buffer) >= 0) {
                // keep reading until the bad segment is reached
            }
        } catch (expected: VaultTamperException) {
            failed = true
        }
        assertTrue("the damaged segment must raise VaultTamperException", failed)
        assertTamper("second read after the failure") { stream.read(buffer) }
        assertTamper("single-byte read after the failure") { stream.read() }
        stream.close()
    }

    @Test fun aBrokenSourceIsNotReportedAsTampering() {
        val key = crypto.newFileKey()
        val cipher = encrypt(data(3 * segment), key)
        val stream = crypto.decryptingStream(FailingInputStream(cipher, failAt = segment + 10), key, aad)
        try {
            stream.readBytes()
            fail("The broken source must surface as an exception")
        } catch (e: VaultTamperException) {
            fail("An I/O failure of the source is not tampering")
        } catch (e: IOException) {
            assertEquals("network down", e.message)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // streaming: key handling
    // ---------------------------------------------------------------------------------------------

    @Test fun decryptingStreamKeepsWorkingAfterTheFileKeyIsWiped() {
        val key = crypto.newFileKey()
        val plain = data(2 * segment + 3)
        val cipher = encrypt(plain, key)
        val stream = crypto.decryptingStream(ByteArrayInputStream(cipher), key, aad)
        key.wipe()
        assertArrayEquals(plain, stream.use { it.readBytes() })
    }

    @Test fun aWipedKeyMeansLockedNotTampered() {
        val fileKey = crypto.newFileKey()
        fileKey.wipe()
        val wipedVault = vaultKey()
        val wrapped = crypto.wrapFileKey(crypto.newFileKey(), wipedVault, aad)
        wipedVault.wipe()

        assertThrowsType<VaultLockedException>("encryptStream with wiped key") {
            runBlocking { crypto.encryptStream(ByteArrayInputStream(ByteArray(3)), ByteArrayOutputStream(), fileKey, aad) }
        }
        assertThrowsType<VaultLockedException>("decryptingStream with wiped key") {
            crypto.decryptingStream(ByteArrayInputStream(ByteArray(100)), fileKey, aad)
        }
        assertThrowsType<VaultLockedException>("wrapFileKey with wiped vault key") {
            crypto.wrapFileKey(crypto.newFileKey(), wipedVault, aad)
        }
        assertThrowsType<VaultLockedException>("unwrapFileKey with wiped vault key") {
            crypto.unwrapFileKey(wrapped, wipedVault, aad)
        }
        assertThrowsType<VaultLockedException>("sealBlob with wiped vault key") {
            crypto.sealBlob(ByteArray(3), wipedVault, aad)
        }
        assertThrowsType<VaultLockedException>("openBlob with wiped vault key, even for junk data") {
            crypto.openBlob(ByteArray(3), wipedVault, aad)
        }
    }

    @Test fun keysOfTheWrongSizeAreRejectedAsProgrammingErrors() {
        assertThrowsType<IllegalArgumentException>("16-byte vault key") {
            crypto.sealBlob(ByteArray(3), VaultKey(ByteArray(16)), aad)
        }
        assertThrowsType<IllegalArgumentException>("16-byte file key") {
            crypto.decryptingStream(ByteArrayInputStream(ByteArray(100)), FileKey(ByteArray(16)), aad)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // wrapFileKey / unwrapFileKey
    // ---------------------------------------------------------------------------------------------

    @Test fun wrappedFileKeyRoundTrips() {
        val vault = vaultKey()
        val fileKey = crypto.newFileKey()
        val wrapped = crypto.wrapFileKey(fileKey, vault, aad)
        assertEquals("version + nonce + 32-byte key + tag", 1 + 12 + VaultPolicy.KEY_BYTES + 16, wrapped.size)
        assertFalse(contains(wrapped, fileKey.bytes()))
        assertArrayEquals(fileKey.bytes(), crypto.unwrapFileKey(wrapped, vault, aad).bytes())
    }

    @Test fun wrappingTwiceGivesDifferentBytes() {
        val vault = vaultKey()
        val fileKey = crypto.newFileKey()
        assertFalse(crypto.wrapFileKey(fileKey, vault, aad).contentEquals(crypto.wrapFileKey(fileKey, vault, aad)))
    }

    @Test fun unwrappedKeyDecryptsTheFile() {
        val vault = vaultKey()
        val fileKey = crypto.newFileKey()
        val plain = data(segment + 321)
        val cipher = encrypt(plain, fileKey)
        val wrapped = crypto.wrapFileKey(fileKey, vault, aad)
        fileKey.wipe()
        val restored = crypto.unwrapFileKey(wrapped, vault, aad)
        assertArrayEquals(plain, decrypt(cipher, restored))
    }

    @Test fun unwrapFailsForWrongVaultKeyWrongAadAndAnyChange() {
        val vault = vaultKey(1)
        val wrapped = crypto.wrapFileKey(crypto.newFileKey(), vault, vaultAad("entry-A"))
        assertTamper("wrong vault key") { crypto.unwrapFileKey(wrapped, vaultKey(2), vaultAad("entry-A")) }
        assertTamper("swapped aad") { crypto.unwrapFileKey(wrapped, vault, vaultAad("entry-B")) }
        assertTamper("empty aad") { crypto.unwrapFileKey(wrapped, vault, ByteArray(0)) }
        for (position in wrapped.indices) {
            assertTamper("flip $position") { crypto.unwrapFileKey(flip(wrapped, position), vault, vaultAad("entry-A")) }
        }
        for (cut in 0 until wrapped.size) {
            assertTamper("cut to $cut") { crypto.unwrapFileKey(wrapped.copyOf(cut), vault, vaultAad("entry-A")) }
        }
        assertTamper("extra byte") { crypto.unwrapFileKey(wrapped + byteArrayOf(0), vault, vaultAad("entry-A")) }
    }

    @Test fun aWrappedKeyAndASealedBlobCannotBeSwapped() {
        val vault = vaultKey()
        val sameAad = vaultAad("entry-A")
        val blobWithKeySizedContent = crypto.sealBlob(ByteArray(VaultPolicy.KEY_BYTES) { 5 }, vault, sameAad)
        assertTamper("a sealed blob offered as a wrapped file key") { crypto.unwrapFileKey(blobWithKeySizedContent, vault, sameAad) }
        val wrapped = crypto.wrapFileKey(crypto.newFileKey(), vault, sameAad)
        assertTamper("a wrapped file key offered as a blob") { crypto.openBlob(wrapped, vault, sameAad) }
    }

    @Test fun wrappedKeyAndFileStreamAreAlsoSeparatedFromEachOther() {
        // Same key bytes, same aad: a file stream must not decrypt as a blob or vice versa.
        val keyBytes = ByteArray(VaultPolicy.KEY_BYTES) { 9 }
        val asVaultKey = VaultKey(keyBytes)
        val asFileKey = FileKey(keyBytes)
        val sealed = crypto.sealBlob(data(100), asVaultKey, aad)
        assertTamper("sealed blob read as a file stream") { decrypt(sealed, asFileKey) }
        val stream = encrypt(data(100), asFileKey)
        assertTamper("file stream read as a sealed blob") { crypto.openBlob(stream, asVaultKey, aad) }
    }

    // ---------------------------------------------------------------------------------------------
    // sealBlob / openBlob
    // ---------------------------------------------------------------------------------------------

    @Test fun blobRoundTrips() {
        val vault = vaultKey()
        for (size in listOf(0, 1, 100, 100_000, 1_048_576)) {
            val plain = data(size, size.toLong())
            val sealed = crypto.sealBlob(plain, vault, aad)
            assertEquals(1 + 12 + size + 16, sealed.size)
            assertArrayEquals("size $size", plain, crypto.openBlob(sealed, vault, aad))
        }
    }

    @Test fun sealingTheSameBlobTwiceGivesDifferentBytes() {
        val vault = vaultKey()
        val plain = data(100)
        assertFalse(crypto.sealBlob(plain, vault, aad).contentEquals(crypto.sealBlob(plain, vault, aad)))
    }

    @Test fun sealBlobDoesNotChangeItsInputs() {
        val vault = vaultKey()
        val plain = data(100)
        val copy = plain.copyOf()
        val aadCopy = aad.copyOf()
        crypto.sealBlob(plain, vault, aad)
        assertArrayEquals(copy, plain)
        assertArrayEquals(aadCopy, aad)
    }

    @Test fun blobFailsForWrongKeyAndSwappedAad() {
        val sealed = crypto.sealBlob(data(100), vaultKey(1), vaultAad("list"))
        assertTamper("wrong key") { crypto.openBlob(sealed, vaultKey(2), vaultAad("list")) }
        assertTamper("swapped aad") { crypto.openBlob(sealed, vaultKey(1), vaultAad("snapshot")) }
        assertTamper("empty aad") { crypto.openBlob(sealed, vaultKey(1), ByteArray(0)) }
    }

    @Test fun everyByteOfASealedBlobIsProtected() {
        val vault = vaultKey()
        val sealed = crypto.sealBlob(data(10), vault, aad)
        for (position in sealed.indices) {
            assertTamper("flip $position") { crypto.openBlob(flip(sealed, position), vault, aad) }
        }
    }

    @Test fun truncatedAndExtendedBlobsAreDetected() {
        val vault = vaultKey()
        val sealed = crypto.sealBlob(data(10), vault, aad)
        for (cut in 0 until sealed.size) {
            assertTamper("cut to $cut") { crypto.openBlob(sealed.copyOf(cut), vault, aad) }
        }
        assertTamper("extra byte") { crypto.openBlob(sealed + byteArrayOf(0), vault, aad) }
        assertTamper("a different version byte") {
            val other = sealed.copyOf()
            other[0] = 2
            crypto.openBlob(other, vault, aad)
        }
    }

    @Test fun sealedEmptyBlobCannotBeEmptied() {
        val vault = vaultKey()
        val sealed = crypto.sealBlob(ByteArray(0), vault, aad)
        assertEquals(VaultCryptoFormat.MIN_SEALED_BYTES, sealed.size)
        assertEquals(0, crypto.openBlob(sealed, vault, aad).size)
        assertTamper("flipped tag of an empty blob") { crypto.openBlob(flip(sealed, sealed.size - 1), vault, aad) }
    }

    // ---------------------------------------------------------------------------------------------
    // names and keys
    // ---------------------------------------------------------------------------------------------

    @Test fun remoteNamesHaveTheRightLengthAndAlphabet() {
        val pattern = Regex("^[a-z0-9]{${VaultPolicy.REMOTE_NAME_LENGTH}}$")
        repeat(2_000) {
            val name = crypto.randomRemoteName()
            assertEquals(VaultPolicy.REMOTE_NAME_LENGTH, name.length)
            assertTrue("bad name: no extension, only a-z and 0-9", pattern.matches(name))
        }
    }

    @Test fun remoteNamesAreUnique() {
        val names = HashSet<String>()
        repeat(20_000) { assertTrue("duplicate remote name", names.add(crypto.randomRemoteName())) }
    }

    @Test fun remoteNamesUseTheWholeAlphabet() {
        val seen = HashSet<Char>()
        repeat(2_000) { crypto.randomRemoteName().forEach { seen.add(it) } }
        assertEquals(VaultCryptoFormat.NAME_ALPHABET.toSet(), seen)
    }

    @Test fun fileKeysAreRandom256BitKeys() {
        val seen = HashSet<String>()
        repeat(1_000) {
            val bytes = crypto.newFileKey().bytes()
            assertEquals(VaultPolicy.KEY_BYTES, bytes.size)
            assertFalse("a key must never be all zeros", bytes.all { it == 0.toByte() })
            assertTrue("duplicate key", seen.add(bytes.joinToString(",")))
        }
    }

    @Test fun differentFileKeysGiveDifferentCiphertext() {
        val plain = data(1000)
        assertNotEquals(
            encrypt(plain, crypto.newFileKey()).toList().subList(header, header + 64),
            encrypt(plain, crypto.newFileKey()).toList().subList(header, header + 64),
        )
    }

    @Test fun knownAnswerTestFreezesCiphertextFormat() {
        val rawKey = ByteArray(VaultPolicy.KEY_BYTES) { (it + 1).toByte() }
        val vaultKey = VaultKey(rawKey)
        val fileKey = FileKey(rawKey)

        val sealedBlobHex =
            "01101112131415161718191a1bc48acf74ff5677c43f7deffa1fa6b90be99cc1ec04daad0ff6f1c622eebfe1ab3d"
        val openedBlob = crypto.openBlob(hex(sealedBlobHex), vaultKey, "kat-blob".toByteArray(Charsets.UTF_8))
        assertArrayEquals("vault-kat-payload".toByteArray(Charsets.UTF_8), openedBlob)

        val wrappedKeyHex =
            "01101112131415161718191a1b174e1fbd2edeb900eef53a3ec36f73cf282fbc3c729a507ce46bd1730cf135d0932918f057a03f0300c4e902878df858"
        val unwrappedKey = crypto.unwrapFileKey(hex(wrappedKeyHex), vaultKey, "kat-file-key".toByteArray(Charsets.UTF_8))
        assertArrayEquals(ByteArray(VaultPolicy.KEY_BYTES) { 0xA5.toByte() }, unwrappedKey.bytes())

        val streamKatHex =
            "28202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f010203040506071ab04d21377a7161aa19e9db64458e77bcf437b9c2a25619a88bb1408bb08891c6686638cf555892"
        val streamPlain = crypto.decryptingStream(
            ByteArrayInputStream(hex(streamKatHex)),
            fileKey,
            "kat-stream".toByteArray(Charsets.UTF_8),
        ).use { it.readBytes() }
        assertArrayEquals("vault-stream-kat-payload".toByteArray(Charsets.UTF_8), streamPlain)
    }

    @Test fun encryptStreamFailsInsteadOfSpinningOnZeroReadStream() {
        val key = crypto.newFileKey()
        val stuck = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrowsType<IOException>("repeated zero reads") {
            runBlocking { crypto.encryptStream(stuck, ByteArrayOutputStream(), key, aad) }
        }
    }

    private fun hex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            out[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    // ---------------------------------------------------------------------------------------------

    /** Serves [data] but throws an [IOException] once [failAt] bytes have been read. */
    private class FailingInputStream(private val data: ByteArray, private val failAt: Int) : InputStream() {
        private var position = 0

        override fun read(): Int {
            if (position >= failAt) throw IOException("network down")
            return if (position < data.size) data[position++].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= failAt) throw IOException("network down")
            if (position >= data.size) return -1
            val count = minOf(len, data.size - position, failAt - position)
            System.arraycopy(data, position, b, off, count)
            position += count
            return count
        }
    }
}
