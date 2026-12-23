package com.example.telegramstorage.vault

import android.net.Uri
import androidx.fragment.app.FragmentActivity
import com.example.telegramstorage.data.FileCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// ---------------------------------------------------------------------------------------------
// Policy constants shared by every track
// ---------------------------------------------------------------------------------------------

object VaultPolicy {
    /** Shortest passphrase the setup screen accepts. */
    const val MIN_PASSPHRASE_LENGTH = 10

    /** Vault key and per-file keys are 256-bit. */
    const val KEY_BYTES = 32

    /** Length of the random remote file name (lowercase letters and digits, no extension). */
    const val REMOTE_NAME_LENGTH = 24
}

// ---------------------------------------------------------------------------------------------
// Secret material and errors
// ---------------------------------------------------------------------------------------------

/**
 * Raw key bytes whose lifetime is minimized in memory. [bytes] returns a COPY: whoever calls it
 * owns that copy and should `fill(0)` it when done. On the JVM, garbage collection can copy
 * arrays before zeroing, so wiping is best-effort. After [wipe] every read throws [VaultLockedException].
 */
abstract class SecretMaterial(bytes: ByteArray) {
    private val lock = Any()
    @Volatile private var material: ByteArray? = bytes.copyOf()

    val isWiped: Boolean get() = synchronized(lock) { material == null }

    fun bytes(): ByteArray = synchronized(lock) {
        material?.copyOf() ?: throw VaultLockedException("Key was wiped")
    }

    fun wipe() {
        synchronized(lock) {
            material?.fill(0)
            material = null
        }
    }
}

/** The 256-bit key that protects every file key and the file list. Lives in memory only while unlocked. */
class VaultKey(bytes: ByteArray) : SecretMaterial(bytes)

/** The random per-file key. Stored only wrapped by the [VaultKey]. */
class FileKey(bytes: ByteArray) : SecretMaterial(bytes)

/** An operation needed the vault key but the vault is locked, panicked or not set up. */
class VaultLockedException(message: String = "The vault is locked") : IllegalStateException(message)

/** Encrypted data failed authentication: tampered, truncated, swapped or the wrong key. */
// @JvmOverloads: the Rust JNI bridge throws this through the (String) constructor.
class VaultTamperException @JvmOverloads constructor(message: String, cause: Throwable? = null) :
    IOException(message, cause)

/** The sealed file list is older than the one this phone has already seen (rollback). */
class VaultRollbackException(message: String = "The file list is older than the one on this phone") :
    IOException(message)

// ---------------------------------------------------------------------------------------------
// Track B: keys and unlock
// ---------------------------------------------------------------------------------------------

enum class VaultLockState {
    /** No vault has been created on this phone yet. */
    NOT_SET_UP,

    /** Set up, key not in memory. Biometric or passphrase unlock is possible. */
    LOCKED,

    /** The vault key is in memory. */
    UNLOCKED,

    /**
     * Panic button was used. Behaves like [LOCKED] except the biometric unlock key is destroyed, so
     * only the passphrase opens it (after a HARD panic the device secret is gone too and unlock
     * fails until the Release 3 restore). Screens may show a "panic mode" hint.
     */
    PANICKED,
}

sealed class SetupResult {
    /** [recoveryCode] is returned exactly once. It is never stored in readable form. */
    class Success(val recoveryCode: String) : SetupResult()

    object AlreadySetUp : SetupResult()

    class Failure(val message: String) : SetupResult()
}

sealed class UnlockResult {
    object Success : UnlockResult()

    object WrongPassphrase : UnlockResult()

    /** The user dismissed the biometric prompt. */
    object Cancelled : UnlockResult()

    /** No strong biometric enrolled, or the biometric key was invalidated: use the passphrase. */
    object BiometricUnavailable : UnlockResult()

    object NotSetUp : UnlockResult()

    /** Growing wait after wrong passphrases. */
    class Throttled(val waitMs: Long) : UnlockResult()

    class Failure(val message: String) : UnlockResult()
}

interface VaultKeyManager {
    /** Always reflects the real state; every vault screen observes it. */
    val state: StateFlow<VaultLockState>

    /** True once a vault exists on this phone (state is not [VaultLockState.NOT_SET_UP]). */
    fun isSetUp(): Boolean

    /** True if a strong fingerprint/face is enrolled and the biometric unlock key is usable. */
    fun biometricAvailable(): Boolean

    /**
     * Wrong tries left before the app starts making the person wait, or -1 if that is not known.
     * Shown on the unlock screen; it does not change how the throttle works.
     */
    fun freeAttemptsLeft(): Int = -1

    /** Create the vault. On success the state becomes UNLOCKED. */
    suspend fun setUp(passphrase: CharArray): SetupResult

    /** Shows the system biometric prompt on [activity]. */
    suspend fun unlockWithBiometric(activity: FragmentActivity): UnlockResult

    suspend fun unlockWithPassphrase(passphrase: CharArray): UnlockResult

    /**
     * Re-wrap the existing master Vault key under [newPassphrase] after verifying [currentPassphrase],
     * without re-encrypting any stored files.
     */
    suspend fun changePassphrase(currentPassphrase: CharArray, newPassphrase: CharArray): UnlockResult

    /** Export only wrapped key material for an offline recovery bundle; never contains plaintext keys. */
    fun exportRecoveryHeader(): ByteArray?

    /** Restore on a new phone using the exported header, the existing passphrase and one-time recovery code. */
    suspend fun restoreFromRecoveryHeader(header: ByteArray, passphrase: CharArray, recoveryCode: CharArray): UnlockResult

    /** The vault key while UNLOCKED, otherwise null. Never cache it beyond one operation. */
    fun currentKey(): VaultKey?

