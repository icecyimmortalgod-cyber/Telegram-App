package com.example.telegramstorage.ui.trash

import android.os.Bundle
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.TrashLogic
import com.example.telegramstorage.release.RecycleBinItem
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.displayText
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.telegramstorage.ui.showFromTap

/**
 * The trash: files you deleted wait here for 30 days. Restore puts them back in the library;
 * "Delete forever" removes them from your Telegram channel for good (always asks first).
 */
@AndroidEntryPoint
class TrashActivity : AppCompatActivity() {

    @Inject lateinit var repository: TelegramRepository

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(label(getString(R.string.trash_title), 26f, bold = true))
        root.addView(label(getString(R.string.trash_intro), 14f, secondary = true).apply { setPadding(0, pad / 2, 0, 0) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })

        val scroll = ScrollView(this).apply { addView(root, ViewGroup.LayoutParams(-1, -2)) }
        setContentView(scroll)
        scroll.applySystemBarPadding()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onResume() {
        super.onResume()
        // Files past their 30 days are removed first.
        lifecycleScope.launch {
            runCatching { repository.purgeExpiredTrash() }
            render()
        }
    }

    private suspend fun render() {
        val items = withContext(Dispatchers.IO) { repository.trashItems() }
        list.removeAllViews()
        if (items.isEmpty()) {
            list.addView(label(getString(R.string.trash_empty), 15f))
            return
        }
        for (item in items) list.addView(row(item))
        val pad = (8 * resources.displayMetrics.density).toInt()
        list.addView(
            MaterialButton(this).apply {
                text = getString(R.string.trash_empty_button)
                isAllCaps = false
                setOnClickListener { confirmEmpty(items) }
            },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = pad * 2 },
        )
    }

    private fun row(item: RecycleBinItem): LinearLayout {
        val pad = (8 * resources.displayMetrics.density).toInt()
        val days = TrashLogic.daysLeft(item.expiresAt, System.currentTimeMillis())
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
            addView(label(item.file.fileName, 16f, bold = true))
            addView(
                label(
                    getString(
                        R.string.trash_row_detail,
                        Formatter.formatShortFileSize(this@TrashActivity, item.file.fileSize.coerceAtLeast(0L)),
                        resources.getQuantityString(R.plurals.trash_days_left, days, days),
                    ),
                    14f,
                    secondary = true,
                ),
            )
            val buttons = LinearLayout(this@TrashActivity).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.addView(
                MaterialButton(this@TrashActivity).apply {
                    text = getString(R.string.trash_restore)
                    isAllCaps = false
                    setOnClickListener { restore(item) }
                },
            )
            buttons.addView(
                MaterialButton(this@TrashActivity).apply {
                    text = getString(R.string.trash_delete_forever)
                    isAllCaps = false
                    setOnClickListener { confirmForever(item) }
                },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = pad },
            )
            addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = pad })
        }
    }

    private fun restore(item: RecycleBinItem) {
        lifecycleScope.launch {
            try {
                repository.restoreFromTrash(listOf(item))
                toast(getString(R.string.trash_restored))
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.trash_failed, e.displayText().resolve(this@TrashActivity)))
            }
        }
    }

    private fun confirmForever(item: RecycleBinItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trash_forever_title)
            .setMessage(getString(R.string.trash_forever_message, item.file.fileName))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.trash_delete_forever) { _, _ -> deleteForever(listOf(item)) }
            .showFromTap()
    }

    private fun confirmEmpty(items: List<RecycleBinItem>) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trash_empty_title)
            .setMessage(getString(R.string.trash_empty_message, resources.getQuantityString(R.plurals.trash_count_files, items.size, items.size)))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.trash_delete_forever) { _, _ -> deleteForever(items) }
            .showFromTap()
    }

    private fun deleteForever(items: List<RecycleBinItem>) {
        lifecycleScope.launch {
            try {
                repository.deleteTrashedForever(items)
                toast(getString(R.string.trash_deleted_forever))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.trash_failed, e.displayText().resolve(this@TrashActivity)))
            }
            render()
        }
    }

    private fun label(value: String, sizeSp: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(getColor(if (secondary) R.color.text_secondary else R.color.on_surface))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
