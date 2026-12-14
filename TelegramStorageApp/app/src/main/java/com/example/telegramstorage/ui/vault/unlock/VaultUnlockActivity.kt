package com.example.telegramstorage.ui.vault.unlock

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.databinding.VaultDActivityUnlockBinding
import com.example.telegramstorage.ui.Haptics
import com.example.telegramstorage.ui.IdempotencyGuard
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
        Haptics.attachPressFeedback(binding.vaultDBiometricButton, downScale = 0.97f)
        Haptics.attachPressFeedback(binding.vaultDPassphraseButton, downScale = 0.97f)
        binding.vaultDBiometricButton.setOnClickListener {
            if (IdempotencyGuard.runOnce("vault_biometric")) biometricUnlock()
        }
        binding.vaultDPassphraseButton.setOnClickListener {
            if (IdempotencyGuard.runOnce("vault_passphrase")) passphraseUnlock()
        }
        binding.vaultDArt.category = FileCategory.PDFS // the design's green folder
        binding.vaultDArt.locked = true
        binding.vaultDArt.isClickable = false // the view makes itself clickable; here it is only art
        binding.vaultDArt.isFocusable = false
    }

    override fun onStop() {
        binding.vaultDPassphrase.text?.clear()
        super.onStop()
    }

    private fun biometricUnlock() = lifecycleScope.launch {
        binding.vaultDStatus.cancelCountdown()
        binding.vaultDStatus.text = ""
        binding.vaultDBiometricButton.isEnabled = false
        try {
            handle(keyManager.unlockWithBiometric(this@VaultUnlockActivity))
        } catch (_: Exception) {
            Haptics.reject(binding.vaultDStatus)
            binding.vaultDStatus.text = getString(R.string.vault_d_unlock_failed)
        } finally {
            binding.vaultDBiometricButton.isEnabled = keyManager.biometricAvailable()
        }
    }

    private fun passphraseUnlock() = lifecycleScope.launch {
        binding.vaultDStatus.cancelCountdown()
        val passText = binding.vaultDPassphrase.text
        val chars = CharArray(passText?.length ?: 0).also { if (passText != null) passText.getChars(0, passText.length, it, 0) }
        binding.vaultDPassphrase.text?.clear()
        binding.vaultDPassphraseButton.isEnabled = false
        try {
            handle(keyManager.unlockWithPassphrase(chars))
        } catch (_: Exception) {
            Haptics.reject(binding.vaultDStatus)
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

    private fun handle(result: UnlockResult) {
        when (result) {
            UnlockResult.Success -> {
                Haptics.confirm(binding.root)
                setResult(RESULT_OK)
                finish()
            }
            UnlockResult.WrongPassphrase -> {
                Haptics.reject(binding.vaultDStatus)
                binding.vaultDStatus.text = getString(R.string.vault_d_wrong_passphrase)
                maybeTakeIntruderPhoto()
            }
            UnlockResult.Cancelled -> {
                Haptics.tap(binding.vaultDStatus)
                binding.vaultDStatus.text = getString(R.string.vault_d_biometric_cancelled)
            }
            UnlockResult.BiometricUnavailable -> {
                Haptics.reject(binding.vaultDStatus)
                binding.vaultDStatus.text = getString(R.string.vault_d_biometric_unavailable)
            }
            UnlockResult.NotSetUp -> {
                Haptics.reject(binding.vaultDStatus)
                binding.vaultDStatus.text = getString(R.string.vault_d_not_setup)
            }
            is UnlockResult.Throttled -> {
                Haptics.reject(binding.vaultDStatus)
                val secs = (result.waitMs / 1000L).coerceAtLeast(1L).toInt()
                binding.vaultDStatus.startCountdown(
                    seconds = secs,
                    formatter = { left ->
                        if (left > 0) getString(R.string.vault_d_wait, left.toLong()) else ""
                    },
                )
            }
            is UnlockResult.Failure -> {
                Haptics.reject(binding.vaultDStatus)
                binding.vaultDStatus.text = result.message
            }
        }
    }
}
