package com.example.telegramstorage.ui.storage

import android.os.Bundle
import android.content.Intent
import android.text.format.Formatter
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.data.CleanupKind
import com.example.telegramstorage.data.CleanupResult
import com.example.telegramstorage.data.SmartCleanup
import com.example.telegramstorage.databinding.ActivitySmartCleanupBinding
import com.example.telegramstorage.databinding.ItemCleanupCategoryBinding
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.displayText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Smart cleanup": suggests duplicates, screenshots, blurry photos and big videos on this phone.
 * It only suggests. Each group opens a review screen ([CleanupReviewActivity]) where the files can be
 * looked at and unticked; removal always asks first and (Android 11+) goes to the phone's own bin.
 * Everything is checked on the phone.
 */
@AndroidEntryPoint
class SmartCleanupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySmartCleanupBinding
    private var scanJob: Job? = null

    private val mediaPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scan()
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
        // Coming back from the review screen, this looks again, so removed files are gone from the list.
        scan()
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
        CleanupSession.result = result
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
                row.button.text = getString(R.string.cleanup_group_review)
                row.button.setOnClickListener {
                    startActivity(
                        Intent(this, CleanupReviewActivity::class.java).putExtra(CleanupReviewActivity.EXTRA_KIND, kind.name),
                    )
                }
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

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
