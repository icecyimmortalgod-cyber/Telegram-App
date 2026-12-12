package com.example.telegramstorage.vault.store

import android.content.Context
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.vault.RemoteRef
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultEntry
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultRollbackException
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTamperException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Encrypted, app-private metadata store. It deliberately does not use Room/AppDatabase. */
@Singleton
class VaultStoreImpl private constructor(
    private val storeFile: File,
    private val keyManager: VaultKeyManager,
    private val crypto: VaultCrypto,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) : VaultStore {
    @Inject constructor(
        @ApplicationContext context: Context,
        keyManager: VaultKeyManager,
        crypto: VaultCrypto,
    ) : this(File(File(context.noBackupFilesDir, "vault"), DEFAULT_STORE_FILE), keyManager, crypto, Unit)

    internal constructor(storeFile: File, keyManager: VaultKeyManager, crypto: VaultCrypto) :
        this(storeFile, keyManager, crypto, Unit)

    private val counterFileName = "${storeFile.name}.counter"
    private val counterAad = "vault-counter-anchor-v1:${storeFile.name}".toByteArray(Charsets.UTF_8)

    private val mutex = Mutex()
    private var entries: List<VaultEntry> = emptyList()
    private val observedEntries = MutableStateFlow<List<VaultEntry>>(emptyList())
    private var counter: Long = 0L
    private var loaded = false

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            keyManager.state.collect { state ->
                if (state != VaultLockState.UNLOCKED) {
                    mutex.withLock {
                        entries = emptyList()
                        observedEntries.value = emptyList()
                        loaded = false
                    }
                }
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeEntries(): Flow<List<VaultEntry>> = keyManager.state.flatMapLatest { state ->
        if (state != VaultLockState.UNLOCKED) {
            mutex.withLock { entries = emptyList(); observedEntries.value = emptyList(); loaded = false }
            flowOf(emptyList())
        } else {
            flow {
                val key = keyManager.currentKey() ?: throw VaultLockedException()
                mutex.withLock { ensureLoaded(key); observedEntries.value = entries }
                emitAll(observedEntries.map { it.sortedByDescending(VaultEntry::createdAt) })
            }
        }
    }.distinctUntilChanged()

    override suspend fun get(id: String): VaultEntry? = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock { ensureLoaded(key); entries.firstOrNull { it.id == id } }
    }

    override suspend fun put(entry: VaultEntry) = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock {
            ensureLoaded(key)
            val nextEntries = (entries.filterNot { it.id == entry.id } + entry).sortedByDescending { it.createdAt }
            val nextCounter = Math.addExact(counter, 1L)
            persist(key, nextCounter, nextEntries)
            entries = nextEntries
            counter = nextCounter
            observedEntries.value = entries
        }
    }

    override suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock {
            ensureLoaded(key)
            val nextEntries = entries.filterNot { it.id == id }
            if (nextEntries.size != entries.size) {
                val nextCounter = Math.addExact(counter, 1L)
                persist(key, nextCounter, nextEntries)
                entries = nextEntries
                counter = nextCounter
                observedEntries.value = entries
            }
        }
    }

    override suspend fun count(): Int = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock { ensureLoaded(key); entries.size }
    }

    override suspend fun exportSealedSnapshot(): ByteArray = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock {
            ensureLoaded(key)
            val plain = encode(counter, entries)
            try { crypto.sealBlob(plain, key, SNAPSHOT_AAD) } finally { plain.fill(0) }
        }
    }

    override suspend fun importSealedSnapshot(bytes: ByteArray): Int = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock {
            val plain = crypto.openBlob(bytes, key, SNAPSHOT_AAD)
            try {
                val decoded = decode(plain)
                val floorCounter = rollbackFloorForRestore(key)
                if (decoded.first < floorCounter) throw VaultRollbackException()
                val nextEntries = decoded.second.sortedByDescending { it.createdAt }
                val nextCounter = decoded.first
                persist(key, nextCounter, nextEntries)
                entries = nextEntries
                counter = nextCounter
                observedEntries.value = entries
                entries.size
            } finally { plain.fill(0) }
        }
    }

    override suspend fun verifySealedSnapshot(bytes: ByteArray): Int = withContext(Dispatchers.IO) {
        val key = unlockedKey()
        mutex.withLock {
            val plain = crypto.openBlob(bytes, key, SNAPSHOT_AAD)
            try {
                val decoded = decode(plain)
                val floorCounter = rollbackFloorForRestore(key)
                if (decoded.first < floorCounter) throw VaultRollbackException()
                decoded.second.size
            } finally { plain.fill(0) }
        }
    }

    override suspend fun clearMemory() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                entries = emptyList()
                observedEntries.value = emptyList()
                loaded = false
            }
        }
    }

    override suspend fun wipeLocal() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                entries = emptyList()
                observedEntries.value = emptyList()
                counter = 0L
                loaded = false
                storeFile.delete()
                File(storeFile.parentFile, "${storeFile.name}.new").delete()
                File(storeFile.parentFile, "${storeFile.name}.bak").delete()
                File(storeFile.parentFile, counterFileName).delete()
                File(storeFile.parentFile, "$counterFileName.new").delete()
                File(storeFile.parentFile, "$counterFileName.bak").delete()
                if (storeFile.name == DEFAULT_STORE_FILE) {
                    File(storeFile.parentFile, LEGACY_COUNTER_FILE).delete()
                    File(storeFile.parentFile, "$LEGACY_COUNTER_FILE.new").delete()
                    File(storeFile.parentFile, "$LEGACY_COUNTER_FILE.bak").delete()
                }
            }
        }
    }

    private fun unlockedKey() = keyManager.currentKey() ?: throw VaultLockedException()

    /**
     * Computes the anti-rollback floor for snapshot restore/verification without letting a missing
     * or corrupted local `entries.bin` block recovery from an authentic backup.
     */
    private fun rollbackFloorForRestore(key: com.example.telegramstorage.vault.VaultKey): Long {
        val anchored = readCounterAnchor(key)
        if (loaded) return maxOf(counter, anchored)
        val localCounter = try {
            val backup = File(storeFile.parentFile, "${storeFile.name}.bak")
            val candidate = when {
                storeFile.exists() -> storeFile
                backup.exists() -> backup
                else -> null
            }
            if (candidate == null) {
                0L
            } else {
                val sealed = candidate.readBytes()
                val plain = try { crypto.openBlob(sealed, key, STORE_AAD) } finally { sealed.fill(0) }
                try { decode(plain).first } finally { plain.fill(0) }
            }
        } catch (_: IOException) {
            // Local store file is missing or damaged: still enforce the authenticated counter anchor.
            0L
        }
        return maxOf(localCounter, anchored)
    }

    private fun ensureLoaded(key: com.example.telegramstorage.vault.VaultKey) {
        if (loaded) return
        val backup = File(storeFile.parentFile, "${storeFile.name}.bak")
        if (!storeFile.exists() && backup.exists()) {
            backup.renameTo(storeFile)
        }
        if (!storeFile.exists()) {
            val anchored = readCounterAnchor(key)
            if (anchored > 0L) throw VaultRollbackException()
            entries = emptyList()
            observedEntries.value = emptyList()
            counter = 0L
            loaded = true
            return
        }
        val sealed = storeFile.readBytes()
        val plain = try { crypto.openBlob(sealed, key, STORE_AAD) } finally { sealed.fill(0) }
        try {
            val decoded = decode(plain)
            val anchored = readCounterAnchor(key)
            if (decoded.first < anchored) throw VaultRollbackException()
            entries = decoded.second
            observedEntries.value = entries
            counter = decoded.first
            loaded = true
        } finally { plain.fill(0) }
    }

    private fun persist(key: com.example.telegramstorage.vault.VaultKey, nextCounter: Long, nextEntries: List<VaultEntry>) {
        val plain = encode(nextCounter, nextEntries)
        val sealed = try { crypto.sealBlob(plain, key, STORE_AAD) } finally { plain.fill(0) }
        val parent = storeFile.parentFile ?: throw IOException("Vault store has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create vault storage")
        val temp = File(parent, "${storeFile.name}.new")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(sealed)
                fos.flush()
                fos.fd.sync()
            }
            replaceFile(temp, storeFile)
            writeCounterAnchor(key, nextCounter)
            loaded = true
        } finally {
            sealed.fill(0)
            if (temp.exists()) temp.delete()
        }
    }

    private fun replaceFile(temp: File, destination: File) {
        val backup = File(destination.parentFile, "${destination.name}.bak")
        if (backup.exists() && !backup.delete()) throw IOException("Cannot clear vault backup")
        val hadOriginal = destination.exists()
        if (hadOriginal && !destination.renameTo(backup)) throw IOException("Cannot stage vault store")
        if (!temp.renameTo(destination)) {
            if (hadOriginal) backup.renameTo(destination)
            throw IOException("Cannot commit vault store")
        }
        if (backup.exists()) backup.delete()
    }

    /**
     * Authenticated local high-water mark catches replacement of the encrypted list by an older copy.
     * Sealed under [VaultKey] (with backward-compatible read migration for legacy plain-ASCII files).
     */
    private fun readCounterAnchor(key: com.example.telegramstorage.vault.VaultKey): Long {
        var file = File(storeFile.parentFile, counterFileName)
        val backup = File(storeFile.parentFile, "$counterFileName.bak")
        if (!file.exists() && backup.exists()) backup.renameTo(file)
        if (!file.exists() && storeFile.name == DEFAULT_STORE_FILE) {
            val legacy = File(storeFile.parentFile, LEGACY_COUNTER_FILE)
            val legacyBackup = File(storeFile.parentFile, "$LEGACY_COUNTER_FILE.bak")
            if (!legacy.exists() && legacyBackup.exists()) legacyBackup.renameTo(legacy)
            if (legacy.exists()) file = legacy
        }
        if (!file.exists()) return 0L
        val raw = file.readBytes()
        if (isLegacyAsciiCounter(raw)) {
            val parsed = raw.toString(Charsets.US_ASCII).toLongOrNull()
            return parsed?.takeIf { it >= 0L } ?: throw VaultTamperException("Invalid vault counter anchor")
        }
        val plain = crypto.openBlob(raw, key, counterAad)
        try {
            if (plain.size != COUNTER_MAGIC.size + 8) throw VaultTamperException("Invalid vault counter anchor")
            for (i in COUNTER_MAGIC.indices) {
                if (plain[i] != COUNTER_MAGIC[i]) throw VaultTamperException("Invalid vault counter anchor")
            }
            var value = 0L
            for (i in 0 until 8) {
                value = (value shl 8) or (plain[COUNTER_MAGIC.size + i].toLong() and 0xFFL)
            }
            if (value < 0L) throw VaultTamperException("Invalid vault counter anchor")
            return value
        } finally {
            plain.fill(0)
        }
    }

    private fun writeCounterAnchor(key: com.example.telegramstorage.vault.VaultKey, value: Long) {
        val parent = storeFile.parentFile ?: throw IOException("Vault store has no parent directory")
        val anchor = File(parent, counterFileName)
        val temp = File(parent, "$counterFileName.new")
        val plain = ByteArray(COUNTER_MAGIC.size + 8)
        System.arraycopy(COUNTER_MAGIC, 0, plain, 0, COUNTER_MAGIC.size)
        for (i in 0 until 8) {
            plain[COUNTER_MAGIC.size + i] = (value ushr ((7 - i) * 8)).toByte()
        }
        val sealed = try { crypto.sealBlob(plain, key, counterAad) } finally { plain.fill(0) }
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(sealed)
                fos.flush()
                fos.fd.sync()
            }
            replaceFile(temp, anchor)
            if (storeFile.name == DEFAULT_STORE_FILE) {
                File(parent, LEGACY_COUNTER_FILE).delete()
                File(parent, "$LEGACY_COUNTER_FILE.bak").delete()
            }
        } finally {
            sealed.fill(0)
            if (temp.exists()) temp.delete()
        }
    }

    private fun isLegacyAsciiCounter(raw: ByteArray): Boolean {
        if (raw.isEmpty() || raw.size > 20) return false
        for (b in raw) {
            val c = b.toInt() and 0xFF
            if (c !in '0'.code..'9'.code) return false
        }
        return true
    }

    private fun encode(version: Long, items: List<VaultEntry>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(FORMAT_VERSION)
            out.writeLong(version)
            out.writeInt(items.size)
            items.forEach { e ->
                out.writeString(e.id)
                out.writeString(e.displayName)
                out.writeNullableString(e.mimeType)
                out.writeString(e.category.name)
                out.writeLong(e.plainSize)
                out.writeLong(e.createdAt)
                out.writeString(e.remoteName)
                out.writeBytesBounded(e.wrappedFileKey)
                out.writeNullableBytes(e.thumbnail)
                out.writeBoolean(e.remote != null)
                e.remote?.let { out.writeLong(it.chatId); out.writeLong(it.messageId) }
            }
        }
        return bytes.toByteArray()
    }

    private fun decode(bytes: ByteArray): Pair<Long, List<VaultEntry>> {
        try {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                val formatVersion = input.readInt()
                if (formatVersion != FORMAT_VERSION && formatVersion != FORMAT_VERSION_V1) {
                    throw IOException("Unsupported vault list format")
                }
                val version = input.readLong()
                if (version < 0L) throw IOException("Invalid vault list counter")
                val count = input.readInt()
                if (count !in 0..MAX_ENTRIES) throw IOException("Invalid vault entry count")
                val result = ArrayList<VaultEntry>(count)
                repeat(count) {
                    val id = input.readStringBounded()
                    val name = input.readStringBounded()
                    val mime = input.readNullableString()
                    val category = if (formatVersion == FORMAT_VERSION_V1) {
                        val categoryIndex = input.readInt()
                        FileCategory.values().getOrNull(categoryIndex) ?: throw IOException("Invalid category")
                    } else {
                        val categoryName = input.readStringBounded()
                        FileCategory.values().firstOrNull { it.name == categoryName }
                            ?: throw IOException("Invalid category")
                    }
                    val size = input.readLong()
                    val created = input.readLong()
                    val remoteName = input.readStringBounded()
                    val wrapped = input.readBytesBounded(MAX_KEY_WRAPPER)
                    val thumb = input.readNullableBytes(MAX_THUMBNAIL_BYTES)
                    val remote = if (input.readBoolean()) RemoteRef(input.readLong(), input.readLong()) else null
                    if (size < 0L || id.isBlank() || name.isBlank()) throw IOException("Invalid vault entry")
                    result += VaultEntry(id, name, mime, category, size, created, remoteName, wrapped, thumb, remote)
                }
                if (input.available() != 0) throw IOException("Trailing vault list data")
                return version to result
            }
        } catch (e: VaultRollbackException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Invalid encrypted vault list", e)
        }
    }

    private fun DataOutputStream.writeString(value: String) = writeBytesBounded(value.toByteArray(Charsets.UTF_8))
    private fun DataOutputStream.writeNullableString(value: String?) { writeBoolean(value != null); if (value != null) writeString(value) }
    private fun DataOutputStream.writeBytesBounded(value: ByteArray) { require(value.size <= MAX_FIELD_BYTES); writeInt(value.size); write(value) }
    private fun DataOutputStream.writeNullableBytes(value: ByteArray?) { writeBoolean(value != null); if (value != null) writeBytesBounded(value) }
    private fun DataInputStream.readStringBounded(): String = readBytesBounded(MAX_FIELD_BYTES).toString(Charsets.UTF_8)
    private fun DataInputStream.readNullableString(): String? = if (readBoolean()) readStringBounded() else null
    private fun DataInputStream.readBytesBounded(max: Int): ByteArray { val size = readInt(); if (size !in 0..max) throw IOException("Invalid field length"); val value = ByteArray(size); readFully(value); return value }
    private fun DataInputStream.readNullableBytes(max: Int): ByteArray? = if (readBoolean()) readBytesBounded(max) else null

    companion object {
        private const val FORMAT_VERSION_V1 = 1
        private const val FORMAT_VERSION = 2
        private const val DEFAULT_STORE_FILE = "entries.bin"
        private const val LEGACY_COUNTER_FILE = "entries.counter"
        private val COUNTER_MAGIC = byteArrayOf(0x56, 0x43, 0x4E, 0x54) // VCNT
        private const val MAX_ENTRIES = 100_000
        private const val MAX_FIELD_BYTES = 1_048_576
        private const val MAX_KEY_WRAPPER = 4_096
        private const val MAX_THUMBNAIL_BYTES = 2 * 1_024 * 1_024
        private val STORE_AAD = "vault-local-entry-list-v1".toByteArray(Charsets.UTF_8)
        private val SNAPSHOT_AAD = "vault-entry-list-snapshot-v1".toByteArray(Charsets.UTF_8)
    }
}
