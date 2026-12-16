package com.example.telegramstorage.ui.vault.intruder

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.format.DateFormat
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.finishWhenVaultLeavesUnlocked
import com.example.telegramstorage.vault.intruder.IntruderPhotoStore
import com.example.telegramstorage.vault.secureVaultWindow
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import dagger.hilt.android.AndroidEntryPoint
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.telegramstorage.ui.showFromTap

/**
 * Vault "Intruder photos": turn the feature on or off and look at the photos taken after a wrong
 * Vault passphrase. Only reachable while the Vault is unlocked; photos stay on this phone.
 */
@AndroidEntryPoint
class IntruderPhotosActivity : AppCompatActivity() {

    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var store: IntruderPhotoStore

    private lateinit var toggle: MaterialSwitch
    private lateinit var photoList: LinearLayout

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            store.enabled = true
        } else {
            store.enabled = false
            toast(getString(R.string.intruder_permission_denied))
        }
        syncToggle()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureVaultWindow()
        if (keyManager.state.value != VaultLockState.UNLOCKED) {
            toast(getString(R.string.intruder_unlock_first))
            finish()
            return
        }
        finishWhenVaultLeavesUnlocked(keyManager)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(text(getString(R.string.intruder_title), 26f, R.color.warm_white, bold = true))
        root.addView(text(getString(R.string.intruder_intro), 14f, R.color.warm_white).apply { setPadding(0, pad / 2, 0, pad) })

        toggle = MaterialSwitch(this).apply {
            text = getString(R.string.intruder_toggle)
            setTextColor(getColor(R.color.warm_white))
            setOnCheckedChangeListener { button, checked ->
                if (!button.isPressed) return@setOnCheckedChangeListener
                if (checked) turnOn() else store.enabled = false
            }
        }
        root.addView(toggle)

        photoList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(photoList, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })

        setContentView(ScrollView(this).apply { addView(root, ViewGroup.LayoutParams(-1, -2)) })
        applySystemBarInsets(root)
        syncToggle()
    }

    override fun onResume() {
        super.onResume()
        if (::photoList.isInitialized) showPhotos()
    }

    private fun turnOn() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            store.enabled = true
            syncToggle()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun syncToggle() {
        val on = store.enabled &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        toggle.isChecked = on
    }

    private fun showPhotos() {
        photoList.removeAllViews()
        val times = store.list()
        if (times.isEmpty()) {
            photoList.addView(text(getString(R.string.intruder_none), 14f, R.color.warm_white))
            return
        }
        lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                times.mapNotNull { t ->
                    val bytes = store.readJpeg(t) ?: return@mapNotNull null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { t to it }
                }
            }
            photoList.removeAllViews()
            val pad = (8 * resources.displayMetrics.density).toInt()
            for ((time, bitmap) in decoded) {
                photoList.addView(
                    text(DateFormat.format("d MMM yyyy, HH:mm:ss", Date(time)).toString(), 14f, R.color.warm_white).apply {
                        setPadding(0, pad, 0, pad / 2)
                    },
                )
                photoList.addView(
                    ImageView(this@IntruderPhotosActivity).apply {
                        setImageBitmap(bitmap)
                        adjustViewBounds = true
                        contentDescription = getString(R.string.intruder_photo_description)
                    },
                    LinearLayout.LayoutParams(-1, -2),
                )
            }
            photoList.addView(
                MaterialButton(this@IntruderPhotosActivity).apply {
                    text = getString(R.string.intruder_delete_all)
                    isAllCaps = false
                    setOnClickListener { confirmDeleteAll() }
                },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad * 2 },
            )
        }
    }

    private fun confirmDeleteAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.intruder_delete_title)
            .setMessage(R.string.intruder_delete_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.intruder_delete_all) { _, _ ->
                store.deleteAll()
                showPhotos()
            }
            .showFromTap()
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(getColor(color))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun toast(message: String) = android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
}
