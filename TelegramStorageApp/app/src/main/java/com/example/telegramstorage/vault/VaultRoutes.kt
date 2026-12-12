package com.example.telegramstorage.vault

import android.content.Context
import android.content.Intent
import com.example.telegramstorage.ui.vault.browser.VaultBrowserActivity
import com.example.telegramstorage.ui.vault.setup.VaultSetupActivity
import com.example.telegramstorage.ui.vault.unlock.VaultUnlockActivity
import com.example.telegramstorage.ui.vault.viewer.VaultViewerActivity

/**
 * How vault screens open each other. FROZEN (Step 0): the activities are already declared in the
 * manifest, so tracks never edit it.
 *
 * Flow contract (each screen behaves exactly like this, so they work before they are merged):
 *  - [browser] is the entry point. If the vault is NOT_SET_UP it starts [setup] for a result; if it
 *    is LOCKED or PANICKED it starts [unlock] for a result. Either returns RESULT_OK only when the
 *    state is then UNLOCKED. RESULT_CANCELED means the browser finishes.
 *  - [setup] shows the one-time recovery code, makes the user confirm they saved it, and only then
 *    returns RESULT_OK.
 *  - [viewer] needs UNLOCKED. If it is started while not unlocked it finishes at once.
 */
object VaultRoutes {
    const val EXTRA_ENTRY_ID = "com.example.telegramstorage.vault.ENTRY_ID"
    const val EXTRA_PICK_PRIVATE = "com.example.telegramstorage.vault.PICK_PRIVATE"

    fun browser(context: Context, pickPrivate: Boolean = false): Intent =
        Intent(context, VaultBrowserActivity::class.java).apply {
            if (pickPrivate) putExtra(EXTRA_PICK_PRIVATE, true)
        }

    fun setup(context: Context): Intent = Intent(context, VaultSetupActivity::class.java)

    fun unlock(context: Context): Intent = Intent(context, VaultUnlockActivity::class.java)

    fun viewer(context: Context, entryId: String): Intent =
        Intent(context, VaultViewerActivity::class.java).putExtra(EXTRA_ENTRY_ID, entryId)
}
