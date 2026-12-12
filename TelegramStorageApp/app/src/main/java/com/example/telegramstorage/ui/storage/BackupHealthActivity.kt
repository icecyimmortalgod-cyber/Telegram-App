package com.example.telegramstorage.ui.storage

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.BackupHealthPrefs
import com.example.telegramstorage.data.HealthItem
import com.example.telegramstorage.data.HealthReport
import com.example.telegramstorage.data.HealthStatus
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.databinding.ActivityBackupHealthBinding
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.displayText
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Backup health": checks that every file in the library is still in Telegram and can be downloaded.
 * It only asks Telegram (nothing is downloaded) and never changes or deletes anything.
 */
@AndroidEntryPoint
class BackupHealthActivity : AppCompatActivity() {

    @Inject
    lateinit var repository: TelegramRepository

    private lateinit var binding: ActivityBackupHealthBinding
    private var checkJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBackupHealthBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.root.applySystemBarPadding()

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        BackupHealthPrefs.last(this)?.let { last ->
            val whenText = DateUtils.getRelativeTimeSpanString(last.checkedAtMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            binding.headline.setText(R.string.health_last_check_title)
            binding.detail.text = getString(R.string.health_last_check_detail, whenText, last.total, last.problems)
        }
        binding.checkButton.setOnClickListener { startCheck() }
    }

    private fun startCheck() {
        checkJob?.cancel()
        binding.checkButton.isEnabled = false
        binding.problemList.removeAllViews()
        binding.headline.setText(R.string.health_checking)
        binding.detail.setText(R.string.health_checking_detail)
        checkJob = lifecycleScope.launch {
            try {
                val report = repository.checkBackupHealth { done, total ->
                    if (total > 0) runOnUiThread { binding.detail.text = getString(R.string.health_checking_progress, done, total) }
                }
                BackupHealthPrefs.save(applicationContext, report)
                show(report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.headline.setText(R.string.health_failed)
                binding.detail.text = e.displayText().resolve(this@BackupHealthActivity)
            } finally {
                binding.checkButton.isEnabled = true
                binding.checkButton.setText(R.string.health_check_again)
            }
        }
    }

    private fun show(report: HealthReport) {
        val problems = report.problems
        when {
            report.total == 0 -> {
                binding.headline.setText(R.string.health_empty_title)
                binding.detail.setText(R.string.health_empty_detail)
            }
            problems.isEmpty() && report.uncheckedCount == 0 -> {
                binding.headline.setText(R.string.health_good_title)
                binding.detail.text = resources.getQuantityString(R.plurals.health_good_detail, report.total, report.total)
            }
            problems.isEmpty() -> {
                binding.headline.setText(R.string.health_partial_title)
                binding.detail.text = getString(R.string.health_partial_detail, report.okCount, report.uncheckedCount)
            }
            else -> {
                binding.headline.text = resources.getQuantityString(R.plurals.health_problem_title, problems.size, problems.size)
                binding.detail.text = getString(R.string.health_problem_detail, report.okCount, report.total)
            }
        }
        val padV = (8 * resources.displayMetrics.density).toInt()
        for (item in problems.take(MAX_LISTED)) {
            binding.problemList.addView(
                TextView(this).apply {
                    textSize = 15f
                    setTextColor(getColor(R.color.on_surface))
                    setPadding(0, padV, 0, padV)
                    text = getString(
                        R.string.health_problem_row,
                        item.file.fileName,
                        reason(item),
                        Formatter.formatShortFileSize(this@BackupHealthActivity, item.file.fileSize.coerceAtLeast(0L)),
                    )
                },
            )
        }
        if (problems.size > MAX_LISTED) {
            binding.problemList.addView(
                TextView(this).apply {
                    textSize = 14f
                    setTextColor(getColor(R.color.text_secondary))
                    text = resources.getQuantityString(R.plurals.health_more, problems.size - MAX_LISTED, problems.size - MAX_LISTED)
                },
            )
        }
        binding.problemList.visibility = if (problems.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun reason(item: HealthItem): String = getString(
        when (item.status) {
            HealthStatus.MISSING -> R.string.health_reason_missing
            HealthStatus.NO_FILE -> R.string.health_reason_no_file
            HealthStatus.SIZE_CHANGED -> R.string.health_reason_size
            else -> R.string.health_reason_unchecked
        },
    )

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private companion object {
        const val MAX_LISTED = 100
    }
}
