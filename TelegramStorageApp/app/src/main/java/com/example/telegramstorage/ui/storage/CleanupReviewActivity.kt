package com.example.telegramstorage.ui.storage

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.RecoverableSecurityException
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.CleanupKind
import com.example.telegramstorage.data.CleanupMedia
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.showFromTap
import com.example.telegramstorage.ui.viewer.ZoomImageView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Review step of "Smart cleanup": the files of one group (duplicates, screenshots, blurry photos or big
 * videos) with a picture, name, size and date for each. Tap a picture to look at it full screen, untick
 * what you want to keep, then remove only what is ticked. Removal asks first and (Android 11+) goes to
 * the phone's own bin. Duplicates say which identical copy is kept.
 */
class CleanupReviewActivity : AppCompatActivity() {

    private lateinit var kind: CleanupKind
    private var items: List<CleanupMedia> = emptyList()
    private val selected = HashSet<Uri>()

    private lateinit var summary: TextView
    private lateinit var toggleAll: MaterialButton
    private lateinit var removeButton: MaterialButton
    private lateinit var adapter: RowAdapter

    private val thumbs = LruCache<Uri, Bitmap>(THUMB_CACHE_ENTRIES)

    /** Phone copies still waiting to be removed (Android 9/10 remove one by one). */
    private var pendingRemoval: List<CleanupMedia> = emptyList()
    private var pendingBytes: Long = 0L

