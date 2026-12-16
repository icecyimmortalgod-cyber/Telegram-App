package com.example.telegramstorage.ui.storage

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.data.CleanupKind
import com.example.telegramstorage.data.CleanupMedia
import com.example.telegramstorage.data.CleanupResult
import com.example.telegramstorage.data.SmartCleanup
import com.example.telegramstorage.databinding.ActivitySmartCleanupBinding
import com.example.telegramstorage.databinding.ItemCleanupCategoryBinding
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.displayText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.telegramstorage.ui.showFromTap

/**
 * "Smart cleanup": suggests duplicates, screenshots, blurry photos and big videos on this phone.
 * It only suggests; removal always asks first and (Android 11+) goes to the phone's own bin.
 * Everything is checked on the phone.
 */
@AndroidEntryPoint
class SmartCleanupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySmartCleanupBinding
    private var scanJob: Job? = null

    /** Phone copies still waiting to be removed (Android 9/10 remove one by one). */
    private var pendingRemoval: List<CleanupMedia> = emptyList()
    private var pendingBytes: Long = 0L

    private val mediaPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scan()
    }

    private val legacyWritePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) removeOneByOne() else finishRemoval(removedAll = false)
    }

    /** Android 11+: the system's "move to bin" dialog. Android 10: the per-file "allow" dialog. */
    private val systemRemoval = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (Build.VERSION.SDK_INT >= 30) {
            if (result.resultCode == Activity.RESULT_OK) finishRemoval(removedAll = true) else toast(getString(R.string.cleanup_cancelled))
            scan()
        } else if (result.resultCode == Activity.RESULT_OK) {
            removeOneByOne()
        } else {
            finishRemoval(removedAll = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySmartCleanupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.root.applySystemBarPadding()

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onResume() {
        super.onResume()
        // A removal that is waiting on a system dialog must not be interrupted by a new scan.
        if (pendingRemoval.isEmpty()) scan()
    }

    private fun scan() {
        scanJob?.cancel()
        binding.categoryList.removeAllViews()
        if (!AutoBackup.hasPermission(this)) {
            binding.statusText.setText(R.string.cleanup_need_permission)
            addPermissionButton()
            return
        }
        binding.statusText.setText(R.string.cleanup_checking)
        scanJob = lifecycleScope.launch {
            try {
                val result = SmartCleanup(applicationContext).scan { step, done, total ->
                    if (total > 0) {
                        val text = when (step) {
                            SmartCleanup.Step.DUPLICATES -> getString(R.string.cleanup_checking_duplicates, done, total)
                            SmartCleanup.Step.BLURRY -> getString(R.string.cleanup_checking_blurry, done, total)
                        }
                        runOnUiThread { binding.statusText.text = text }
                    }
                }
                show(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.statusText.text = e.displayText().resolve(this@SmartCleanupActivity)
            }
        }
    }

    private fun addPermissionButton() {
        val row = ItemCleanupCategoryBinding.inflate(layoutInflater, binding.categoryList, false)
        row.title.setText(R.string.cleanup_title)
        row.summary.setText(R.string.cleanup_need_permission)
        row.button.setText(R.string.cleanup_button_permission)
        row.button.setOnClickListener { mediaPermission.launch(AutoBackup.requiredPermissions()) }
        binding.categoryList.addView(row.root)
        binding.statusText.visibility = View.GONE
    }

    private fun show(result: CleanupResult) {
        binding.statusText.visibility = View.VISIBLE
        binding.categoryList.removeAllViews()
        if (result.isEmpty) {
            binding.statusText.setText(R.string.cleanup_nothing)
            return
        }
        binding.statusText.setText(R.string.cleanup_found_summary)
        for (kind in CleanupKind.values()) {
            val items = result.items(kind)
            val row = ItemCleanupCategoryBinding.inflate(layoutInflater, binding.categoryList, false)
            row.title.setText(kindTitle(kind))
            if (items.isEmpty()) {
                row.summary.setText(R.string.cleanup_group_empty)
                row.button.visibility = View.GONE
            } else {
                val bytes = result.bytes(kind)
                val size = Formatter.formatShortFileSize(this, bytes)
                row.summary.text = getString(
                    R.string.cleanup_group_summary,
                    itemsText(items.size),
                    size,
                    getString(kindDescription(kind)),
                )
                row.button.text = getString(R.string.cleanup_group_button, size)
                row.button.setOnClickListener { confirm(items, bytes) }
            }
            binding.categoryList.addView(row.root)
        }
    }

    private fun kindTitle(kind: CleanupKind) = when (kind) {
        CleanupKind.DUPLICATES -> R.string.cleanup_kind_duplicates
        CleanupKind.SCREENSHOTS -> R.string.cleanup_kind_screenshots
        CleanupKind.BLURRY -> R.string.cleanup_kind_blurry
        CleanupKind.BIG_VIDEOS -> R.string.cleanup_kind_big_videos
    }

    private fun kindDescription(kind: CleanupKind) = when (kind) {
        CleanupKind.DUPLICATES -> R.string.cleanup_desc_duplicates
        CleanupKind.SCREENSHOTS -> R.string.cleanup_desc_screenshots
        CleanupKind.BLURRY -> R.string.cleanup_desc_blurry
        CleanupKind.BIG_VIDEOS -> R.string.cleanup_desc_big_videos
    }

    private fun itemsText(count: Int) = resources.getQuantityString(R.plurals.cleanup_items, count, count)

    private fun confirm(items: List<CleanupMedia>, bytes: Long) {
        val size = Formatter.formatShortFileSize(this, bytes)
        val note = if (Build.VERSION.SDK_INT >= 30) R.string.cleanup_confirm_bin_note else R.string.cleanup_confirm_no_bin_note
        val message = getString(R.string.cleanup_confirm_message, itemsText(items.size), size) + "\n\n" + getString(note)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cleanup_confirm_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.cleanup_confirm_action) { _, _ -> startRemoval(items, bytes) }
            .showFromTap()
    }

    private fun startRemoval(items: List<CleanupMedia>, bytes: Long) {
        pendingRemoval = items
        pendingBytes = bytes
        val uris: List<Uri> = items.map { it.uri }
        when {
            // Android 11+: one system dialog moves everything to the phone's bin (restorable for ~30 days).
            Build.VERSION.SDK_INT >= 30 -> {
                val request = MediaStore.createTrashRequest(contentResolver, uris, true)
                systemRemoval.launch(IntentSenderRequest.Builder(request.intentSender).build())
            }
            // Android 9 and older need the storage permission to delete gallery files.
            Build.VERSION.SDK_INT < 29 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ->
                legacyWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else -> removeOneByOne()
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
            finishRemoval(removedAll = !failed)
        }
    }

    private fun finishRemoval(removedAll: Boolean) {
        pendingRemoval = emptyList()
        if (removedAll) {
            toast(getString(R.string.cleanup_done, Formatter.formatShortFileSize(this, pendingBytes)))
        } else {
            toast(getString(R.string.cleanup_failed))
        }
        if (Build.VERSION.SDK_INT < 30) scan()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
