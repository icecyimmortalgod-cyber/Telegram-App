package com.example.telegramstorage.vault.intruder

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** The pure rules of "intruder photos", free of Android types so they can be unit tested. */
internal object IntruderPolicy {
    /** At most one photo this often, so a burst of wrong passphrases does not hammer the camera. */
    const val MIN_GAP_MS = 5_000L

    /** Only the newest photos are kept. */
    const val MAX_PHOTOS = 10

    /** Photos are saved at up to about this many pixels on the longest side. */
    const val MAX_SIDE = 1280

    private const val PREFIX = "intruder_"
    private const val SUFFIX = ".bin"

    fun shouldCapture(enabled: Boolean, lastCaptureMs: Long, nowMs: Long): Boolean =
        enabled && (lastCaptureMs <= 0L || nowMs - lastCaptureMs >= MIN_GAP_MS || nowMs < lastCaptureMs)

    fun fileName(atMillis: Long): String = "$PREFIX$atMillis$SUFFIX"

    fun timeOf(fileName: String): Long? =
        if (fileName.startsWith(PREFIX) && fileName.endsWith(SUFFIX)) {
            fileName.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull()
        } else {
            null
        }

    /** The file names to delete so only the newest [MAX_PHOTOS] remain. Names that are not ours are never listed. */
    fun toPrune(fileNames: List<String>): List<String> =
        fileNames.mapNotNull { n -> timeOf(n)?.let { n to it } }
            .sortedByDescending { it.second }
            .drop(MAX_PHOTOS)
            .map { it.first }

    /** File layout: 1 byte IV length, the IV, then the encrypted bytes. */
    fun pack(iv: ByteArray, encrypted: ByteArray): ByteArray = byteArrayOf(iv.size.toByte()) + iv + encrypted

    /** Splits [pack]'s output back into (iv, encrypted); null when it is too short or malformed. */
    fun unpack(data: ByteArray): Pair<ByteArray, ByteArray>? {
        if (data.isEmpty()) return null
        val ivLen = data[0].toInt() and 0xFF
        if (ivLen == 0 || data.size <= 1 + ivLen) return null
        return data.copyOfRange(1, 1 + ivLen) to data.copyOfRange(1 + ivLen, data.size)
    }
}

/**
 * Where "intruder photos" live: encrypted files in the app's private storage, sealed with a key that
 * never leaves the phone's hardware-backed Android Keystore. Photos are never sent to Telegram.
 * The feature is OFF until the owner turns it on (it needs the camera permission).
 */
@Singleton
class IntruderPhotoStore @Inject constructor(@ApplicationContext private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences("intruder_photos_v1", Context.MODE_PRIVATE)
    private val dir: File get() = File(context.filesDir, "intruder_photos").also { it.mkdirs() }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    var lastCaptureMs: Long
        get() = prefs.getLong(KEY_LAST, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST, value).apply() }

    fun save(jpeg: ByteArray, atMillis: Long) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = IntruderPolicy.pack(cipher.iv, cipher.doFinal(jpeg))
        val target = File(dir, IntruderPolicy.fileName(atMillis))
        val temp = File(dir, target.name + ".tmp")
        temp.writeBytes(sealed)
        if (!temp.renameTo(target)) { temp.delete(); error("Could not save intruder photo") }
        IntruderPolicy.toPrune(dir.list().orEmpty().toList()).forEach { File(dir, it).delete() }
    }

    /** Times (epoch millis) of the saved photos, newest first. */
    fun list(): List<Long> = dir.list().orEmpty().mapNotNull { IntruderPolicy.timeOf(it) }.sortedDescending()

    /** The decrypted JPEG, or null if it is missing or cannot be authenticated. */
    fun readJpeg(atMillis: Long): ByteArray? = runCatching {
        val (iv, encrypted) = IntruderPolicy.unpack(File(dir, IntruderPolicy.fileName(atMillis)).readBytes()) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        cipher.doFinal(encrypted)
    }.getOrNull()

    fun deleteAll() {
        dir.listFiles().orEmpty().forEach { it.delete() }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST = "last_capture"
        const val ALIAS = "intruder_photo_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
