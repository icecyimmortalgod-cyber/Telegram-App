package com.example.telegramstorage.ui.auth

import com.example.telegramstorage.ui.SingleClick
import com.example.telegramstorage.ui.haptics.Haptics
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.api.CredentialStore
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.databinding.ActivityLoginBinding
import com.example.telegramstorage.ui.main.MainActivity
import com.example.telegramstorage.ui.onboarding.OnboardingActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import com.example.telegramstorage.ui.showFromTap

@AndroidEntryPoint
class LoginActivity : AppCompatActivity() {

    @Inject lateinit var credentialStore: CredentialStore

    private lateinit var binding: ActivityLoginBinding
    private val viewModel: AuthViewModel by viewModels()
    private var resetDialog: AlertDialog? = null
    private var welcomePending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (openOnboardingIfNew()) return
        // Protect API hash, verification code, and 2FA password from screenshots and recents snapshots.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdgeInsets()
        bindInputErrorClearing()
        // Only a real launch gets the welcome, not a redirect from another screen.
        welcomePending = savedInstanceState?.getBoolean(STATE_WELCOME) ?: (intent.action == Intent.ACTION_MAIN)
        setUpWelcome()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.errors.collect { msg ->
                        showInlineOrToastError(msg)
                    }
                }
                launch {
                    viewModel.codeResent.collect {
                        Toast.makeText(this@LoginActivity, R.string.auth_code_resent, Toast.LENGTH_SHORT).show()
                    }
                }
                launch {
                    viewModel.inFlight.collect { busy ->
                        applyBusyState(busy, viewModel.authState.value)
                    }
                }
                launch {
                    viewModel.authState.collect { state ->
                        renderState(state)
                    }
                }
            }
        }

        binding.saveCredentialsButton.setOnClickListener {
            val apiIdRaw = binding.apiIdInput.text?.toString().orEmpty()
            val apiHashRaw = binding.apiHashInput.text?.toString().orEmpty().trim()
            val parsedApiId = AuthInputValidation.apiId(apiIdRaw)
            val validHash = AuthInputValidation.apiHash(apiHashRaw)

            binding.apiIdLayout.error = if (parsedApiId == null) getString(R.string.auth_error_invalid_api_id) else null
            binding.apiHashLayout.error = if (!validHash) getString(R.string.auth_error_invalid_api_hash) else null
            if (parsedApiId == null || !validHash) return@setOnClickListener

            viewModel.saveCredentials(parsedApiId, apiHashRaw)
        }

        binding.authActionButton.setOnClickListener {
            if (SingleClick.isRepeat(it)) return@setOnClickListener
            when (viewModel.authState.value) {
                is AuthState.WaitPhone -> {
                    val phone = AuthInputValidation.phone(binding.phoneInput.text?.toString().orEmpty())
                    if (phone == null) {
                        binding.phoneLayout.error = getString(R.string.auth_error_invalid_phone)
                        return@setOnClickListener
                    }
                    binding.phoneLayout.error = null
                    viewModel.sendPhone(phone)
                }
                is AuthState.WaitCode -> {
                    val code = binding.codeInput.text?.toString().orEmpty().trim()
                    if (!AuthInputValidation.code(code)) {
                        binding.codeLayout.error = getString(R.string.auth_error_invalid_code)
                        return@setOnClickListener
                    }
                    binding.codeLayout.error = null
                    viewModel.submitCode(code)
                }
                is AuthState.WaitPassword -> {
                    val password = binding.passwordInput.text?.toString().orEmpty()
                    if (!AuthInputValidation.password(password)) {
                        binding.passwordLayout.error = getString(R.string.auth_error_invalid_password)
                        return@setOnClickListener
                    }
                    binding.passwordLayout.error = null
                    viewModel.submitPassword(password)
                }
                else -> Unit
            }
        }

        binding.resendCodeButton.setOnClickListener { if (!SingleClick.isRepeat(it)) viewModel.resendCode() }
        binding.changePhoneButton.setOnClickListener { viewModel.changePhoneNumber() }
        binding.changeCredentialsButton.setOnClickListener { viewModel.changeApiCredentials() }
        binding.retryButton.setOnClickListener { viewModel.retry() }
        binding.resetButton.setOnClickListener { confirmReset() }
        binding.logoutButton.setOnClickListener { viewModel.logOut() }
    }

    /** New installs see the intro once. Phones that already saved API credentials skip it. */
    private fun openOnboardingIfNew(): Boolean {
        if (OnboardingActivity.wasSeen(this)) return false
        if (credentialStore.load() != null) {
            OnboardingActivity.markSeen(this)
            return false
        }
        startActivity(Intent(this, OnboardingActivity::class.java))
        finish()
        return true
    }

    override fun onDestroy() {
        resetDialog?.dismiss()
        resetDialog = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_WELCOME, welcomePending)
    }

    private fun setUpWelcome() {
        binding.welcomeArt.category = FileCategory.IMAGES
        binding.welcomeArt.art = true
        binding.welcomeOpen.setOnClickListener { dismissWelcome() }
        showWelcome()
        if (welcomePending) fadeIn(binding.welcomeOverlay)
    }

    private fun fadeIn(view: View) {
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(250L).withLayer().start()
    }

    /** Sign-in is hidden, not covered, so only the window's animated background sits behind the welcome. */
    private fun showWelcome() {
        binding.welcomeOverlay.visibility = if (welcomePending) View.VISIBLE else View.GONE
        binding.loginScrollView.visibility = if (welcomePending) View.INVISIBLE else View.VISIBLE
    }

    private fun dismissWelcome() {
        welcomePending = false
        showWelcome()
        if (viewModel.authState.value is AuthState.Ready) openHome() else fadeIn(binding.loginScrollView)
    }

    private fun applyEdgeToEdgeInsets() {
        val overlay = binding.welcomeOverlay
        val overlayLeft = overlay.paddingLeft
        val overlayTop = overlay.paddingTop
        val overlayRight = overlay.paddingRight
        val overlayBottom = overlay.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(overlayLeft + bars.left, overlayTop + bars.top, overlayRight + bars.right, overlayBottom + bars.bottom)
            insets
        }
        val baseLeft = binding.loginScrollView.paddingLeft
        val baseTop = binding.loginScrollView.paddingTop
        val baseRight = binding.loginScrollView.paddingRight
        val baseBottom = binding.loginScrollView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.loginScrollView) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom,
            )
            insets
        }
    }

    private fun bindInputErrorClearing() {
        binding.apiIdInput.doAfterTextChanged { binding.apiIdLayout.error = null }
        binding.apiHashInput.doAfterTextChanged { binding.apiHashLayout.error = null }
        binding.phoneInput.doAfterTextChanged { binding.phoneLayout.error = null }
        binding.codeInput.doAfterTextChanged { binding.codeLayout.error = null }
        binding.passwordInput.doAfterTextChanged { binding.passwordLayout.error = null }
    }

    private fun clearFieldErrors() {
        binding.apiIdLayout.error = null
        binding.apiHashLayout.error = null
        binding.phoneLayout.error = null
        binding.codeLayout.error = null
        binding.passwordLayout.error = null
    }

    /** Shows the error under the current step's field; a toast only when no field is on screen. */
    private fun showInlineOrToastError(msg: String) {
        Haptics.error(binding.root)
        // Set on each view by its own type: the code boxes are not a TextInputLayout.
        when (viewModel.authState.value) {
            is AuthState.WaitPhone -> binding.phoneLayout.error = msg
            is AuthState.WaitCode -> binding.codeLayout.error = msg
            is AuthState.WaitPassword -> binding.passwordLayout.error = msg
            is AuthState.NeedsApiCredentials -> binding.apiHashLayout.error = msg
            else -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun renderState(state: AuthState) {
        clearFieldErrors()
        when (state) {
            is AuthState.Initializing -> showInitializing()
            is AuthState.NeedsApiCredentials -> showCredentialsInputs()
            is AuthState.WaitPhone -> showPhoneInputs()
            is AuthState.WaitCode -> showCodeInputs(state.phoneNumber)
            is AuthState.WaitPassword -> showPasswordInputs(state.hint)
            is AuthState.Ready -> showAuthorized()
            is AuthState.LoggingOut -> {
                hideAllCardsAndActions()
                binding.statusText.text = getString(R.string.auth_status_logging_out)
            }
            is AuthState.Closed -> {
                hideAllCardsAndActions()
                binding.statusText.text = getString(R.string.auth_status_initializing)
            }
            is AuthState.Failed -> showFailed(state)
        }
        renderStep(state)
        applyBusyState(viewModel.inFlight.value, state)
    }

    /** The title and the four step dots follow the sign-in step. */
    private fun renderStep(state: AuthState) {
        val step = when (state) {
            is AuthState.NeedsApiCredentials -> 1
            is AuthState.WaitPhone -> 2
            is AuthState.WaitCode -> 3
            is AuthState.WaitPassword -> 4
            else -> 0
        }
        binding.titleText.setText(
            when (step) {
                1 -> R.string.auth_title_connect
                3 -> R.string.auth_title_verify
                4 -> R.string.auth_title_password
                else -> R.string.auth_title
            }
        )
        binding.stepDots.visibility = if (step == 0) View.GONE else View.VISIBLE
        for (i in 0 until binding.stepDots.childCount) binding.stepDots.getChildAt(i).isSelected = i < step
    }

    private fun applyBusyState(busy: Boolean, state: AuthState) {
        val loadingState = state is AuthState.Initializing ||
            state is AuthState.LoggingOut ||
            state is AuthState.Closed
        // Start-up shows the form's shape; the spinner is for a button press that is in flight.
        binding.formSkeleton.visibility = if (loadingState) View.VISIBLE else View.GONE
        binding.loadingIndicator.visibility = if (busy && !loadingState) View.VISIBLE else View.GONE

        val interactive = !busy
        binding.apiIdLayout.isEnabled = interactive
        binding.apiHashLayout.isEnabled = interactive
        binding.saveCredentialsButton.isEnabled = interactive
        binding.phoneLayout.isEnabled = interactive
        binding.codeLayout.isEnabled = interactive
        binding.passwordLayout.isEnabled = interactive
        binding.authActionButton.isEnabled = interactive
        binding.resendCodeButton.isEnabled = interactive
        binding.changePhoneButton.isEnabled = interactive
        binding.changeCredentialsButton.isEnabled = interactive
        binding.retryButton.isEnabled = interactive
        binding.resetButton.isEnabled = interactive
        binding.logoutButton.isEnabled = interactive
    }

    private fun hideAllCardsAndActions() {
        binding.statusText.visibility = View.VISIBLE
        binding.credentialsCard.visibility = View.GONE
        binding.authCard.visibility = View.GONE
        binding.phoneLayout.visibility = View.GONE
        binding.codeLayout.visibility = View.GONE
        binding.passwordLayout.visibility = View.GONE
        binding.resendCodeButton.visibility = View.GONE
        binding.changePhoneButton.visibility = View.GONE
        binding.changeCredentialsButton.visibility = View.GONE
        binding.retryButton.visibility = View.GONE
        binding.resetButton.visibility = View.GONE
        binding.logoutButton.visibility = View.GONE
    }

    private fun showInitializing() {
        hideAllCardsAndActions()
        binding.statusText.text = getString(R.string.auth_status_initializing)
    }

    private fun showCredentialsInputs() {
        hideAllCardsAndActions()
        binding.credentialsCard.visibility = View.VISIBLE
        binding.statusText.visibility = View.GONE // the field label already says this
    }

    private fun showPhoneInputs() {
        hideAllCardsAndActions()
        binding.authCard.visibility = View.VISIBLE
        binding.phoneLayout.visibility = View.VISIBLE
        binding.authActionButton.visibility = View.VISIBLE
        binding.authActionButton.text = getString(R.string.auth_send_code)
        binding.changeCredentialsButton.visibility = View.VISIBLE
        binding.statusText.visibility = View.GONE // the field label already says this
    }

    private fun showCodeInputs(phoneNumber: String?) {
        hideAllCardsAndActions()
        binding.authCard.visibility = View.VISIBLE
        binding.codeLayout.visibility = View.VISIBLE
        binding.authActionButton.visibility = View.VISIBLE
        binding.authActionButton.text = getString(R.string.auth_sign_in)
        binding.resendCodeButton.visibility = View.VISIBLE
        binding.changePhoneButton.visibility = View.VISIBLE
        binding.changeCredentialsButton.visibility = View.VISIBLE
        binding.statusText.text = if (!phoneNumber.isNullOrBlank()) {
            getString(R.string.auth_status_waiting_code_for, phoneNumber)
        } else {
            getString(R.string.auth_status_waiting_code)
        }
    }

    private fun showPasswordInputs(hint: String?) {
        hideAllCardsAndActions()
        binding.authCard.visibility = View.VISIBLE
        binding.passwordLayout.visibility = View.VISIBLE
        binding.passwordLayout.helperText = if (!hint.isNullOrBlank()) {
            getString(R.string.auth_password_hint_label, hint)
        } else {
            null
        }
        binding.authActionButton.visibility = View.VISIBLE
        binding.authActionButton.text = getString(R.string.auth_submit_password)
        binding.changePhoneButton.visibility = View.VISIBLE
        binding.changeCredentialsButton.visibility = View.VISIBLE
        binding.statusText.visibility = View.GONE // the field label already says this
    }

    private fun showFailed(state: AuthState.Failed) {
        hideAllCardsAndActions()
        binding.statusText.text = getString(R.string.auth_error, state.message)
        binding.retryButton.visibility = View.VISIBLE
        binding.resetButton.visibility = if (state.canReset) View.VISIBLE else View.GONE
        binding.changeCredentialsButton.visibility = View.VISIBLE

        if (viewModel.consumeFailedAlert(state)) {
            Toast.makeText(this, state.message, Toast.LENGTH_LONG).show()
            if (state.canReset) confirmReset()
        }
    }

    private fun showAuthorized() {
        hideAllCardsAndActions()
        binding.statusText.text = getString(R.string.auth_status_ready)
        binding.logoutButton.visibility = View.VISIBLE

        // A signed-in user stays on the welcome until they tap its button.
        if (!welcomePending) openHome()
    }

    private fun openHome() {
        if (isFinishing) return
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    /** The local database can't be opened (e.g. its key was lost): offer to wipe it and log in again. */
    private fun confirmReset() {
        if (isFinishing || isDestroyed || resetDialog?.isShowing == true) return
        resetDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reset_title)
            .setMessage(R.string.reset_message)
            .setPositiveButton(R.string.reset_confirm) { _, _ -> viewModel.resetLocalData() }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { resetDialog = null }
            .showFromTap()
    }

    private companion object {
        const val STATE_WELCOME = "welcome_pending"
    }
}
