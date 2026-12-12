package com.example.telegramstorage.vault.fake

import android.net.Uri
import androidx.fragment.app.FragmentActivity
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.vault.FileKey
import com.example.telegramstorage.vault.PanicListener
import com.example.telegramstorage.vault.RemoteRef
import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultEntry
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultPanic
import com.example.telegramstorage.vault.VaultPolicy
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTempFiles
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.UUID

/*
 * FAKES for developing and demoing vault screens before the real code exists.
 *
 * !!  NOTHING HERE IS SECURE. The "crypto" copies bytes unchanged.  !!
 * They are bound in `di/VaultModule.kt` only until the integration step replaces them, and the
 * whole `vault/fake/` folder must be deleted before a release (see docs/vault/RULES.md, release gate).
 *
 * Demo passphrase for the fake key manager: [FakeVaultKeyManager.DEMO_PASSPHRASE].
 * Frozen (Step 0): a track that needs different fake behaviour asks in docs/vault/REQUESTS.md.
 */

class FakeVaultKeyManager(startSetUp: Boolean = false) : VaultKeyManager {
    private val _state = MutableStateFlow(if (startSetUp) VaultLockState.LOCKED else VaultLockState.NOT_SET_UP)
    override val state: StateFlow<VaultLockState> = _state.asStateFlow()

    private var passphrase: String? = if (startSetUp) DEMO_PASSPHRASE else null
    private var key: VaultKey? = null
    private var biometricKeyAlive = startSetUp
    private var deviceSecretGone = false

    override fun isSetUp(): Boolean = _state.value != VaultLockState.NOT_SET_UP

    override fun biometricAvailable(): Boolean = biometricKeyAlive

    override suspend fun setUp(passphrase: CharArray): SetupResult {
        if (isSetUp()) return SetupResult.AlreadySetUp
        if (passphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH) {
            return SetupResult.Failure("Passphrase must be at least ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters")
        }
        this.passphrase = String(passphrase)
        biometricKeyAlive = true
        deviceSecretGone = false
        open()
        return SetupResult.Success(FAKE_RECOVERY_CODE)
    }

    override suspend fun unlockWithBiometric(activity: FragmentActivity): UnlockResult = when {
        !isSetUp() -> UnlockResult.NotSetUp
        !biometricKeyAlive -> UnlockResult.BiometricUnavailable
        else -> { open(); UnlockResult.Success }
    }

    override suspend fun unlockWithPassphrase(passphrase: CharArray): UnlockResult = when {
        !isSetUp() -> UnlockResult.NotSetUp
        deviceSecretGone -> UnlockResult.Failure("Restore needed")
        String(passphrase) != this.passphrase -> UnlockResult.WrongPassphrase
        else -> { open(); UnlockResult.Success }
    }

    override suspend fun changePassphrase(currentPassphrase: CharArray, newPassphrase: CharArray): UnlockResult = when {
        !isSetUp() -> UnlockResult.NotSetUp
        deviceSecretGone -> UnlockResult.Failure("Restore needed")
        newPassphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH -> UnlockResult.Failure("Passphrase too short")
        String(currentPassphrase) != this.passphrase -> UnlockResult.WrongPassphrase
        else -> {
            this.passphrase = String(newPassphrase)
            UnlockResult.Success
        }
    }

    override fun exportRecoveryHeader(): ByteArray? = if (isSetUp()) byteArrayOf(1) else null

    override suspend fun restoreFromRecoveryHeader(header: ByteArray, passphrase: CharArray, recoveryCode: CharArray): UnlockResult {
        if (!header.contentEquals(byteArrayOf(1)) || String(recoveryCode) != FAKE_RECOVERY_CODE || String(passphrase) != this.passphrase) {
            return UnlockResult.WrongPassphrase
        }
        deviceSecretGone = false
        biometricKeyAlive = true
        open()
        return UnlockResult.Success
    }

    override fun currentKey(): VaultKey? = if (_state.value == VaultLockState.UNLOCKED) key else null

    override fun lock() {
        wipeKey()
        if (_state.value == VaultLockState.UNLOCKED) _state.value = VaultLockState.LOCKED
    }

    override suspend fun panic(hard: Boolean) {
        wipeKey()
        biometricKeyAlive = false
        if (hard) deviceSecretGone = true
        if (isSetUp()) _state.value = VaultLockState.PANICKED
    }

    private fun open() {
        wipeKey()
        key = VaultKey(ByteArray(VaultPolicy.KEY_BYTES) { 1 })
        _state.value = VaultLockState.UNLOCKED
    }

    private fun wipeKey() {
        key?.wipe()
        key = null
    }

    companion object {
        const val DEMO_PASSPHRASE = "demo-passphrase"
        const val FAKE_RECOVERY_CODE = "FAKE-0000-1111-2222-3333-4444"
    }
}

/** Copies bytes unchanged. NOT encryption. */
class FakeVaultCrypto : VaultCrypto {
    private val random = SecureRandom()

    override fun newFileKey(): FileKey = FileKey(ByteArray(VaultPolicy.KEY_BYTES).also { random.nextBytes(it) })

