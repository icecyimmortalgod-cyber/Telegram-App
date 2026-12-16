package com.example.telegramstorage.ui.favourites

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.Favourites
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.ui.main.Glass
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Every file the user starred, newest first. */
@AndroidEntryPoint
class FavouritesActivity : AppCompatActivity() {

    @Inject lateinit var repository: TelegramRepository

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(label(getString(R.string.favourites_title), 26f, R.color.warm_white))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
        val scroll = ScrollView(this).apply { addView(root, ViewGroup.LayoutParams(-1, -2)) }
        setContentView(scroll)
        scroll.applySystemBarPadding()
    }

    override fun onResume() {
        super.onResume()
        // Reloaded on every return, so a file unstarred on its detail screen drops out.
        lifecycleScope.launch {
            val files = repository.allFiles().first()
                .filter { Favourites.contains(this@FavouritesActivity, it) }
                .sortedByDescending { it.displayDate }
            list.removeAllViews()
            if (files.isEmpty()) list.addView(label(getString(R.string.favourites_empty), 15f, R.color.cool_grey))
            files.forEach { list.addView(row(it), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }) }
        }
    }

    private fun row(file: TelegramFile) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        Glass.apply(this, 22f)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        addView(label(file.fileName, 16f, R.color.warm_white))
        addView(label(Formatter.formatShortFileSize(this@FavouritesActivity, file.fileSize.coerceAtLeast(0L)), 12f, R.color.cool_grey))
        setOnClickListener {
            startActivity(Intent(this@FavouritesActivity, FileDetailActivity::class.java).putExtra("file_id", file.id))
        }
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(getColor(color))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
