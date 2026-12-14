package com.example.telegramstorage.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.databinding.ItemRecentBinding
import com.example.telegramstorage.ui.Haptics
import com.example.telegramstorage.ui.SkeletonDrawable
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** A row on Home: a stored file, or the upload that is running right now (from UploadTracker). */
sealed class RecentItem {
    data class File(val file: TelegramFile) : RecentItem()

    /** [percent] 0..100 while sending, -1 when not known yet. */
    data class Uploading(val name: String, val sizeBytes: Long, val percent: Int) : RecentItem()

    /** Shimmer skeleton placeholder shown on cold start while Room loads. */
    data class Skeleton(val index: Int) : RecentItem()
}

/** Whole calendar days from [dateMillis] to [nowMillis]: 0 = today, 1 = yesterday, negative = in the future. */
internal fun dayOffset(dateMillis: Long, nowMillis: Long): Int {
    fun midnight(t: Long) = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return Math.round((midnight(nowMillis) - midnight(dateMillis)) / 86_400_000.0).toInt()
}

/** Fills one [ItemRecentBinding]; shared by the Recent list and the search results. */
internal object RecentRow {

    /** "Just now", "5 minutes ago", "Yesterday", "3 days ago", then the date once it is a week old. */
    private fun dayLabel(ctx: Context, date: Date): String {
        val now = System.currentTimeMillis()
        return when (dayOffset(date.time, now)) {
            0 -> when {
                date.time > now -> ctx.getString(R.string.today) // clock skew: never "in 2 minutes"
                now - date.time < DateUtils.MINUTE_IN_MILLIS -> ctx.getString(R.string.just_now)
                else -> DateUtils.getRelativeTimeSpanString(date.time, now, DateUtils.MINUTE_IN_MILLIS).toString()
            }
            1 -> ctx.getString(R.string.yesterday)
            in 2..6 -> DateUtils.getRelativeTimeSpanString(date.time, now, DateUtils.DAY_IN_MILLIS).toString()
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(date)
        }
    }

    private fun iconFor(c: FileCategory) = when (c) {
        FileCategory.IMAGES -> R.drawable.ic_line_image
        FileCategory.VIDEOS -> R.drawable.ic_line_video
        FileCategory.PDFS -> R.drawable.ic_line_pdf
        FileCategory.DOCUMENTS -> R.drawable.ic_line_doc
        FileCategory.OTHER -> R.drawable.ic_line_folder
    }

    private fun tileBg(c: FileCategory) = when (c) {
        FileCategory.IMAGES -> R.color.tile_images_bg
        FileCategory.VIDEOS -> R.color.tile_videos_bg
        FileCategory.PDFS -> R.color.tile_pdfs_bg
        FileCategory.DOCUMENTS -> R.color.tile_docs_bg
        FileCategory.OTHER -> R.color.tile_other_bg
    }

    private fun tileIcon(c: FileCategory) = when (c) {
        FileCategory.IMAGES -> R.color.tile_images_icon
        FileCategory.VIDEOS -> R.color.tile_videos_icon
        FileCategory.PDFS -> R.color.tile_pdfs_icon
        FileCategory.DOCUMENTS -> R.color.tile_docs_icon
        FileCategory.OTHER -> R.color.tile_other_icon
    }

    private fun tile(b: ItemRecentBinding, c: FileCategory) {
        val ctx = b.root.context
        b.recentIconTile.setBackgroundResource(R.drawable.bg_icon_tile)
        b.recentIconTile.backgroundTintList = ColorStateList.valueOf(ctx.getColor(tileBg(c)))
        b.recentIcon.visibility = View.VISIBLE
        b.recentIcon.setImageResource(iconFor(c))
        b.recentIcon.imageTintList = ColorStateList.valueOf(ctx.getColor(tileIcon(c)))
        b.recentName.background = null
        b.recentMeta.background = null
    }

    fun bindPlaceholder(b: ItemRecentBinding) {
        val d = b.root.resources.displayMetrics.density
        b.recentIconTile.backgroundTintList = null
        b.recentIconTile.background = SkeletonDrawable(10f * d)
        b.recentIcon.visibility = View.INVISIBLE
        b.recentName.text = "                "
        b.recentName.background = SkeletonDrawable(6f * d)
        b.recentMeta.text = "          "
        b.recentMeta.background = SkeletonDrawable(5f * d)
        b.recentProgress.visibility = View.GONE
        b.ageChip.visibility = View.GONE
        b.kebab.visibility = View.INVISIBLE
        b.kebab.setOnClickListener(null)
        b.root.isClickable = false
        b.root.setOnClickListener(null)
    }

