package com.example.telegramstorage.security

import com.example.telegramstorage.ui.haptics.Haptics
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.applySystemBarPadding
import com.google.android.material.button.MaterialButton

/**
 * The lock screen. It shows the system unlock prompt (fingerprint or face, with the phone's PIN /
 * pattern / password as fallback); the app has no PIN of its own. Two modes:
 *  - [MODE_UNLOCK] (default): shown over the app until the unlock succeeds. Back sends the app to the
 *    background; it cannot be used to get past the lock.
 *  - [MODE_CONFIRM]: used from Settings before turning the lock on or off (result OK when it succeeded).
 */
class LockActivity : AppCompatActivity() {

    private lateinit var messageView: TextView
    private lateinit var prompt: BiometricPrompt

    private var mode = MODE_UNLOCK
    private var prompting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_UNLOCK
        buildUi()
        prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mode == MODE_UNLOCK) {
                    moveTaskToBack(true) // to the home screen; the lock stays in place
                } else {
                    setResult(RESULT_CANCELED)
                    finish()
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        // Post so the window is up before the system prompt is shown.
        window.decorView.post {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) showPrompt()
        }
    }

    override fun onStop() {
        if (prompting && !isChangingConfigurations) prompt.cancelAuthentication()
        super.onStop()
    }

    override fun onDestroy() {
        if (mode == MODE_UNLOCK && !isChangingConfigurations) AppLock.lockScreenClosed()
        super.onDestroy()
    }

    // ---- UI ------------------------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.background))
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        root.applySystemBarPadding()
        root.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_logo)
                contentDescription = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(72), dp(72)),
        )
        root.addView(
            TextView(this).apply {
                textSize = 22f
                setTextColor(getColor(R.color.on_surface))
                gravity = Gravity.CENTER
                setText(if (mode == MODE_UNLOCK) R.string.lock_title else R.string.lock_confirm_title)
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) },
        )
        messageView = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            gravity = Gravity.CENTER
            setText(R.string.lock_hint)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(messageView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(
            MaterialButton(this).apply {
                setText(R.string.lock_unlock_button)
                setOnClickListener { showPrompt() }
            },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(28) },
        )
        setContentView(root)
    }

    private fun showError(text: CharSequence) {
        messageView.text = text
        messageView.setTextColor(getColor(R.color.error))
    }

    private fun showNeutralHint() {
        messageView.setText(R.string.lock_hint)
        messageView.setTextColor(getColor(R.color.text_secondary))
    }

    // ---- System prompt -------------------------------------------------------

    private fun showPrompt() {
        if (prompting || isFinishing) return
        prompting = true
        showNeutralHint()
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(if (mode == MODE_UNLOCK) R.string.lock_prompt_title else R.string.lock_confirm_title))
            .setAllowedAuthenticators(AppLock.AUTHENTICATORS) // no negative button: the phone's PIN is the fallback
            .build()
        prompt.authenticate(info)
    }

    private val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            prompting = false
            Haptics.success(window.decorView)
            if (mode == MODE_UNLOCK) {
                AppLock.markUnlocked()
            } else {
                setResult(RESULT_OK)
            }
            finish()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            prompting = false
            when (errorCode) {
                BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL -> screenLockRemoved()
                BiometricPrompt.ERROR_CANCELED,
                BiometricPrompt.ERROR_USER_CANCELED,
                BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                -> showNeutralHint() // dismissed; the Unlock button asks again
                else -> showError(errString) // e.g. too many tries: the system says how long to wait
            }
        }
        // onAuthenticationFailed: a wrong finger/face; the system prompt stays open and counts the tries.
    }

    /** The phone's screen lock was removed while the app lock was on: nothing left to unlock with. */
    private fun screenLockRemoved() {
        // Confirm the OS genuinely reports NONE_ENROLLED before permanently disabling the lock (P7-22).
        if (!AppLock.isDeviceLockRemoved(this)) {
            showError(getString(R.string.lock_hint))
            return
        }
        Toast.makeText(this, R.string.lock_screen_lock_removed, Toast.LENGTH_LONG).show()
        if (mode == MODE_UNLOCK) {
            AppLock.disable()
            AppLock.markUnlocked()
        } else {
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_UNLOCK = "unlock"
        const val MODE_CONFIRM = "confirm"

        fun intent(context: Context, mode: String): Intent =
            Intent(context, LockActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
