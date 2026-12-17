package com.example.telegramstorage.ui.share

import android.os.Bundle
import android.text.format.DateUtils
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.example.telegramstorage.R
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.data.LinkShare
import com.example.telegramstorage.data.LinkShareManager
import com.example.telegramstorage.ui.sendLink
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.example.telegramstorage.share.SafeShareEntry
import com.example.telegramstorage.share.SafeShareExpiryWorker
import com.example.telegramstorage.share.SafeShareManager
import com.example.telegramstorage.ui.applySystemBarPadding
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.AndroidEntryPoint

/** Lists the files currently shared with "Share safely" and lets you stop any of them right now. */
@AndroidEntryPoint
class SafeSharesActivity : AppCompatActivity() {

    private lateinit var list: LinearLayout
    private lateinit var manager: SafeShareManager
    @Inject lateinit var links: LinkShareManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = SafeShareManager(applicationContext)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(label(getString(R.string.safe_share_title), 26f, bold = true))
        root.addView(label(getString(R.string.safe_share_screen_intro), 14f, secondary = true).apply { setPadding(0, pad / 2, 0, 0) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
        root.addView(label(getString(R.string.safe_share_limit_note), 13f, secondary = true).apply { setPadding(0, pad, 0, 0) })

        val scroll = ScrollView(this).apply { addView(root, ViewGroup.LayoutParams(-1, -2)) }
        setContentView(scroll)
        scroll.applySystemBarPadding()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onResume() {
        super.onResume()
        render()
        // Finds shares made before a reinstall; [change] redraws the list afterwards.
        change {
            links.recover()
            links.deleteExpired() // an expired channel is deleted as soon as this screen opens
        }
    }

    private fun render() {
        list.removeAllViews()
        val entries = manager.active()
        val shared = links.all()
        for (share in shared) list.addView(linkRow(share))
        if (entries.isEmpty() && shared.isEmpty()) {
            list.addView(label(getString(R.string.safe_share_none), 15f))
            return
        }
        for (entry in entries) list.addView(row(entry))
    }

    private fun row(entry: SafeShareEntry): LinearLayout {
        val pad = (8 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
            addView(label(entry.name, 16f, bold = true))
            val ends = DateUtils.getRelativeTimeSpanString(entry.expiresAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            addView(label(getString(R.string.safe_share_ends_in, ends), 14f, secondary = true))
            addView(
                MaterialButton(this@SafeSharesActivity).apply {
                    text = getString(R.string.safe_share_stop)
                    isAllCaps = false
                    setOnClickListener {
                        manager.stop(entry.id)
                        SafeShareExpiryWorker.schedule(applicationContext)
                        Toast.makeText(this@SafeSharesActivity, R.string.safe_share_stopped, Toast.LENGTH_SHORT).show()
                        render()
                    }
                },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = pad },
            )
        }
    }

    private fun linkRow(share: LinkShare): LinearLayout {
        val pad = (8 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
            addView(label(share.name, 16f, bold = true))
            val status = when {
                share.link.isEmpty() -> getString(R.string.link_share_off)
                share.expiresAt == 0L -> getString(R.string.link_share_until_removed_status)
                else -> getString(
                    R.string.safe_share_ends_in,
                    DateUtils.getRelativeTimeSpanString(share.expiresAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                )
            }
            addView(label(status, 14f, secondary = true))
            fun button(text: Int, run: () -> Unit) = addView(
                MaterialButton(this@SafeSharesActivity).apply {
                    setText(text)
                    isAllCaps = false
                    setOnClickListener { run() }
                },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = pad },
            )
            if (share.link.isNotEmpty()) {
                button(R.string.link_share_send) { sendLink(share.link) }
                button(R.string.link_share_turn_off) { change { links.turnOffLink(share) } }
            }
            button(R.string.link_share_delete) { change { links.delete(share) } }
        }
    }

    private fun change(action: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(this@SafeSharesActivity, R.string.link_share_failed, Toast.LENGTH_LONG).show()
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

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