    fun bindFile(
        b: ItemRecentBinding,
        file: TelegramFile,
        onTap: (TelegramFile) -> Unit,
        onMenu: (TelegramFile, View) -> Unit,
    ) {
        val ctx = b.root.context
        tile(b, file.category)
        b.recentName.text = file.fileName
        b.recentMeta.text = "${Formatter.formatShortFileSize(ctx, file.fileSize.coerceAtLeast(0L))} · ${dayLabel(ctx, file.displayDate)}"
        b.recentProgress.visibility = View.GONE

        // Dust marker: how long the file has been untouched ("1y", "2y", "3y+"); never for kept files.
        val age = DustPolicy.ageMonths(file.dustReference, System.currentTimeMillis())
        val chip = if (file.keepForever) null else DustPolicy.ageChip(age)
        b.ageChip.text = chip
        b.ageChip.visibility = if (chip != null) View.VISIBLE else View.GONE

        b.kebab.visibility = View.VISIBLE
        b.kebab.setOnClickListener {
            Haptics.select(b.kebab)
            onMenu(file, b.kebab)
        }
        b.root.isClickable = true
        b.root.setOnClickListener {
            Haptics.tap(b.root)
            onTap(file)
        }
    }

    fun bindUploading(b: ItemRecentBinding, item: RecentItem.Uploading) {
        val ctx = b.root.context
        tile(b, FileCategory.OTHER)
        b.recentName.text = item.name
        b.recentMeta.text = if (item.percent >= 0) ctx.getString(R.string.recent_uploading_percent, item.percent)
        else ctx.getString(R.string.recent_uploading_prepare)
        b.ageChip.visibility = View.GONE
        b.kebab.visibility = View.GONE
        b.recentProgress.visibility = View.VISIBLE
        if (item.percent >= 0) {
            b.recentProgress.isIndeterminate = false
            b.recentProgress.setProgressCompat(item.percent, true)
        } else {
            b.recentProgress.isIndeterminate = true
        }
        b.root.isClickable = false
        b.root.setOnClickListener(null)
    }
}

/** Each row is its own glass card; the outline clip keeps the press ripple inside the rounded corners. */
internal class RecentHolder(val b: ItemRecentBinding) : RecyclerView.ViewHolder(b.root) {
    init {
        Glass.apply(b.root, 18f)
        b.root.clipToOutline = true
    }
}

private fun inflateRow(parent: ViewGroup) =
    RecentHolder(ItemRecentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

/** The 8 newest files (plus the running upload on top). */
internal class RecentAdapter(
    private val onTap: (TelegramFile) -> Unit,
    private val onMenu: (TelegramFile, View) -> Unit,
) : ListAdapter<RecentItem, RecentHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = inflateRow(parent)

    override fun onBindViewHolder(holder: RecentHolder, position: Int) {
        when (val item = getItem(position)) {
            is RecentItem.File -> RecentRow.bindFile(holder.b, item.file, onTap, onMenu)
            is RecentItem.Uploading -> RecentRow.bindUploading(holder.b, item)
            is RecentItem.Skeleton -> RecentRow.bindPlaceholder(holder.b)
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<RecentItem>() {
            override fun areItemsTheSame(a: RecentItem, b: RecentItem) = when {
                a is RecentItem.File && b is RecentItem.File -> a.file.id == b.file.id
                a is RecentItem.Uploading && b is RecentItem.Uploading -> true
                a is RecentItem.Skeleton && b is RecentItem.Skeleton -> a.index == b.index
                else -> false
            }

            override fun areContentsTheSame(a: RecentItem, b: RecentItem) = a == b
        }
    }
}

/** Cross-category search results, loaded page by page. */
internal class SearchAdapter(
    private val onTap: (TelegramFile) -> Unit,
    private val onMenu: (TelegramFile, View) -> Unit,
) : PagingDataAdapter<TelegramFile, RecentHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = inflateRow(parent)

    override fun onBindViewHolder(holder: RecentHolder, position: Int) {
        val file = getItem(position)
        if (file == null) {
            RecentRow.bindPlaceholder(holder.b)
            return
        }
        RecentRow.bindFile(holder.b, file, onTap, onMenu)
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<TelegramFile>() {
            override fun areItemsTheSame(a: TelegramFile, b: TelegramFile) = a.id == b.id
            override fun areContentsTheSame(a: TelegramFile, b: TelegramFile) = a == b
        }
    }
}
