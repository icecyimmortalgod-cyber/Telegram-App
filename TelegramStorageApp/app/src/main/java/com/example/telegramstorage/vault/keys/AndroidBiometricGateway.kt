package com.example.telegramstorage.vault.keys

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlin.coroutines.resume

/**
 * Texts of the system prompt. Track B owns no resource files, so they are constants here; the
 * integrator may move them to string resources.
 */
internal object VaultBiometricText {
    const val TITLE = "Unlock Vault"
    const val SUBTITLE = "Use your fingerprint or face"
    const val NEGATIVE_BUTTON = "Use passphrase"
}

/**
 * Biometric unlock with a Keystore RSA-2048 key (StrongBox-backed when supported, otherwise TEE):
 *  - the private half needs user authentication for EVERY use, with STRONG biometrics only;
 *  - it is invalidated when a new biometric is enrolled;
 *  - the public half wraps the vault key with no prompt, so setup does not have to show one.
 */
internal class AndroidBiometricGateway(
    private val context: Context,
    private val alias: String = VaultKeyConfig.BIOMETRIC_KEY_ALIAS,
) : BiometricGateway {

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun isStrongEnrolled(): Boolean = try {
        BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    } catch (e: Exception) {
        false
    }

    override fun isKeyUsable(): Boolean = try {
        keyStore().containsAlias(alias) && decryptCipher() != null
    } catch (e: Exception) { // includes KeyPermanentlyInvalidatedException
        false
    }

    override fun createKeyAndWrap(secret: ByteArray): ByteArray {
        deleteKey()
        val pair = generateBiometricKeyPair()
        val publicKey = KeyFactory.getInstance(pair.public.algorithm)
            .generatePublic(X509EncodedKeySpec(pair.public.encoded))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            publicKey,
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT),
        )
        return cipher.doFinal(secret)
    }

    private fun generateBiometricKeyPair(): KeyPair {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return buildAndGenerate(strongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // Fall back to TEE-backed Keystore when StrongBox is absent.
            } catch (_: ProviderException) {
                // Some OEM StrongBox HALs reject RSA-OAEP biometric keys; fall back to TEE.
            } catch (_: IllegalArgumentException) {
                // Fall back cleanly if StrongBox rejects the key parameters.
            }
        }
        return buildAndGenerate(strongBox = false)
    }

    private fun buildAndGenerate(strongBox: Boolean): KeyPair {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 0 seconds = authenticate for every single use; STRONG biometric only (no device credential).
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
        generator.initialize(builder.build())
        return generator.generateKeyPair()
    }

    override fun deleteKey() {
        try {
            val ks = keyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        } catch (e: Exception) {
            // Nothing more can be done.
        }
    }

    /**
     * Shows the system prompt on [activity] and returns the unwrapped secret. Must be called while the
     * activity is resumed. The caller wipes [BiometricUnwrap.Success.secret].
     */
    suspend fun unwrap(activity: FragmentActivity, wrapped: ByteArray): BiometricUnwrap {
        val cipher: Cipher = try {
            withContext(Dispatchers.Default) { decryptCipher() } ?: return BiometricUnwrap.Unavailable
        } catch (_: KeyPermanentlyInvalidatedException) {
            return BiometricUnwrap.KeyInvalidated
        } catch (_: Exception) {
            return BiometricUnwrap.Unavailable
        }

        return withContext(Dispatchers.Main) {
            if (activity.isFinishing || activity.isDestroyed) {
                return@withContext BiometricUnwrap.Cancelled
            }
            suspendCancellableCoroutine<BiometricUnwrap> { cont ->
                val executor = ContextCompat.getMainExecutor(activity)
                val callback = object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val outcome: BiometricUnwrap = try {
                            val authed = result.cryptoObject?.cipher
                            if (authed == null) {
                                BiometricUnwrap.Failed("Biometric unlock failed")
                            } else {
                                BiometricUnwrap.Success(authed.doFinal(wrapped))
                            }
                        } catch (e: Exception) {
                            BiometricUnwrap.Failed("Biometric unlock failed")
                        }
                        if (cont.isActive) {
                            cont.resume(outcome)
                        } else if (outcome is BiometricUnwrap.Success) {
                            outcome.secret.fill(0)
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (cont.isActive) cont.resume(BiometricErrors.toOutcome(errorCode))
                    }
                }
                val prompt = BiometricPrompt(activity, executor, callback)
                cont.invokeOnCancellation { activity.runOnUiThread { runCatching { prompt.cancelAuthentication() } } }
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(VaultBiometricText.TITLE)
                    .setSubtitle(VaultBiometricText.SUBTITLE)
                    .setNegativeButtonText(VaultBiometricText.NEGATIVE_BUTTON)
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setConfirmationRequired(false)
                    .build()
                try {
                    prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
                } catch (_: IllegalStateException) {
                    if (cont.isActive) cont.resume(BiometricUnwrap.Cancelled)
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(BiometricUnwrap.Unavailable)
                }
            }
        }
    }

    /** A decrypt cipher on the private key, not yet authenticated. Null if there is no key. */
    private fun decryptCipher(): Cipher? {
        val key = keyStore().getKey(alias, null) as? PrivateKey ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key) // throws KeyPermanentlyInvalidatedException if invalidated
        return cipher
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    }
}
