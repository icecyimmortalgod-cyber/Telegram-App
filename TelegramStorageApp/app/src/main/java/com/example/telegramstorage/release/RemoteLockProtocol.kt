package com.example.telegramstorage.release

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64 as AndroidBase64
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pairing-bound HMAC-signed lock command delegated exclusively to Rust (`libvault_crypto.so`).
 * Secrets cross JNI strictly as `ByteArray` buffers that are zeroed (`fill(0)`) in `finally`.
 */
object RemoteLockProtocol {
    const val MAX_FUTURE_SKEW_MS = 5 * 60 * 1000L
    const val MAX_COMMAND_AGE_MS = 24L * 60 * 60 * 1000L

    fun newPairingCode(): String {
        NativeVaultCore.requireLoaded()
        val raw = NativeVaultCore.nativeNewPairingCodeBytes()
        return try {
            String(raw, Charsets.UTF_8)
        } finally {
            raw.fill(0)
        }
    }

    fun createCommand(pairingCode: String, now: Long = System.currentTimeMillis()): String {
        NativeVaultCore.requireLoaded()
        val codeBytes = pairingCode.toByteArray(Charsets.UTF_8)
        return try {
            NativeVaultCore.nativeCreateRemoteLockCommand(codeBytes, now)
        } finally {
            codeBytes.fill(0)
        }
    }

    fun verify(
        pairingCode: String,
        command: String,
        now: Long = System.currentTimeMillis(),
        notBefore: Long = 0L,
    ): Pair<Long, String>? {
        NativeVaultCore.requireLoaded()
        val codeBytes = pairingCode.toByteArray(Charsets.UTF_8)
        val verified = try {
            NativeVaultCore.nativeVerifyRemoteLockCommand(codeBytes, command, now, notBefore)
        } finally {
            codeBytes.fill(0)
        } ?: return null
        val sep = verified.indexOf(':')
        if (sep <= 0) return null
        val ts = verified.substring(0, sep).toLongOrNull() ?: return null
        val nonce = verified.substring(sep + 1)
        return if (nonce.isBlank()) null else ts to nonce
    }
}

/** Persists the remote-lock secret encrypted with a non-exportable Android Keystore AES key. */
@Singleton
class RemoteLockSecretStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("remote_lock_secret_v1", Context.MODE_PRIVATE)

    @Synchronized fun setPairingCode(code: String) {
        val secret = AndroidBase64.decode(code.trim(), AndroidBase64.NO_WRAP or AndroidBase64.URL_SAFE)
        try {
            require(secret.size == 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val sealed = cipher.iv + cipher.doFinal(secret)
            try {
                prefs.edit()
                    .putString("sealed", AndroidBase64.encodeToString(sealed, AndroidBase64.NO_WRAP))
                    .putLong("paired_at", System.currentTimeMillis())
                    .remove("last_time")
                    .remove("last_nonce")
                    .remove(KEY_SEEN_NONCES)
                    .apply()
            } finally {
                sealed.fill(0)
            }
        } finally {
            secret.fill(0)
        }
    }

    @Synchronized fun pairingCode(): String? {
        val encoded = prefs.getString("sealed", null) ?: return null
        val sealed = runCatching { AndroidBase64.decode(encoded, AndroidBase64.NO_WRAP) }.getOrNull() ?: return null
        if (sealed.size < 29) {
            sealed.fill(0)
            return null
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
            val secret = cipher.doFinal(sealed, 12, sealed.size - 12)
            try {
                AndroidBase64.encodeToString(secret, AndroidBase64.NO_WRAP or AndroidBase64.URL_SAFE)
            } finally {
                secret.fill(0)
            }
        } catch (_: Exception) {
            null
        } finally {
            sealed.fill(0)
        }
    }

    fun pairedAt(): Long = prefs.getLong("paired_at", Long.MAX_VALUE)

    /**
     * Tracks recently seen nonces (timestamp:nonce) within the command age window instead of
     * relying solely on sender-clock monotonicity, so duplicate nonces are blocked while an
     * out-of-order or slightly skewed clock command cannot permanently wedge future commands (P7-10).
     */
    @Synchronized fun isReplay(timestamp: Long, nonce: String, now: Long = System.currentTimeMillis()): Boolean {
        val cutoff = now - RemoteLockProtocol.MAX_COMMAND_AGE_MS
        val existing = prefs.getStringSet(KEY_SEEN_NONCES, emptySet()).orEmpty()
        val live = LinkedHashMap<String, Long>()
        for (entry in existing) {
            val sep = entry.indexOf('|')
            if (sep <= 0) continue
            val ts = entry.substring(0, sep).toLongOrNull() ?: continue
            val n = entry.substring(sep + 1)
            if (ts >= cutoff) live[n] = ts
        }
        if (live.containsKey(nonce)) return true
        live[nonce] = timestamp
        // Keep the replay cache bounded to the most recent 200 nonces.
        val trimmed = live.entries
            .sortedByDescending { it.value }
            .take(MAX_TRACKED_NONCES)
            .map { "${it.value}|${it.key}" }
            .toSet()
        prefs.edit()
            .putStringSet(KEY_SEEN_NONCES, trimmed)
            .putLong("last_time", maxOf(prefs.getLong("last_time", 0L), timestamp))
            .putString("last_nonce", nonce)
            .apply()
        return false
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
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "vault_remote_lock_secret_v1"
        const val KEY_SEEN_NONCES = "seen_nonces_v2"
        const val MAX_TRACKED_NONCES = 200
    }
}
