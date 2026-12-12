package com.example.telegramstorage.api

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM encryption with a non-exportable key that lives in the Android Keystore.
 * Output format: `gcm:<base64 iv>:<base64 ciphertext>`.
 */
internal class KeystoreCrypto(private val alias: String) : SecretCipher {

    override fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return "gcm:" + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)
    }

    override fun decrypt(blob: String): ByteArray {
        val parts = blob.split(':')
        if (parts.size != 3 || parts[0] != "gcm") {
            throw KeyPermanentFailureException("Unknown key format")
        }
        val iv = try {
            Base64.decode(parts[1], Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw KeyPermanentFailureException("Corrupt IV encoding", e)
        }
        val ciphertext = try {
            Base64.decode(parts[2], Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw KeyPermanentFailureException("Corrupt ciphertext encoding", e)
        }
        if (iv.isEmpty() || ciphertext.isEmpty()) {
            throw KeyPermanentFailureException("Empty encrypted payload")
        }

        val key = existingKey() ?: throw KeyPermanentFailureException("Keystore key is gone")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        return try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ciphertext)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyPermanentFailureException("Keystore key permanently invalidated", e)
        }
    }

    override fun deleteKey() {
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null); deleteEntry(alias) }
        } catch (_: Exception) {
        }
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
