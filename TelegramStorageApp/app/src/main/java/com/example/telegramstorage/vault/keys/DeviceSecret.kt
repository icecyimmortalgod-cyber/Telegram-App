package com.example.telegramstorage.vault.keys

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** The device secret key is gone or unusable (hard panic, a wiped Keystore, a restored backup). */
internal class DeviceSecretMissingException : Exception("Device secret is missing")

/** A transient Android Keystore failure (distinct from the key genuinely being absent). */
internal class DeviceSecretErrorException(cause: Throwable) : Exception("Keystore error", cause)

/**
 * A secret that never leaves this phone's Keystore (StrongBox-backed when supported, otherwise TEE).
 * The passphrase unlock runs its slow-KDF output through [mac], so stealing the header file is
 * useless without this phone, and destroying the key ([destroy], used by the hard panic) makes the
 * passphrase wrap undecryptable on this phone.
 */
internal interface DeviceSecret {
    fun exists(): Boolean

    /** Make a fresh random key, replacing any existing one. */
    fun create()

    /** HMAC-SHA256 under the device key. Throws [DeviceSecretMissingException] if there is none. */
    fun mac(data: ByteArray): ByteArray

    /** Delete the key. Never throws. */
    fun destroy()
}

/** A non-exportable HMAC-SHA256 key in the Android Keystore (API 23+; StrongBox when available). */
internal class KeystoreDeviceSecret(
    private val alias: String = VaultKeyConfig.DEVICE_SECRET_ALIAS,
) : DeviceSecret {

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun exists(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (e: Exception) {
        false
    }

    override fun create() {
        val ks = keyStore()
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generateKey(strongBox = true)
                return
            } catch (_: StrongBoxUnavailableException) {
                // Fall back to TEE-backed Keystore on phones without a StrongBox chip.
            } catch (_: ProviderException) {
                // Some OEM StrongBox HALs reject HMAC generation; fall back cleanly to TEE.
            } catch (_: IllegalArgumentException) {
                // Fall back cleanly if StrongBox rejects the key parameters.
            }
        }
        generateKey(strongBox = false)
    }

    private fun generateKey(strongBox: Boolean) {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.init(builder.build())
        generator.generateKey()
    }

    override fun mac(data: ByteArray): ByteArray {
        val ks = try {
            keyStore()
        } catch (e: Exception) {
            throw DeviceSecretErrorException(e)
        }
        val hasAlias = try {
            ks.containsAlias(alias)
        } catch (e: Exception) {
            throw DeviceSecretErrorException(e)
        }
        if (!hasAlias) throw DeviceSecretMissingException()
        val key = try {
            ks.getKey(alias, null) as? SecretKey
        } catch (e: Exception) {
            throw DeviceSecretErrorException(e)
        } ?: throw DeviceSecretMissingException()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        return mac.doFinal(data)
    }

    override fun destroy() {
        try {
            val ks = keyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        } catch (e: Exception) {
            // Nothing more can be done; the caller carries on.
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
