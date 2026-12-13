package com.example.telegramstorage.ui.vault.unlock

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import com.example.telegramstorage.ui.main.Glass
import android.widget.TextView
import android.widget.Space
import android.widget.GridLayout
import android.view.HapticFeedbackConstants
import android.view.Gravity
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
        setupKeypad()
    }

    /** The design's keypad. It only types into the passphrase field, so the passphrase rules stay as they are. */
    private fun setupKeypad() {
        val d = resources.displayMetrics.density
        fun px(dp: Int) = (dp * d).toInt()
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", DELETE).forEach { key ->
            val view: View = if (key.isEmpty()) Space(this) else TextView(this).apply {
                text = key
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.warm_white))
                Glass.apply(this, 28f)
                isClickable = true
                isFocusable = true
                foreground = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless)).let { a ->
                    a.getDrawable(0).also { a.recycle() }
                }
                if (key == DELETE) contentDescription = getString(R.string.vault_d_delete_digit)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    type(key)
                }
            }
            binding.vaultDKeypad.addView(view, GridLayout.LayoutParams().apply {
                width = px(72)
                height = px(56)
                setMargins(px(6), px(6), px(6), px(6))
            })
        }
    }

    private fun type(key: String) {
        val field = binding.vaultDPassphrase
        val text = field.text ?: return
        if (key != DELETE) text.append(key) else if (text.isNotEmpty()) text.delete(text.length - 1, text.length)
        field.setSelection(field.text?.length ?: 0)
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

    private fun handle(result: UnlockResult) {
        when (result) {
            UnlockResult.Success -> { setResult(RESULT_OK); finish() }
            UnlockResult.WrongPassphrase -> {
                binding.vaultDStatus.text = getString(R.string.vault_d_wrong_passphrase)
                maybeTakeIntruderPhoto()
            }
            UnlockResult.Cancelled -> binding.vaultDStatus.text = getString(R.string.vault_d_biometric_cancelled)
            UnlockResult.BiometricUnavailable -> binding.vaultDStatus.text = getString(R.string.vault_d_biometric_unavailable)
            UnlockResult.NotSetUp -> binding.vaultDStatus.text = getString(R.string.vault_d_not_setup)
            is UnlockResult.Throttled -> binding.vaultDStatus.text = getString(R.string.vault_d_wait, (result.waitMs / 1000L).coerceAtLeast(1L))
            is UnlockResult.Failure -> binding.vaultDStatus.text = result.message
        }
    }

    private companion object {
        const val DELETE = "⌫"
    }
}
