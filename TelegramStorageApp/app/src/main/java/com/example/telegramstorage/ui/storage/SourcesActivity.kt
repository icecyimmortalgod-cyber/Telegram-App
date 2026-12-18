package com.example.telegramstorage.ui.storage

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.FolderBackup
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.data.SourceGrouping
import com.example.telegramstorage.data.SourceSummary
import com.example.telegramstorage.data.SourceTag
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.databinding.ActivitySourcesBinding
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.main.CategoryActivity
import com.example.telegramstorage.upload.UploadQueue
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Where the files came from (Camera, Screenshots, Snapchat...) with a tap to browse each one, a button that tags
 * older files from their names, and a report of every backed-up folder.
 */
@AndroidEntryPoint
class SourcesActivity : AppCompatActivity() {

    @Inject
    lateinit var repository: TelegramRepository

    @Inject
    lateinit var uploadQueue: UploadQueue

    private lateinit var binding: ActivitySourcesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySourcesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.root.applySystemBarPadding()
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.tagOlderButton.setOnClickListener { tagOlderFiles() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.sourceStats().collect { showSources(SourceGrouping.summarize(it)) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        showFolders()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun tagOlderFiles() {
        binding.tagOlderButton.isEnabled = false
        lifecycleScope.launch {
            val n = repository.tagExistingFromNames()
            binding.tagOlderButton.isEnabled = true
            val msg = if (n > 0) getString(R.string.sources_tag_older_done, n) else getString(R.string.sources_tag_older_none)
            Toast.makeText(this@SourcesActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun showSources(rows: List<SourceSummary>) {
        val list = binding.sourceList
        list.removeAllViews()
        if (rows.isEmpty()) {
            list.addView(text(getString(R.string.sources_empty), 14f, secondary = true))
            return
        }
        for (row in rows) {
            val title = row.tag ?: getString(R.string.source_untagged)
            val detail = getString(R.string.sources_row_detail, row.files, Formatter.formatShortFileSize(this, row.bytes))
            list.addView(item(title, detail) {
                startActivity(CategoryActivity.intent(this, row.topCategory, row.tag ?: SourceTag.UNTAGGED))
            })
        }
    }

    private fun showFolders() {
        val list = binding.folderList
        list.removeAllViews()
        val report = FolderBackup.report(this)
        if (report.isEmpty()) {
            list.addView(text(getString(R.string.sources_no_folders), 14f, secondary = true))
            return
        }
        for ((tree, config, stats) in report) {
            val includes = listOfNotNull(
                getString(R.string.folder_backup_photos).takeIf { config.photos },
                getString(R.string.folder_backup_videos).takeIf { config.videos },
                getString(R.string.folder_backup_other).takeIf { config.other },
            ).joinToString(", ")
            val status = if (stats == null) {
                getString(R.string.sources_folder_never)
            } else {
                val whenText = DateUtils.getRelativeTimeSpanString(stats.lastRunAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                getString(R.string.sources_folder_line, whenText, stats.found, stats.queuedLast, stats.queuedTotal) +
                    (stats.error?.let { "\n$it" } ?: "")
            }
            list.addView(item(FolderBackup.label(tree), getString(R.string.sources_folder_includes, includes) + "\n" + status, null))
        }
        lifecycleScope.launch {
            val failed = uploadQueue.failedItems.first().count { it.source == PendingUpload.SOURCE_FOLDER }
            if (failed > 0) list.addView(text(getString(R.string.sources_folder_failed_uploads, failed), 14f, secondary = false))
        }
    }

    private fun item(title: String, detail: String, onClick: (() -> Unit)?): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                val attrs = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = attrs.getDrawable(0)
                attrs.recycle()
                setOnClickListener { onClick() }
            }
        }
        box.addView(text(title, 15f, secondary = false))
        box.addView(text(detail, 13f, secondary = true))
        return box
    }

    private fun text(value: String, size: Float, secondary: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(getColor(if (secondary) R.color.text_secondary else R.color.on_surface))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