    override fun randomRemoteName(): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        return buildString { repeat(VaultPolicy.REMOTE_NAME_LENGTH) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    override suspend fun encryptStream(input: InputStream, output: OutputStream, key: FileKey, aad: ByteArray): Long {
        val n = input.copyTo(output)
        output.flush()
        return n
    }

    override fun decryptingStream(input: InputStream, key: FileKey, aad: ByteArray): InputStream = input

    override fun wrapFileKey(fileKey: FileKey, vaultKey: VaultKey, aad: ByteArray): ByteArray = fileKey.bytes()

    override fun unwrapFileKey(wrapped: ByteArray, vaultKey: VaultKey, aad: ByteArray): FileKey = FileKey(wrapped)

    override fun sealBlob(plain: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray = plain.copyOf()

    override fun openBlob(sealed: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray = sealed.copyOf()
}

/** In-memory list. [withSamples] fills it so list screens have something to show. */
class FakeVaultStore(private val keyManager: VaultKeyManager) : VaultStore {
    private val entries = MutableStateFlow<List<VaultEntry>>(emptyList())

    override fun observeEntries(): Flow<List<VaultEntry>> =
        entries.map { if (keyManager.currentKey() == null) emptyList() else it }

    override suspend fun get(id: String): VaultEntry? { requireUnlocked(); return entries.value.firstOrNull { it.id == id } }

    override suspend fun put(entry: VaultEntry) {
        requireUnlocked()
        entries.value = (entries.value.filterNot { it.id == entry.id } + entry).sortedByDescending { it.createdAt }
    }

    override suspend fun delete(id: String) {
        requireUnlocked()
        entries.value = entries.value.filterNot { it.id == id }
    }

    override suspend fun count(): Int { requireUnlocked(); return entries.value.size }

    /** Fake only: the snapshot is empty and an import restores nothing. */
    override suspend fun exportSealedSnapshot(): ByteArray { requireUnlocked(); return ByteArray(0) }

    override suspend fun importSealedSnapshot(bytes: ByteArray): Int { requireUnlocked(); return 0 }

    override suspend fun wipeLocal() { entries.value = emptyList() }

    fun withSamples(now: Long = System.currentTimeMillis()): FakeVaultStore {
        val day = 24L * 60 * 60 * 1000
        val samples = listOf(
            Triple("Passport scan.jpg", FileCategory.IMAGES, "image/jpeg"),
            Triple("Bank statement.pdf", FileCategory.PDFS, "application/pdf"),
            Triple("Family video.mp4", FileCategory.VIDEOS, "video/mp4"),
            Triple("Tax return.pdf", FileCategory.PDFS, "application/pdf"),
            Triple("Insurance policy.docx", FileCategory.DOCUMENTS, "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Triple("ID card.png", FileCategory.IMAGES, "image/png"),
        )
        entries.value = samples.mapIndexed { i, (name, cat, mime) ->
            VaultEntry(
                id = "sample-$i", displayName = name, mimeType = mime, category = cat,
                plainSize = 150_000L * (i + 1), createdAt = now - i * day,
                remoteName = "fakeremotename%012d".format(i), wrappedFileKey = ByteArray(VaultPolicy.KEY_BYTES),
                thumbnail = null, remote = RemoteRef(chatId = 1L, messageId = 100L + i),
            )
        }
        return this
    }

    private fun requireUnlocked() {
        if (keyManager.currentKey() == null) throw VaultLockedException()
    }
}

/** Keeps "decrypted" bytes in memory. [protect] never reads [Uri]; it stores placeholder text. */
class FakeVaultFileService(
    private val store: VaultStore,
    private val crypto: VaultCrypto,
    private val keyManager: VaultKeyManager,
) : VaultFileService {
    private val content = HashMap<String, ByteArray>()

    override suspend fun protect(source: Uri, category: FileCategory, displayName: String, hideOriginal: Boolean): VaultEntry {
        val vaultKey = keyManager.currentKey() ?: throw VaultLockedException()
        val id = UUID.randomUUID().toString()
        val bytes = "Fake content of $displayName".toByteArray()
        val fileKey = crypto.newFileKey()
        val entry = VaultEntry(
            id = id, displayName = displayName, mimeType = null, category = category,
            plainSize = bytes.size.toLong(), createdAt = System.currentTimeMillis(),
            remoteName = crypto.randomRemoteName(),
            wrappedFileKey = crypto.wrapFileKey(fileKey, vaultKey, vaultAadOf(id)),
            thumbnail = null, remote = RemoteRef(chatId = 1L, messageId = System.currentTimeMillis()),
        )
        fileKey.wipe()
        content[id] = bytes
        store.put(entry)
        return entry
    }

    override suspend fun openDecrypted(entryId: String): InputStream {
        if (keyManager.currentKey() == null) throw VaultLockedException()
        store.get(entryId) ?: throw IllegalArgumentException("No such entry: $entryId")
        return ByteArrayInputStream(content[entryId] ?: "Fake content of $entryId".toByteArray())
    }

    override suspend fun remove(entryId: String) {
        content.remove(entryId)
        store.delete(entryId)
    }

    private fun vaultAadOf(id: String) = com.example.telegramstorage.vault.vaultAad(id)
}

class FakeVaultTempFiles(
    private val dir: File = File(System.getProperty("java.io.tmpdir") ?: ".", "vault_fake_tmp"),
) : VaultTempFiles {
    override fun newTempFile(prefix: String): File {
        dir.mkdirs()
        return File.createTempFile(prefix, ".tmp", dir)
    }

    override fun wipeAll() {
        dir.listFiles()?.forEach { it.delete() }
    }
}

class FakeVaultPanic(
    private val keyManager: VaultKeyManager,
    private val store: VaultStore,
    private val tempFiles: VaultTempFiles,
) : VaultPanic {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<PanicListener>()

    override fun register(listener: PanicListener) { listeners.addIfAbsent(listener) }

    override fun unregister(listener: PanicListener) { listeners.remove(listener) }

    override suspend fun trigger(hard: Boolean) {
        runCatching { keyManager.panic(hard) }
        runCatching { tempFiles.wipeAll() }
        runCatching { store.wipeLocal() }
        listeners.forEach { runCatching { it.onPanic(hard) } }
    }
}
