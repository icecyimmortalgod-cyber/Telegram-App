package com.example.telegramstorage.ui.vault.browser

import com.example.telegramstorage.ui.main.Glass
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.release.DeviceRiskScanner
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultRoutes
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.finishWhenVaultLeavesUnlocked
import com.example.telegramstorage.vault.keys.VaultAutoLock
import com.example.telegramstorage.vault.panic.ShakeSensor
import com.example.telegramstorage.vault.panic.VaultPanicButton
import com.example.telegramstorage.vault.panic.VaultPanicTrigger
import com.example.telegramstorage.vault.panic.VaultTempFileLockWatcher
import com.example.telegramstorage.vault.secureVaultWindow
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import javax.inject.Inject

@AndroidEntryPoint
class VaultBrowserActivity : AppCompatActivity() {
    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var store: VaultStore
    @Inject lateinit var fileService: VaultFileService
    @Inject lateinit var panicTrigger: VaultPanicTrigger
    @Inject lateinit var tempFileLockWatcher: VaultTempFileLockWatcher

    private lateinit var list: LinearLayout
    private var addButton: MaterialButton? = null
    private var pendingAutoPick = false
    private val setupLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && keyManager.state.value == VaultLockState.UNLOCKED) showVault() else finish()
    }
    private val unlockLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && keyManager.state.value == VaultLockState.UNLOCKED) showVault() else finish()
    }
    private val pickPrivateFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        importPrivateFiles(uris)
    }
    private var observing = false
    private var shakeSensor: ShakeSensor? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureVaultWindow()
        tempFileLockWatcher.start()
        shakeSensor = ShakeSensor(this) { panicTrigger.fire() }.also { it.attachTo(this) }
        pendingAutoPick = intent.getBooleanExtra(VaultRoutes.EXTRA_PICK_PRIVATE, false)
        val padH = (20 * resources.displayMetrics.density).toInt()
        val padV = (24 * resources.displayMetrics.density).toInt()
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(padH, padV, padH, padV) }
        val scroll = android.widget.ScrollView(this).apply { addView(list) } // the liquid background shows through
        setContentView(scroll)
        applySystemBarInsets(scroll)
        when (keyManager.state.value) {
            VaultLockState.NOT_SET_UP -> setupLauncher.launch(VaultRoutes.setup(this))
            VaultLockState.LOCKED, VaultLockState.PANICKED -> unlockLauncher.launch(VaultRoutes.unlock(this))
            VaultLockState.UNLOCKED -> showVault()
        }
    }

    private fun launchPrivatePicker() {
        AppLock.expectReturn()
        VaultAutoLock.expectReturn()
        pickPrivateFiles.launch(arrayOf("*/*"))
    }

    private fun importPrivateFiles(uris: List<Uri>) {
        val btn = addButton
        btn?.isEnabled = false
        btn?.text = "Encrypting ${uris.size} ${if (uris.size == 1) "file" else "files"}…"
        lifecycleScope.launch {
            var added = 0
            var failed = 0
            var lastReason: String? = null
            for (uri in uris) {
                val displayName = resolveDisplayName(uri)
                val mime = contentResolver.getType(uri)
                val category = FileCategory.fromMimeType(mime).let { detected ->
                    if (detected == FileCategory.OTHER) FileCategory.fromExtension(displayName) else detected
                }
                val result = runCatching {
                    fileService.protect(uri, category, displayName, hideOriginal = false)
                }
                result.exceptionOrNull()?.let { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    android.util.Log.w("VaultUpload", "Protect failed", e)
                    lastReason = e.displayText().resolve(this@VaultBrowserActivity)
                }
                if (result.isSuccess) added += 1 else failed += 1
            }
            btn?.isEnabled = true
            btn?.text = "+ Add private file to Vault"
            val msg = when {
                added > 0 && failed == 0 ->
                    "Encrypted & added $added ${if (added == 1) "file" else "files"} to Vault"
                added > 0 && failed > 0 ->
                    "Added $added to Vault ($failed could not be encrypted)"
                else -> "Could not add selected files to Vault."
            } + (lastReason?.let { "\nReason: $it" } ?: "")
            Toast.makeText(this@VaultBrowserActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)?.trim()
                    if (!name.isNullOrEmpty()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null }
            ?: "private_file_${System.currentTimeMillis()}"
    }

    private fun showVault() {
        finishWhenVaultLeavesUnlocked(keyManager)
        if (observing) return
        observing = true
        list.removeAllViews()
        addText("Private Vault", 30f, true)
        addText("Protected files are stored encrypted in a dedicated private channel.", 13f, false)

        val addBtn = MaterialButton(this).apply {
            text = "+ Add private file to Vault"
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.pal_peach))
            setTextColor(getColor(R.color.pal_ink))
            cornerRadius = (26 * resources.displayMetrics.density).toInt()
            minHeight = (52 * resources.displayMetrics.density).toInt()
            setOnClickListener { launchPrivatePicker() }
        }
        addButton = addBtn
        list.addView(addBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })

        list.addView(VaultPanicButton(this).apply { bind(panicTrigger) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14 })
        list.addView(
            MaterialButton(this).apply {
                text = getString(R.string.intruder_open_button)
                isAllCaps = false
                cornerRadius = (16 * resources.displayMetrics.density).toInt()
                setOnClickListener {
                    startActivity(android.content.Intent(this@VaultBrowserActivity, com.example.telegramstorage.ui.vault.intruder.IntruderPhotosActivity::class.java))
                }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14 },
        )
        val warningBanner = TextView(this).apply {
            visibility = android.view.View.GONE
            textSize = 13f
            setTextColor(getColor(R.color.warm_white))
            Glass.apply(this, 20f)
            setPadding(32, 28, 32, 28)
        }
        list.addView(warningBanner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14 })
        val entriesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(entriesContainer, LinearLayout.LayoutParams(-1, -2))

        if (pendingAutoPick) {
            pendingAutoPick = false
            intent.removeExtra(VaultRoutes.EXTRA_PICK_PRIVATE)
            list.post { launchPrivatePicker() }
        }

        lifecycleScope.launch {
            val warnings = withContext(Dispatchers.IO) { DeviceRiskScanner.scan(this@VaultBrowserActivity) }
            if (warnings.isNotEmpty()) {
                warningBanner.text = "Security notice:\n• " + warnings.joinToString("\n• ")
                warningBanner.visibility = android.view.View.VISIBLE
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                store.observeEntries()
                    .catch {
                        Toast.makeText(
                            this@VaultBrowserActivity,
                            "Could not load protected files.",
                            Toast.LENGTH_LONG,
                        ).show()
                        emit(emptyList())
                    }
                    .collectLatest { entries ->
                        val thumbs = withContext(Dispatchers.Default) {
                            entries.mapNotNull { entry ->
                                val raw = entry.thumbnail ?: return@mapNotNull null
                                decodeDownsampled(raw, 128)?.let { entry.id to it }
                            }.toMap()
                        }
                        entriesContainer.removeAllViews()
                        if (entries.isEmpty()) {
                            entriesContainer.addView(TextView(this@VaultBrowserActivity).apply {
                                text = "No protected files yet. Tap \"+ Add private file to Vault\" above to upload one."
                                textSize = 15f
                                setTextColor(getColor(R.color.warm_white))
                                setPadding(0, 0, 0, 14)
                            })
                        }
                        entries.forEach { entry ->
                            val row = LinearLayout(this@VaultBrowserActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                Glass.apply(this, 24f)
                                setPadding(32, 28, 32, 28)
                                val icon = when (entry.category) {
                                    FileCategory.IMAGES -> "▧"
                                    FileCategory.VIDEOS -> "▶"
                                    FileCategory.PDFS -> "▤"
                                    FileCategory.DOCUMENTS -> "▣"
                                    FileCategory.OTHER -> "◇"
                                }
                                val titleRow = LinearLayout(this@VaultBrowserActivity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = android.view.Gravity.CENTER_VERTICAL
                                }
                                thumbs[entry.id]?.let { bmp ->
                                    val thumb = ImageView(this@VaultBrowserActivity).apply {
                                        setImageBitmap(bmp)
                                        scaleType = ImageView.ScaleType.CENTER_CROP
                                        contentDescription = entry.displayName
                                    }
                                    val sizePx = (52 * resources.displayMetrics.density).toInt()
                                    titleRow.addView(thumb, LinearLayout.LayoutParams(sizePx, sizePx).apply { rightMargin = 12 })
                                }
                                titleRow.addView(TextView(this@VaultBrowserActivity).apply {
                                    text = "$icon  ${entry.displayName}"
                                    setTextColor(getColor(R.color.warm_white))
                                    textSize = 16f
                                })
                                addView(titleRow)
                                addView(TextView(this@VaultBrowserActivity).apply {
                                    text = "${android.text.format.Formatter.formatFileSize(this@VaultBrowserActivity, entry.plainSize.coerceAtLeast(0L))}  •  ${DateFormat.getDateInstance().format(entry.createdAt)}"
                                    setTextColor(getColor(R.color.cool_grey))
                                    textSize = 12f
                                })
                            }
                            row.setOnClickListener { startActivity(VaultRoutes.viewer(this@VaultBrowserActivity, entry.id)) }
                            row.setOnLongClickListener {
                                AlertDialog.Builder(this@VaultBrowserActivity).setTitle("Delete protected file?")
                                    .setMessage("The protected copy and its remote encrypted file will be deleted.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete") { _, _ ->
                                        lifecycleScope.launch {
                                            runCatching { fileService.remove(entry.id) }
                                                .onFailure {
                                                    Toast.makeText(
                                                        this@VaultBrowserActivity,
                                                        "Could not delete protected file.",
                                                        Toast.LENGTH_LONG,
                                                    ).show()
                                                }
                                        }
                                    }
                                    .show()
                                true
                            }
                            val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 }
                            entriesContainer.addView(row, lp)
                        }
                    }
            }
        }
    }

    private fun decodeDownsampled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    private fun addText(value: String, size: Float, bold: Boolean) {
        list.addView(TextView(this).apply {
            text = value
            textSize = size
            setTextColor(getColor(R.color.warm_white))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 14)
        })
    }
}
