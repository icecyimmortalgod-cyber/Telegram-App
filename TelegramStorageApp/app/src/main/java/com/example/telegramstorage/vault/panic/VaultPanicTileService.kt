package com.example.telegramstorage.vault.panic

import android.app.AlertDialog
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.example.telegramstorage.R
import com.example.telegramstorage.vault.VaultKeyManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Quick Settings tile for the panic button (Android 7.0+; the manifest entry already exists).
 *
 * Phone unlocked: a tap asks for confirmation first (a tile is easy to hit by accident).
 * Phone locked: a tap panics at once. Panic only ever protects, and a dialog cannot be relied on
 * over the lock screen. The panic is always SOFT; it runs on an app-wide scope, so it finishes even
 * if the service is destroyed straight away.
 */
@AndroidEntryPoint
@RequiresApi(Build.VERSION_CODES.N)
class VaultPanicTileService : TileService() {

    @Inject lateinit var panicTrigger: VaultPanicTrigger

    @Inject lateinit var keyManager: VaultKeyManager

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!keyManager.isSetUp()) {
            refreshTile()
            return
        }
        if (isLocked) {
            panicTrigger.fire(hard = false)
            refreshTile()
        } else {
            showConfirmDialog()
        }
    }

    private fun showConfirmDialog() {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.vault_g_confirm_title)
            .setMessage(R.string.vault_g_confirm_message)
            .setNegativeButton(R.string.vault_g_confirm_no, null)
            .setPositiveButton(R.string.vault_g_confirm_yes) { _, _ -> panicTrigger.fire(hard = false) }
            .create()
        showDialog(dialog)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val ready = keyManager.isSetUp()
        tile.state = if (ready) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.label = getString(R.string.vault_g_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.vault_g_ic_panic)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (ready) R.string.vault_g_tile_ready else R.string.vault_g_tile_unavailable)
        }
        tile.updateTile()
    }
}
