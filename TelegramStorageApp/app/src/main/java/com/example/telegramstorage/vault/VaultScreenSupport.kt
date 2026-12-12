package com.example.telegramstorage.vault

import android.os.Build
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * Shared helpers every vault screen uses.
 */

private val BLOCK_CLIPBOARD_ACTION_MODE = object : ActionMode.Callback {
    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false
    override fun onDestroyActionMode(mode: ActionMode?) = Unit
}

/**
 * Blocks screenshots and screen recording and blanks this screen in the recent-apps preview.
 * Call it in onCreate BEFORE setContentView. EVERY vault screen calls it, including setup (it shows
 * the recovery code) and unlock (the passphrase is typed there).
 */
fun AppCompatActivity.secureVaultWindow() {
    window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
}

/**
 * Hardens a Vault secret input field: asks the keyboard not to learn typed words
 * ([EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]), disables autofill and view-state saving, and
 * optionally blocks copy/cut/paste/share menus on passphrase fields.
 */
fun EditText.hardenPassphraseInput(blockClipboard: Boolean = true) {
    imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    isSaveEnabled = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    if (blockClipboard) {
        isLongClickable = false
        setTextIsSelectable(false)
        customSelectionActionModeCallback = BLOCK_CLIPBOARD_ACTION_MODE
        customInsertionActionModeCallback = BLOCK_CLIPBOARD_ACTION_MODE
    }
}

/**
 * For screens that show vault content (browser, viewer): finish as soon as the vault is no longer
 * UNLOCKED (locked, panicked), including when it happened while the screen was in the background.
 * Do NOT use it on setup or unlock, which are opened while not unlocked.
 */
fun AppCompatActivity.finishWhenVaultLeavesUnlocked(keyManager: VaultKeyManager) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            keyManager.state.first { it != VaultLockState.UNLOCKED }
            finish()
        }
    }
}
