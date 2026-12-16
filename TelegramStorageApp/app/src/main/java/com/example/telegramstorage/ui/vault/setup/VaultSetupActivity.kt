package com.example.telegramstorage.ui.vault.setup

import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.databinding.VaultDActivitySetupBinding
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.vault.hardenPassphraseInput
import com.example.telegramstorage.vault.secureVaultWindow
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class VaultSetupActivity : AppCompatActivity() {
    private val viewModel: VaultSetupViewModel by viewModels()
    private lateinit var binding: VaultDActivitySetupBinding

    private val blockBackUntilSaved = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            binding.vaultDStatus.text = getString(R.string.vault_d_save_recovery_first)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureVaultWindow()
        binding = VaultDActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        binding.vaultDArt.category = FileCategory.PDFS
        binding.vaultDArt.locked = true
        binding.vaultDArt.isClickable = false // the view makes itself clickable; here it is only art
        binding.vaultDArt.isFocusable = false
        binding.vaultDPassphrase.hardenPassphraseInput()
        binding.vaultDConfirm.hardenPassphraseInput()
        onBackPressedDispatcher.addCallback(this, blockBackUntilSaved)

        binding.vaultDCreateButton.setOnClickListener { createVault() }
        binding.vaultDContinueButton.setOnClickListener {
            if (viewModel.state.value is VaultSetupViewModel.UiState.Recovery && binding.vaultDSavedCheck.isChecked) {
                viewModel.consumeRecovery()
                blockBackUntilSaved.isEnabled = false
                setResult(RESULT_OK)
                finish()
            } else {
                binding.vaultDStatus.text = getString(R.string.vault_d_save_recovery_first)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state -> render(state) }
            }
        }
    }

    private fun render(state: VaultSetupViewModel.UiState) {
        when (state) {
            VaultSetupViewModel.UiState.Form -> {
                blockBackUntilSaved.isEnabled = false
                binding.vaultDFormPanel.visibility = View.VISIBLE
                binding.vaultDRecoveryPanel.visibility = View.GONE
                binding.vaultDCreateButton.isEnabled = true
            }
            VaultSetupViewModel.UiState.Creating -> {
                blockBackUntilSaved.isEnabled = true
                binding.vaultDCreateButton.isEnabled = false
                binding.vaultDStatus.text = ""
            }
            is VaultSetupViewModel.UiState.Recovery -> {
                blockBackUntilSaved.isEnabled = true
                binding.vaultDPassphrase.text?.clear()
                binding.vaultDConfirm.text?.clear()
                binding.vaultDFormPanel.visibility = View.GONE
                binding.vaultDRecoveryPanel.visibility = View.VISIBLE
                binding.vaultDRecoveryCode.text = state.recoveryCode
                binding.vaultDStatus.text = ""
            }
            VaultSetupViewModel.UiState.AlreadySetUp -> {
                blockBackUntilSaved.isEnabled = false
                binding.vaultDCreateButton.isEnabled = true
                binding.vaultDStatus.text = getString(R.string.vault_d_already_setup)
            }
            is VaultSetupViewModel.UiState.Error -> {
                blockBackUntilSaved.isEnabled = false
                binding.vaultDCreateButton.isEnabled = true
                binding.vaultDStatus.text = state.message.ifBlank { getString(R.string.vault_d_setup_failed) }
            }
        }
    }

    private fun createVault() {
        val passText = binding.vaultDPassphrase.text
        val confirmText = binding.vaultDConfirm.text
        val pass = CharArray(passText?.length ?: 0).also { if (passText != null) passText.getChars(0, passText.length, it, 0) }
        val confirm = CharArray(confirmText?.length ?: 0).also { if (confirmText != null) confirmText.getChars(0, confirmText.length, it, 0) }
        val error = VaultSetupValidation.validate(pass, confirm)
        confirm.fill('\u0000')
        if (error != null) {
            binding.vaultDStatus.text = error
            pass.fill('\u0000')
            return
        }
        binding.vaultDPassphrase.text?.clear()
        binding.vaultDConfirm.text?.clear()
        viewModel.createVault(pass)
    }
}
