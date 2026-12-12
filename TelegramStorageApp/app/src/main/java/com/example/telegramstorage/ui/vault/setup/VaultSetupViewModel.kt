package com.example.telegramstorage.ui.vault.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.VaultKeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Holds the one-time recovery code across configuration changes (e.g. screen rotation) while the
 * user writes it down, and clears it as soon as the user confirms or leaves setup.
 */
@HiltViewModel
class VaultSetupViewModel @Inject constructor(
    private val keyManager: VaultKeyManager,
) : ViewModel() {

    sealed class UiState {
        object Form : UiState()
        object Creating : UiState()
        data class Recovery(val recoveryCode: String) : UiState()
        data class Error(val message: String) : UiState()
        object AlreadySetUp : UiState()
    }

    private val _state = MutableStateFlow<UiState>(UiState.Form)
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun createVault(passphrase: CharArray) {
        if (_state.value is UiState.Creating || _state.value is UiState.Recovery) {
            passphrase.fill('\u0000')
            return
        }
        _state.value = UiState.Creating
        viewModelScope.launch {
            try {
                when (val result = keyManager.setUp(passphrase)) {
                    is SetupResult.Success -> _state.value = UiState.Recovery(result.recoveryCode)
                    SetupResult.AlreadySetUp -> _state.value = UiState.AlreadySetUp
                    is SetupResult.Failure -> _state.value = UiState.Error(result.message)
                }
            } catch (_: Exception) {
                _state.value = UiState.Error("")
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun consumeRecovery() {
        _state.value = UiState.Form
    }

    override fun onCleared() {
        _state.value = UiState.Form
        super.onCleared()
    }
}