    /** Zero the in-memory key reference (best-effort on JVM). State becomes LOCKED. Safe to call at any time. */
    fun lock()

    /**
     * Panic: lock, minimize key exposure in memory, destroy the biometric unlock key, state becomes PANICKED.
     * [hard] also removes the device secret (restore needed).
     */
    suspend fun panic(hard: Boolean)
}

// ---------------------------------------------------------------------------------------------
// Track A: crypto
// ---------------------------------------------------------------------------------------------

/** Associated data that binds ciphertext to its entry, so swapped files are detected. */
fun vaultAad(entryId: String): ByteArray = entryId.toByteArray(Charsets.UTF_8)

interface VaultCrypto {
    fun newFileKey(): FileKey

    /** [VaultPolicy.REMOTE_NAME_LENGTH] random characters from a [SecureRandom], no extension. */
    fun randomRemoteName(): String

    /** Reads [input] to the end and writes the encrypted stream. Returns the plaintext byte count. */
    suspend fun encryptStream(input: InputStream, output: OutputStream, key: FileKey, aad: ByteArray): Long

    /** Streaming decrypt. Failures surface as [VaultTamperException] while reading. */
    fun decryptingStream(input: InputStream, key: FileKey, aad: ByteArray): InputStream

    /** Wrap a file key under the vault key (stored in the file list). */
    fun wrapFileKey(fileKey: FileKey, vaultKey: VaultKey, aad: ByteArray): ByteArray

    fun unwrapFileKey(wrapped: ByteArray, vaultKey: VaultKey, aad: ByteArray): FileKey

    /** Small blobs (the file list, snapshots). */
    fun sealBlob(plain: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray

    fun openBlob(sealed: ByteArray, vaultKey: VaultKey, aad: ByteArray): ByteArray
}

// ---------------------------------------------------------------------------------------------
// Track C: encrypted file list
// ---------------------------------------------------------------------------------------------

/** Where the encrypted file sits in Telegram. */
data class RemoteRef(val chatId: Long, val messageId: Long)

class VaultEntry(
    val id: String,
    val displayName: String,
    val mimeType: String?,
    val category: FileCategory,
    val plainSize: Long,
    val createdAt: Long,
    val remoteName: String,
    val wrappedFileKey: ByteArray,
    val thumbnail: ByteArray?,
    val remote: RemoteRef?,
) {
    /** Associated data for this entry's ciphertext and key wrapping. */
    val aad: ByteArray get() = vaultAad(id)

    fun copy(
        displayName: String = this.displayName,
        thumbnail: ByteArray? = this.thumbnail,
        remote: RemoteRef? = this.remote,
    ) = VaultEntry(
        id, displayName, mimeType, category, plainSize, createdAt,
        remoteName, wrappedFileKey, thumbnail, remote,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VaultEntry) return false
        return id == other.id && displayName == other.displayName && mimeType == other.mimeType &&
            category == other.category && plainSize == other.plainSize && createdAt == other.createdAt &&
            remoteName == other.remoteName && wrappedFileKey.contentEquals(other.wrappedFileKey) &&
            java.util.Arrays.equals(thumbnail, other.thumbnail) && remote == other.remote
    }

    override fun hashCode(): Int = id.hashCode()
}

interface VaultStore {
    /** Newest first. Emits an empty list while locked (never stale plaintext). */
    fun observeEntries(): Flow<List<VaultEntry>>

    suspend fun get(id: String): VaultEntry?

    /** Insert or replace. */
    suspend fun put(entry: VaultEntry)

    /** Remove the entry. Its wrapped key goes with it, which makes the remote ciphertext unreadable. */
    suspend fun delete(id: String)

    suspend fun count(): Int

    /** Sealed copy of the whole list, for the Vault channel. Carries a counter for rollback detection. */
    suspend fun exportSealedSnapshot(): ByteArray

    /**
     * Restore from a sealed copy. Returns how many entries were restored. Throws
     * [VaultTamperException] if it fails authentication, [VaultRollbackException] if it is older than
     * what this phone already has.
     */
    suspend fun importSealedSnapshot(bytes: ByteArray): Int

    /**
     * Read-only verification of a sealed snapshot (decrypts, decodes and checks the rollback
     * counter without mutating memory or disk). Used by the Restore Drill.
     */
    suspend fun verifySealedSnapshot(bytes: ByteArray): Int = importSealedSnapshot(bytes)

    /** Clear in-memory decrypted entries without deleting the encrypted local index (soft panic). */
    suspend fun clearMemory() {}

    /** Delete all local list data (used by hard panic and sign-out). Works even while locked. */
    suspend fun wipeLocal()
}

// ---------------------------------------------------------------------------------------------
// Integration: protect / open / remove
// ---------------------------------------------------------------------------------------------

interface VaultFileService {
    suspend fun protect(
        source: Uri,
        category: FileCategory,
        displayName: String,
        hideOriginal: Boolean = false,
    ): VaultEntry

    suspend fun openDecrypted(entryId: String): InputStream

    suspend fun remove(entryId: String)
}

// ---------------------------------------------------------------------------------------------
// Track G: panic and temp files
// ---------------------------------------------------------------------------------------------

interface PanicListener {
    suspend fun onPanic(hard: Boolean)
}

interface VaultPanic {
    fun register(listener: PanicListener)

    fun unregister(listener: PanicListener)

    /** Locks, wipes keys, decrypted temp files and clears/wipes the local list. Must not throw. */
    suspend fun trigger(hard: Boolean = false)
}

interface VaultTempFiles {
    /** [prefix] must be at least 3 characters (a `File.createTempFile` rule). */
    fun newTempFile(prefix: String = "vault"): File

    fun wipeAll()
}