    private val legacyWritePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) removeOneByOne() else finishRemoval(removedAll = false)
    }

    /** Android 11+: the system's "move to bin" dialog. Android 10: the per-file "allow" dialog. */
    private val systemRemoval = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (Build.VERSION.SDK_INT >= 30) {
            if (result.resultCode == Activity.RESULT_OK) {
                finishRemoval(removedAll = true)
            } else {
                pendingRemoval = emptyList()
                toast(getString(R.string.cleanup_cancelled)) // stay here: the selection is still intact
            }
        } else if (result.resultCode == Activity.RESULT_OK) {
            removeOneByOne()
        } else {
            finishRemoval(removedAll = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        kind = runCatching { CleanupKind.valueOf(intent.getStringExtra(EXTRA_KIND).orEmpty()) }.getOrNull() ?: run {
            finish()
            return
        }
        val found = CleanupSession.result?.items(kind).orEmpty()
        if (found.isEmpty()) { // the process was restarted and the scan result is gone: go back and scan again
            finish()
            return
        }
        items = if (kind == CleanupKind.DUPLICATES) {
            found.sortedWith(compareBy({ it.duplicateOf.orEmpty() }, { it.name }))
        } else {
            found
        }
        // Duplicates and screenshots start ticked. Blurry photos and big videos start unticked: look, then choose.
        if (kind == CleanupKind.DUPLICATES || kind == CleanupKind.SCREENSHOTS) selected += items.map { it.uri }

        buildScreen()
        refreshSelection()
    }

    private fun buildScreen() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val toolbar = MaterialToolbar(this).apply {
            title = getString(kindTitle(kind))
            setTitleTextColor(getColor(R.color.on_surface))
            setNavigationIcon(R.drawable.ic_line_back)
            setNavigationIconTint(getColor(R.color.on_surface))
            setNavigationContentDescription(R.string.cd_back)
            setNavigationOnClickListener { finish() }
            setBackgroundColor(0)
        }
        val hint = TextView(this).apply {
            text = getString(R.string.cleanup_review_tap_hint)
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(pad, 0, pad, pad / 2)
        }
        summary = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.on_surface))
        }
        toggleAll = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            setOnClickListener {
                if (selected.size == items.size) selected.clear() else selected += items.map { it.uri }
                adapter.notifyDataSetChanged()
                refreshSelection()
            }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, 0, pad / 2, 0)
            addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggleAll, LinearLayout.LayoutParams(-2, -2))
        }

        adapter = RowAdapter()
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@CleanupReviewActivity)
            adapter = this@CleanupReviewActivity.adapter
            clipToPadding = false
            setPadding(pad, 0, pad, pad / 2)
        }

        removeButton = MaterialButton(this).apply {
            isAllCaps = false
            setOnClickListener { confirm() }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar, LinearLayout.LayoutParams(-1, -2))
            addView(hint, LinearLayout.LayoutParams(-1, -2))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(removeButton, LinearLayout.LayoutParams(-1, -2).apply { setMargins(pad, pad / 2, pad, pad) })
        }
        setContentView(root)
        root.applySystemBarPadding()
    }

    private fun kindTitle(kind: CleanupKind) = when (kind) {
        CleanupKind.DUPLICATES -> R.string.cleanup_kind_duplicates
        CleanupKind.SCREENSHOTS -> R.string.cleanup_kind_screenshots
        CleanupKind.BLURRY -> R.string.cleanup_kind_blurry
        CleanupKind.BIG_VIDEOS -> R.string.cleanup_kind_big_videos
    }

    private fun selectedItems(): List<CleanupMedia> = items.filter { it.uri in selected }

    private fun refreshSelection() {
        val chosen = selectedItems()
        val bytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
        val size = Formatter.formatShortFileSize(this, bytes)
        summary.text = getString(R.string.cleanup_review_selected, chosen.size, items.size, size)
        toggleAll.setText(if (selected.size == items.size) R.string.cleanup_review_select_none else R.string.cleanup_review_select_all)
        removeButton.text = getString(R.string.cleanup_group_button, size)
        removeButton.isEnabled = chosen.isNotEmpty()
    }

    // ---- Looking at a file ---------------------------------------------------------------

    private fun preview(media: CleanupMedia) {
        if (media.isVideo) {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(media.uri, "video/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
            } catch (_: ActivityNotFoundException) {
                toast(getString(R.string.cleanup_review_cannot_open))
            }
            return
        }
        lifecycleScope.launch {
            val metrics = resources.displayMetrics
            val side = (maxOf(metrics.widthPixels, metrics.heightPixels) * 2).coerceAtMost(MAX_FULL_SIDE)
            val bitmap = withContext(Dispatchers.IO) { CleanupPictures.full(this@CleanupReviewActivity, media, side) }
            if (bitmap == null) {
                toast(getString(R.string.cleanup_review_cannot_open))
                return@launch
            }
            showFullScreen(media, bitmap)
        }
    }

    private fun showFullScreen(media: CleanupMedia, bitmap: Bitmap) {
        val density = resources.displayMetrics.density
        val image = ZoomImageView(this).apply {
            setImageBitmap(bitmap)
            contentDescription = getString(R.string.cleanup_review_preview_cd, media.name)
        }
        val close = MaterialButton(this).apply {
            text = getString(R.string.cleanup_review_close)
            isAllCaps = false
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(image, FrameLayout.LayoutParams(-1, -1))
            addView(
                close,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    val m = (16 * density).toInt()
                    setMargins(m, m * 2, m, m)
                },
            )
        }
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(frame)
        close.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // ---- Removing ------------------------------------------------------------------------

    private fun confirm() {
        val chosen = selectedItems()
        if (chosen.isEmpty()) return
        val bytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
        val size = Formatter.formatShortFileSize(this, bytes)
        val note = if (Build.VERSION.SDK_INT >= 30) R.string.cleanup_confirm_bin_note else R.string.cleanup_confirm_no_bin_note
        val count = resources.getQuantityString(R.plurals.cleanup_items, chosen.size, chosen.size)
        val message = getString(R.string.cleanup_confirm_message, count, size) + "\n\n" + getString(note)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cleanup_confirm_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.cleanup_confirm_action) { _, _ -> startRemoval(chosen, bytes) }
            .showFromTap()
    }

    private fun startRemoval(chosen: List<CleanupMedia>, bytes: Long) {
        pendingRemoval = chosen
        pendingBytes = bytes
        val uris: List<Uri> = chosen.map { it.uri }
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

    /** Tells the result, then goes back to the list, which looks again and shows what is left. */
    private fun finishRemoval(removedAll: Boolean) {
        pendingRemoval = emptyList()
        if (removedAll) {
            toast(getString(R.string.cleanup_done, Formatter.formatShortFileSize(this, pendingBytes)))
        } else {
            toast(getString(R.string.cleanup_failed))
        }
        finish()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---- The list ------------------------------------------------------------------------

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder = RowHolder(buildRow())

        override fun onBindViewHolder(holder: RowHolder, position: Int) = holder.bind(items[position])

        override fun onViewRecycled(holder: RowHolder) {
            holder.job?.cancel()
            holder.job = null
        }
    }

    private inner class RowHolder(val views: RowViews) : RecyclerView.ViewHolder(views.root) {
        var job: Job? = null

        fun bind(media: CleanupMedia) {
            job?.cancel()
            val ctx = this@CleanupReviewActivity
            views.name.text = media.name
            val parts = ArrayList<String>()
            parts += Formatter.formatShortFileSize(ctx, media.size.coerceAtLeast(0L))
            if (media.addedSeconds > 0) parts += DateFormat.getMediumDateFormat(ctx).format(Date(media.addedSeconds * 1000))
            views.detail.text = parts.joinToString(" \u00b7 ")
            val sameAs = media.duplicateOf
            views.extra.visibility = if (sameAs != null) View.VISIBLE else View.GONE
            if (sameAs != null) views.extra.text = getString(R.string.cleanup_review_same_as, sameAs)

            views.check.setOnCheckedChangeListener(null)
            views.check.isChecked = media.uri in selected
            views.check.contentDescription = getString(R.string.cleanup_review_checkbox_cd, media.name)
            views.check.setOnCheckedChangeListener { _, checked ->
                if (checked) selected += media.uri else selected -= media.uri
                refreshSelection()
            }
            views.root.setOnClickListener { views.check.toggle() }
            views.thumb.contentDescription = getString(R.string.cleanup_review_preview_cd, media.name)
            views.thumb.setOnClickListener { preview(media) }

            val cached = thumbs.get(media.uri)
            if (cached != null) {
                views.thumb.setImageBitmap(cached)
            } else {
                views.thumb.setImageDrawable(null)
                job = lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) { CleanupPictures.thumbnail(ctx, media, THUMB_PX) }
                    if (bmp != null) {
                        thumbs.put(media.uri, bmp)
                        views.thumb.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private class RowViews(
        val root: View,
        val check: CheckBox,
        val thumb: ImageView,
        val name: TextView,
        val detail: TextView,
        val extra: TextView,
    )

    private fun buildRow(): RowViews {
        val density = resources.displayMetrics.density
        val pad = (8 * density).toInt()
        val check = CheckBox(this)
        val thumbSize = (80 * density).toInt()
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(0x22808080)
            }
        }
        val name = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.on_surface))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        val detail = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.text_secondary))
        }
        val extra = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.text_secondary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(detail)
            addView(extra)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, pad, 0, pad)
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            addView(check, LinearLayout.LayoutParams(-2, -2))
            addView(thumb, LinearLayout.LayoutParams(thumbSize, thumbSize).apply { marginStart = pad / 2 })
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = pad * 2 })
        }
        return RowViews(row, check, thumb, name, detail, extra)
    }

    companion object {
        const val EXTRA_KIND = "kind"

        /** Longest side of a row picture, in pixels (shown at 80 dp). */
        private const val THUMB_PX = 256
        private const val THUMB_CACHE_ENTRIES = 120

        /** Upper limit for the full-screen look (about 28 MB as a bitmap at 4:3). */
        private const val MAX_FULL_SIDE = 3072
    }
}
