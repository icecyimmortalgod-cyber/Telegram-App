package com.example.telegramstorage.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authService: AuthService,
) : ViewModel() {

    val authState: StateFlow<AuthState> =
        authService.state.stateIn(viewModelScope, SharingStarted.Eagerly, AuthState.Initializing)

    val errors = authService.errors

    private val _inFlight = MutableStateFlow(false)
    val inFlight: StateFlow<Boolean> = _inFlight.asStateFlow()

    private val _codeResent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val codeResent: SharedFlow<Unit> = _codeResent.asSharedFlow()

    private var handledFailedState: AuthState.Failed? = null

    init {
        viewModelScope.launch {
            authService.start()
        }
        viewModelScope.launch {
            authState.collect { state ->
                if (state !is AuthState.Failed) {
                    handledFailedState = null
                }
            }
        }
    }

    /**
     * Returns true once per distinct [AuthState.Failed] so configuration changes or returning from
     * background do not repeatedly re-toast or re-open the reset confirmation dialog.
     */
    fun consumeFailedAlert(state: AuthState.Failed): Boolean {
        if (handledFailedState == state) return false
        handledFailedState = state
        return true
    }

    fun saveCredentials(apiId: Int, apiHash: String) {
        if (apiId <= 0) return
        launchAction {
            authService.submitApiCredentials(apiId, apiHash)
        }
    }

    fun sendPhone(phone: String) {
        launchAction {
            authService.submitPhone(phone)
        }
    }

    fun submitCode(code: String) {
        launchAction {
            authService.submitCode(code)
        }
    }

    fun submitPassword(password: String) {
        launchAction {
            authService.submitPassword(password)
        }
    }

    fun resendCode() {
        launchAction {
            if (authService.resendCode()) {
                _codeResent.tryEmit(Unit)
            }
        }
    }

    fun changePhoneNumber() {
        launchAction {
            authService.changePhoneNumber()
        }
    }

    fun changeApiCredentials() {
        launchAction {
            authService.changeApiCredentials()
        }
    }

    fun retry() {
        launchAction {
            authService.retry()
        }
    }

    /** Wipe TDLib's local database and key, then restart the login flow. */
    fun resetLocalData() {
        launchAction {
            authService.resetLocalData()
        }
    }

    fun logOut() {
        launchAction {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                authService.logOut()
            }
        }
    }

    private fun launchAction(block: suspend () -> Unit) {
        if (_inFlight.value) return
        _inFlight.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                _inFlight.value = false
            }
        }
    }
}
