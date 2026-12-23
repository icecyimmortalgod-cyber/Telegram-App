package com.example.telegramstorage.ui.vault.unlock

import com.example.telegramstorage.ui.haptics.Haptics
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.databinding.VaultDActivityUnlockBinding
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.hardenPassphraseInput
import com.example.telegramstorage.vault.intruder.IntruderCamera
import com.example.telegramstorage.vault.intruder.IntruderPhotoStore
import com.example.telegramstorage.vault.intruder.IntruderPolicy
import com.example.telegramstorage.vault.secureVaultWindow
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class VaultUnlockActivity : AppCompatActivity() {
    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var intruderPhotos: IntruderPhotoStore
    private lateinit var binding: VaultDActivityUnlockBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureVaultWindow()
        binding = VaultDActivityUnlockBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        binding.vaultDPassphrase.hardenPassphraseInput()
        binding.vaultDPanicHint.visibility = if (keyManager.state.value == VaultLockState.PANICKED) View.VISIBLE else View.GONE
        binding.vaultDBiometricButton.isEnabled = keyManager.biometricAvailable()
        binding.vaultDBiometricButton.setOnClickListener { biometricUnlock() }
        binding.vaultDPassphraseButton.setOnClickListener { passphraseUnlock() }
        // No fingerprint or face on this phone: hide that button and make the passphrase button the main one.
        if (!keyManager.biometricAvailable()) {
            binding.vaultDBiometricButton.visibility = View.GONE
            binding.vaultDOrLabel.visibility = View.GONE
            binding.vaultDPassphraseButton.apply {
                backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.v2_accent))
                setTextColor(getColor(R.color.v2_on_accent))
                strokeWidth = 0
            }
        }
    }

    override fun onStop() {
        binding.vaultDPassphrase.text?.clear()
        super.onStop()
    }

    private fun biometricUnlock() = lifecycleScope.launch {
        binding.vaultDStatus.text = ""
        binding.vaultDBiometricButton.isEnabled = false
        try {
            handle(keyManager.unlockWithBiometric(this@VaultUnlockActivity))
        } catch (_: Exception) {
            binding.vaultDStatus.text = getString(R.string.vault_d_unlock_failed)
        } finally {
            binding.vaultDBiometricButton.isEnabled = keyManager.biometricAvailable()
        }
    }

    private fun passphraseUnlock() = lifecycleScope.launch {
        val passText = binding.vaultDPassphrase.text
        val chars = CharArray(passText?.length ?: 0).also { if (passText != null) passText.getChars(0, passText.length, it, 0) }
        binding.vaultDPassphrase.text?.clear()
        binding.vaultDPassphraseButton.isEnabled = false
        try {
            handle(keyManager.unlockWithPassphrase(chars))
        } catch (_: Exception) {
            binding.vaultDStatus.text = getString(R.string.vault_d_unlock_failed)
        } finally {
            chars.fill('\u0000')
            binding.vaultDPassphraseButton.isEnabled = true
        }
    }

    /** Opt-in: one silent front-camera picture after a wrong passphrase, encrypted and kept on this phone. */
    private fun maybeTakeIntruderPhoto() {
        val now = System.currentTimeMillis()
        if (!IntruderPolicy.shouldCapture(intruderPhotos.enabled, intruderPhotos.lastCaptureMs, now)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        intruderPhotos.lastCaptureMs = now
        lifecycleScope.launch {
            val jpeg = IntruderCamera(this@VaultUnlockActivity).capture() ?: return@launch
            withContext(Dispatchers.IO) { runCatching { intruderPhotos.save(jpeg, now) } }
            jpeg.fill(0)
        }
    }

    /** "That passphrase is incorrect." plus how many tries are left before a wait, when that is known. */
    private fun wrongPassphraseText(): String {
        val base = getString(R.string.vault_d_wrong_passphrase)
        val left = keyManager.freeAttemptsLeft()
        return when {
            left < 0 -> base
            left == 0 -> base + " " + getString(R.string.vault_d_next_try_waits)
            else -> base + " " + resources.getQuantityString(R.plurals.vault_d_tries_left, left, left)
        }
    }

    private fun handle(result: UnlockResult) {
        when (result) {
            UnlockResult.Success -> { Haptics.success(binding.root); setResult(RESULT_OK); finish() }
            UnlockResult.WrongPassphrase -> {
                Haptics.error(binding.root)
                binding.vaultDStatus.text = wrongPassphraseText()
                maybeTakeIntruderPhoto()
            }
            UnlockResult.Cancelled -> binding.vaultDStatus.text = getString(R.string.vault_d_biometric_cancelled)
            UnlockResult.BiometricUnavailable -> binding.vaultDStatus.text = getString(R.string.vault_d_biometric_unavailable)
            UnlockResult.NotSetUp -> binding.vaultDStatus.text = getString(R.string.vault_d_not_setup)
            is UnlockResult.Throttled -> {
                Haptics.error(binding.root)
                binding.vaultDStatus.text = getString(R.string.vault_d_wait, (result.waitMs / 1000L).coerceAtLeast(1L))
            }
            is UnlockResult.Failure -> binding.vaultDStatus.text = result.message
        }
    }
}
