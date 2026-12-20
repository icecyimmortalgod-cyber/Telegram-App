package com.example.telegramstorage.ui.vault.browser

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.example.telegramstorage.vault.VaultEntry
import android.widget.FrameLayout
import android.view.View
import android.view.Gravity
import com.example.telegramstorage.ui.main.Glass
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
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
import com.example.telegramstorage.vault.service.VaultImportRunner
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import javax.inject.Inject
import com.example.telegramstorage.ui.showFromTap

@AndroidEntryPoint
class VaultBrowserActivity : AppCompatActivity() {
    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var store: VaultStore
    @Inject lateinit var fileService: VaultFileService
    @Inject lateinit var panicTrigger: VaultPanicTrigger
    @Inject lateinit var tempFileLockWatcher: VaultTempFileLockWatcher
    @Inject lateinit var imports: VaultImportRunner
    @Inject lateinit var offline: com.example.telegramstorage.vault.offline.VaultOfflineService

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
        imports.add(uris)
    }
    /** Save offline: the entry waits here while the user picks where the `.vd` goes. */
    private var offlineEntryId: String? = null
    private val createOfflineFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target ->
        val id = offlineEntryId
        offlineEntryId = null
        if (target == null || id == null) return@registerForActivityResult
        lifecycleScope.launch {
            Toast.makeText(this@VaultBrowserActivity, R.string.offline_saving, Toast.LENGTH_SHORT).show()
            val message = runCatching { offline.saveOffline(id, target) }
                .fold({ getString(R.string.offline_saved) }, { getString(R.string.offline_save_failed, it.message ?: it.javaClass.simpleName) })
            Toast.makeText(this@VaultBrowserActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    /** Bring back: one or more `.vd` files go back into the Vault (and to the Telegram account that is signed in now). */
    private val pickOfflineFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            var restored = 0
            var failure: String? = null
            for (uri in uris) {
                runCatching { offline.bringBack(uri) }
                    .onSuccess { restored++ }
                    .onFailure { failure = it.message ?: it.javaClass.simpleName }
            }
            val message = if (failure == null) {
                resources.getQuantityString(R.plurals.offline_brought_back, restored, restored)
            } else {
                getString(R.string.offline_bring_back_failed, restored, uris.size, failure)
            }
            Toast.makeText(this@VaultBrowserActivity, message, Toast.LENGTH_LONG).show()
        }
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

    private fun showVault() {
        finishWhenVaultLeavesUnlocked(keyManager)
        if (observing) return
        observing = true
        list.removeAllViews()
        // The Vault's contents rise into place after unlocking instead of popping in.
        list.alpha = 0f
        list.translationY = 16 * resources.displayMetrics.density
        list.animate().alpha(1f).translationY(0f).setDuration(280L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        // Lilac lock badge + title: the Vault looks like Private everywhere.
        list.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(
                    ImageView(this@VaultBrowserActivity).apply {
                        setImageResource(R.drawable.ic_line_lock)
                        imageTintList = ColorStateList.valueOf(getColor(R.color.v2_private))
                        setBackgroundResource(R.drawable.bg_lock_badge)
                        setPadding(px(11), px(11), px(11), px(11))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(px(48), px(48)),
                )
                addView(
                    TextView(this@VaultBrowserActivity).apply {
                        text = "Private Vault"
                        textSize = 24f
                        setTextColor(getColor(R.color.warm_white))
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) },
                )
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) },
        )
        addText(getString(R.string.vault_d_home_subtitle), 13f, false)
        val summaryCount = TextView(this).apply {
            textSize = 34f
            setTextColor(getColor(R.color.warm_white))
        }
        val summarySize = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.cool_grey))
        }
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_private)
            setPadding(px(20), px(16), px(20), px(16))
            addView(summaryCount)
            addView(summarySize)
            // No countdown: the vault only locks after the app is left, so this states that rule.
            addView(TextView(this@VaultBrowserActivity).apply {
                textSize = 13f
                setTextColor(getColor(R.color.cool_grey))
                text = lockRule()
                setPadding(0, px(8), 0, 0)
            })
        }
        list.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })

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
        list.addView(
            MaterialButton(this).apply {
                text = getString(R.string.offline_bring_back)
                isAllCaps = false
                cornerRadius = (16 * resources.displayMetrics.density).toInt()
                setOnClickListener {
                    AppLock.expectReturn()
                    VaultAutoLock.expectReturn()
                    pickOfflineFiles.launch(arrayOf("*/*"))
                }
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 },
        )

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
        list.addView(
            MaterialButton(this).apply {
                text = getString(R.string.vault_d_lock_now)
                isAllCaps = false
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.pal_peach))
                setTextColor(getColor(R.color.pal_ink))
                cornerRadius = px(26)
                minHeight = px(52)
                setOnClickListener { keyManager.lock() }
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(24) },
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                imports.status.collect { status ->
                    val busy = status.pending > 0
                    addBtn.isEnabled = !busy
                    addBtn.text = if (busy) "Encrypting ${status.pending} ${if (status.pending == 1) "file" else "files"}…"
                    else "+ Add private file to Vault"
                    // A screen timeout would lock the vault in the middle of an upload.
                    addBtn.keepScreenOn = busy
                    status.message?.let {
                        Toast.makeText(this@VaultBrowserActivity, it, Toast.LENGTH_LONG).show()
                        imports.messageShown()
                    }
                }
            }
        }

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
                        summaryCount.text = resources.getQuantityString(R.plurals.vault_d_file_count, entries.size, entries.size)
                        summarySize.text = android.text.format.Formatter.formatShortFileSize(
                            this@VaultBrowserActivity,
                            entries.sumOf { it.plainSize.coerceAtLeast(0L) },
                        )
                        showEntries(entriesContainer, entries, thumbs)
                    }
            }
        }
    }

    /** Photos and videos as a three-column grid with a lock badge, everything else in one list card. */
    private fun showEntries(container: LinearLayout, entries: List<VaultEntry>, thumbs: Map<String, Bitmap>) {
        container.removeAllViews()
        if (entries.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "No protected files yet. Tap \"+ Add private file to Vault\" above to upload one."
                textSize = 15f
                setTextColor(getColor(R.color.warm_white))
                setPadding(0, px(8), 0, px(8))
            })
            return
        }
        val (media, documents) = entries.partition {
            it.category == FileCategory.IMAGES || it.category == FileCategory.VIDEOS
        }
        if (media.isNotEmpty()) {
            container.addView(heading(R.string.vault_d_photos))
            val side = (resources.displayMetrics.widthPixels - px(40)) / 3 - px(6)
            media.chunked(3).forEach { three ->
                val row = LinearLayout(this)
                three.forEach { entry ->
                    val tile = FrameLayout(this).apply {
                        Glass.apply(this, 14f)
                        clipToOutline = true
                        contentDescription = entry.displayName
                        thumbs[entry.id]?.let { bitmap ->
                            addView(ImageView(context).apply {
                                setImageBitmap(bitmap)
                                scaleType = ImageView.ScaleType.CENTER_CROP
                            }, FrameLayout.LayoutParams(-1, -1))
                        }
                        addView(TextView(context).apply {
                            text = if (entry.category == FileCategory.VIDEOS) "▶ 🔒" else "🔒"
                            textSize = 12f
                            setTextColor(getColor(R.color.warm_white))
                        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6), px(4)) })
                    }
                    openOrDelete(tile, entry)
                    row.addView(tile, LinearLayout.LayoutParams(side, side).apply { setMargins(px(3), px(3), px(3), px(3)) })
                }
                container.addView(row)
            }
        }
        if (documents.isNotEmpty()) {
            container.addView(heading(R.string.vault_d_documents))
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                Glass.apply(this, 24f)
            }
            documents.forEach { entry ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(64)
                    setPadding(px(16), px(10), px(16), px(10))
                    addView(TextView(context).apply {
                        text = entry.displayName
                        textSize = 16f
                        setTextColor(getColor(R.color.warm_white))
                    })
                    addView(TextView(context).apply {
                        text = "${android.text.format.Formatter.formatShortFileSize(context, entry.plainSize.coerceAtLeast(0L))}  •  ${DateFormat.getDateInstance().format(entry.createdAt)}"
                        textSize = 12f
                        setTextColor(getColor(R.color.cool_grey))
                    })
                }
                openOrDelete(row, entry)
                card.addView(row)
            }
            container.addView(card)
        }
    }

    private fun heading(res: Int) = TextView(this).apply {
        text = getString(res)
        textSize = 16f
        setTextColor(getColor(R.color.v2_private))
        setPadding(0, px(16), 0, px(8))
    }

    /** Tap opens the file, long press offers to delete it. */
    private fun openOrDelete(view: View, entry: VaultEntry) {
        view.isFocusable = true
        view.setOnClickListener { startActivity(VaultRoutes.viewer(this, entry.id)) }
        view.setOnLongClickListener {
            MaterialAlertDialogBuilder(this)
                .setItems(arrayOf(getString(R.string.offline_save_action), getString(R.string.offline_delete_action), getString(R.string.offline_wipe_action))) { _, which ->
                    if (which == 2) {
                        confirmWipeOfflineCopies()
                    } else if (which == 0) {
                        offlineEntryId = entry.id
                        AppLock.expectReturn()
                        VaultAutoLock.expectReturn()
                        createOfflineFile.launch(offline.newOfflineFileName())
                    } else {
                        confirmDelete(entry)
                    }
                }
                .showFromTap()
            true
        }
    }

    private fun confirmWipeOfflineCopies() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.offline_wipe_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.offline_wipe_action) { _, _ ->
                lifecycleScope.launch {
                    val gone = offline.wipeAllOfflineCopies()
                    Toast.makeText(this@VaultBrowserActivity, getString(R.string.offline_wiped, gone), Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun confirmDelete(entry: VaultEntry) {
        MaterialAlertDialogBuilder(this).setTitle("Delete protected file?")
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
            .showFromTap()
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun lockRule(): String {
        val seconds = VaultAutoLock.timeoutSeconds()
        return when {
            seconds <= 0 -> getString(R.string.vault_d_locks_at_once)
            seconds < 60 -> getString(R.string.vault_d_locks_after, "$seconds s")
            else -> getString(R.string.vault_d_locks_after, "${seconds / 60} min")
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
