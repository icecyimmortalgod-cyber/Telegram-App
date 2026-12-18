package com.example.telegramstorage.ui.storage

import androidx.annotation.RequiresApi
import kotlinx.coroutines.isActive
import com.example.telegramstorage.ui.main.Tab
import com.example.telegramstorage.ui.main.selectTab
import com.example.telegramstorage.ui.main.openTab
import com.example.telegramstorage.ui.main.setupBottomNav
import com.example.telegramstorage.ui.main.showNavUpload
import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.Space
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FreeUpResult
import com.example.telegramstorage.data.FreeUpSpace
import com.example.telegramstorage.data.LocalMedia
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ActivityStorageBinding
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.ui.main.CategoryActivity
import com.example.telegramstorage.ui.main.GlassFolderView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.telegramstorage.ui.showFromTap

/**
 * What is stored in Telegram, per category, how much cache the app keeps on this phone, and
 * "Free up space": removing phone copies of photos and videos that are already safe in Telegram.
 */
@AndroidEntryPoint
class StorageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStorageBinding
    private var loadJob: Job? = null
    private var freeUpJob: Job? = null
    private var freeUp: FreeUpResult = FreeUpResult.EMPTY

    /** Phone copies still waiting to be removed (Android 9/10 remove one by one). */
    private var pendingRemoval: List<LocalMedia> = emptyList()
    private var pendingBytes: Long = 0L
    private val trashQueue = ArrayDeque<List<Uri>>()
    private var lastScanAt = 0L

    private val mediaPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scanFreeUp()
    }

    private val legacyWritePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) removeOneByOne() else finishRemoval(removedAll = false)
    }

    /** Android 11+: the system's "move to bin" dialog. Android 10: the per-file "allow" dialog. */
    private val systemRemoval = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (Build.VERSION.SDK_INT >= 30) {
            if (result.resultCode == Activity.RESULT_OK) {
                // The system takes a limited number of files per request; ask for the next group.
                if (!launchNextTrash()) {
                    finishRemoval(removedAll = true)
                    scanFreeUp(force = true)
                }
            } else {
                trashQueue.clear()
                toast(getString(R.string.free_up_cancelled))
                scanFreeUp(force = true)
            }
        } else if (result.resultCode == Activity.RESULT_OK) {
            removeOneByOne()
        } else {
            finishRemoval(removedAll = false)
        }
    }

    @Inject
    lateinit var repository: TelegramRepository

    @Inject
    lateinit var thumbnailLoader: ThumbnailLoader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStorageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.root.applySystemBarPadding()

        setSupportActionBar(binding.toolbar)
        binding.bottomBar.root.source = binding.blurSource
        setupBottomNav(binding.bottomBar, Tab.STORAGE)
        showNavUpload(binding.bottomBar)

        binding.sourcesButton.setOnClickListener {
            startActivity(Intent(this, SourcesActivity::class.java))
        }
        binding.backupHealthButton.setOnClickListener {
            startActivity(Intent(this, BackupHealthActivity::class.java))
        }
        binding.trashButton.setOnClickListener {
            startActivity(Intent(this, com.example.telegramstorage.ui.trash.TrashActivity::class.java))
        }
        binding.safeShareButton.setOnClickListener {
            startActivity(Intent(this, com.example.telegramstorage.ui.share.SafeSharesActivity::class.java))
        }
        binding.smartCleanupButton.setOnClickListener {
            startActivity(Intent(this, SmartCleanupActivity::class.java))
        }

        binding.clearCacheButton.setOnClickListener {
            binding.clearCacheButton.isEnabled = false
            lifecycleScope.launch {
                try {
                    repository.clearPreviewCache()
                    thumbnailLoader.clearMemory()
                    Toast.makeText(this@StorageActivity, R.string.settings_previews_cleared, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(this@StorageActivity, e.displayText().resolve(this@StorageActivity), Toast.LENGTH_LONG).show()
                } finally {
                    binding.clearCacheButton.isEnabled = true
                }
                load()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        selectTab(binding.bottomBar, Tab.STORAGE)
        load()
        scanFreeUp()
    }

    private companion object {
        /** Files per "move to bin" request: thousands in one request can exceed the system's size limit. */
        const val TRASH_CHUNK = 1000
        const val RESCAN_AFTER_MS = 60_000L
    }

    // ---- Free up space ------------------------------------------------------

    private var freeUpScanned = false

    private fun scanFreeUp(force: Boolean = false) {
        // Coming back to the tab must not throw away a scan that is running or finished a moment ago.
        val recent = freeUpScanned && SystemClock.elapsedRealtime() - lastScanAt < RESCAN_AFTER_MS
        if (!force && (freeUpJob?.isActive == true || recent) && AutoBackup.hasPermission(this)) return
        freeUpJob?.cancel()
        if (force) {
            freeUp = FreeUpResult.EMPTY
            freeUpScanned = false
        }
        val first = !freeUpScanned
        if (first) binding.freeUpButton.setOnClickListener(null)
        if (!AutoBackup.hasPermission(this)) {
            binding.freeUpText.setText(R.string.free_up_need_permission)
            binding.freeUpButton.setText(R.string.free_up_button_permission)
            binding.freeUpButton.isEnabled = true
            binding.freeUpButton.setOnClickListener { mediaPermission.launch(AutoBackup.requiredPermissions()) }
            return
        }
        if (first) {
            binding.freeUpText.setText(R.string.free_up_checking)
            binding.freeUpButton.setText(R.string.free_up_button_idle)
            binding.freeUpButton.isEnabled = false
        }
        freeUpJob = lifecycleScope.launch {
            try {
                val result = FreeUpSpace(applicationContext, repository).scan(
                    onProgress = { done, total ->
                        if (freeUp.isEmpty && total > 0) {
                            runOnUiThread { binding.freeUpText.text = getString(R.string.free_up_checking_progress, done, total) }
                        }
                    },
                    // Show what is already safe to remove while the rest is still being checked.
                    // A rescan must not shrink a fuller earlier result while it is still running.
                    onPartial = { partial -> runOnUiThread { if (isActive && partial.bytes >= freeUp.bytes) showFreeUp(partial) } },
                )
                lastScanAt = SystemClock.elapsedRealtime()
                showFreeUp(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.freeUpText.text = e.displayText().resolve(this@StorageActivity)
            }
        }
    }

    private fun showFreeUp(result: FreeUpResult) {
        freeUp = result
        freeUpScanned = true
        if (result.isEmpty) {
            binding.freeUpText.setText(R.string.free_up_nothing)
            binding.freeUpButton.setText(R.string.free_up_button_idle)
            binding.freeUpButton.isEnabled = false
            return
        }
        val size = Formatter.formatShortFileSize(this, result.bytes)
        binding.freeUpText.text = getString(R.string.free_up_found, itemsText(result.items.size), size)
        binding.freeUpButton.text = getString(R.string.free_up_button_amount, size)
        binding.freeUpButton.isEnabled = true
        binding.freeUpButton.setOnClickListener { confirmFreeUp() }
    }

    private fun itemsText(count: Int) = resources.getQuantityString(R.plurals.free_up_items, count, count)

    /** With several sources among the removable files, first asks which one to clear (or all of them). */
    private fun confirmFreeUp() {
        val all = freeUp.takeIf { !it.isEmpty } ?: return
        val sources = all.sources()
        if (sources.size < 2) {
            confirmFreeUp(all)
            return
        }
        val labels = listOf(getString(R.string.free_up_all_sources, itemsText(all.items.size), Formatter.formatShortFileSize(this, all.bytes))) +
            sources.map {
                getString(
                    R.string.free_up_one_source,
                    it.tag ?: getString(R.string.source_untagged), itemsText(it.count), Formatter.formatShortFileSize(this, it.bytes),
                )
            }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.free_up_choose_source)
            .setItems(labels.toTypedArray()) { _, which ->
                confirmFreeUp(if (which == 0) all else all.only(sources[which - 1].tag))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showFromTap()
    }

    private fun confirmFreeUp(result: FreeUpResult) {
        val size = Formatter.formatShortFileSize(this, result.bytes)
        var message = getString(R.string.free_up_confirm_message, itemsText(result.items.size), size)
        if (Build.VERSION.SDK_INT >= 30) message += "\n\n" + getString(R.string.free_up_confirm_bin_note)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.free_up_confirm_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.free_up_confirm_action) { _, _ -> startRemoval(result) }
            .showFromTap()
    }

    private fun startRemoval(result: FreeUpResult) {
        pendingRemoval = result.items
        pendingBytes = result.bytes
        binding.freeUpButton.isEnabled = false
        freeUpJob?.cancel()
        val uris: List<Uri> = result.items.map { it.uri }
        when {
            // Android 11+: the system dialog moves files to the phone's bin (restorable for ~30 days).
            Build.VERSION.SDK_INT >= 30 -> {
                trashQueue.clear()
                uris.chunked(TRASH_CHUNK).forEach { trashQueue.addLast(it) }
                if (!launchNextTrash()) finishRemoval(removedAll = false)
            }
            // Android 9 and older need the storage permission to delete gallery files.
            Build.VERSION.SDK_INT < 29 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ->
                legacyWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else -> removeOneByOne()
        }
    }

    /** Opens the system "move to bin" dialog for the next group of files; false when there is none or it cannot open. */
    @RequiresApi(30)
    private fun launchNextTrash(): Boolean {
        val next = trashQueue.removeFirstOrNull() ?: return false
        return try {
            val request = MediaStore.createTrashRequest(contentResolver, next, true)
            systemRemoval.launch(IntentSenderRequest.Builder(request.intentSender).build())
            true
        } catch (e: Exception) {
            trashQueue.clear()
            toast(getString(R.string.free_up_failed))
            scanFreeUp(force = true)
            true
        }
    }

    /** Android 10 and older: remove files one at a time; Android 10 may ask "allow?" for some of them. */
    private fun removeOneByOne() {
        lifecycleScope.launch {
            val remaining = pendingRemoval.toMutableList()
            var failed = false
            while (remaining.isNotEmpty()) {
                val item = remaining.first()
                try {
                    withContext(Dispatchers.IO) { contentResolver.delete(item.uri, null, null) }
                    remaining.removeAt(0)
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                        pendingRemoval = remaining
                        systemRemoval.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
                        return@launch
                    }
                    failed = true
                    remaining.removeAt(0)
                }
            }
            pendingRemoval = emptyList()
            finishRemoval(removedAll = !failed)
        }
    }

    private fun finishRemoval(removedAll: Boolean) {
        pendingRemoval = emptyList()
        if (removedAll) {
            toast(getString(R.string.free_up_done, Formatter.formatShortFileSize(this, pendingBytes)))
        } else {
            toast(getString(R.string.free_up_failed))
        }
        if (Build.VERSION.SDK_INT < 30) scanFreeUp(force = true)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun load() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            try {
                val usage = repository.usageByCategory().associateBy { it.category }
                val rows = FileCategory.values().mapNotNull { usage[it] }
                val totalFiles = rows.sumOf { it.fileCount }
                val totalBytes = rows.sumOf { it.bytes.coerceAtLeast(0L) }
                showFolders(rows.map { Triple(it.category, it.fileCount, it.bytes.coerceAtLeast(0L)) })
                binding.donut.show(rows.map { it.category to it.bytes })
                binding.donutTotal.text = Formatter.formatShortFileSize(this@StorageActivity, totalBytes)
                binding.totalText.text = getString(
                    R.string.storage_total,
                    Formatter.formatShortFileSize(this@StorageActivity, totalBytes),
                    resources.getQuantityString(R.plurals.storage_files, totalFiles, totalFiles),
                )
                binding.emptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE

                val cache = repository.tdlibCacheBytes()?.coerceAtLeast(0L)
                binding.cacheText.text = getString(
                    R.string.storage_cache_size,
                    cache?.let { Formatter.formatShortFileSize(this@StorageActivity, it) } ?: "\u2014",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@StorageActivity, e.displayText().resolve(this@StorageActivity), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** "By type" as glass folders, two to a row. Tapping one opens that category's files. */
    private fun showFolders(rows: List<Triple<FileCategory, Int, Long>>) {
        val half = (6 * resources.displayMetrics.density).toInt()
        binding.categoryList.removeAllViews()
        rows.chunked(2).forEach { pair ->
            val line = LinearLayout(this)
            pair.forEach { (category, count, bytes) ->
                val folder = GlassFolderView(this)
                folder.category = category
                folder.title = category.label(resources)
                folder.subtitle = Formatter.formatShortFileSize(this, bytes)
                folder.contentDescription = getString(
                    R.string.storage_row,
                    folder.title,
                    resources.getQuantityString(R.plurals.storage_files, count, count),
                    folder.subtitle,
                )
                folder.setOnClickListener { startActivity(CategoryActivity.intent(this, category)) }
                val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                params.setMargins(half, half, half, half)
                line.addView(folder, params)
            }
            // An odd last folder keeps the same width as the others.
            if (pair.size == 1) line.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(half, 0, half, 0) })
            binding.categoryList.addView(line)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        openTab(Tab.HOME)
        return true
    }
}
