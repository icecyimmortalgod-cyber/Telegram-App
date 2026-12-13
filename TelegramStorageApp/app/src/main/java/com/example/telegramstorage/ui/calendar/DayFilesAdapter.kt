package com.example.telegramstorage.ui.calendar

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ItemCalendarFileBinding
import com.example.telegramstorage.databinding.ItemCalendarThumbBinding
import com.example.telegramstorage.ui.main.designColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The files of the selected day: photos and videos as a [SPAN_COUNT]-column thumbnail grid, every other file as a
 * full-width row. [CalendarLogic.arrange] puts the media first, so the two kinds never mix.
 */
internal class DayFilesAdapter(
    private val loader: ThumbnailLoader,
    private val scope: CoroutineScope,
    private val thumbPx: Int,
    private val onTap: (TelegramFile) -> Unit,
) : ListAdapter<TelegramFile, RecyclerView.ViewHolder>(DIFF) {

    /** How many grid columns a row takes: 1 for a thumbnail, all of them for a file row. */
    fun spanSize(position: Int): Int =
        if (position in 0 until itemCount && getItem(position).isMedia) 1 else SPAN_COUNT

    override fun getItemViewType(position: Int) = if (getItem(position).isMedia) TYPE_THUMB else TYPE_FILE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_THUMB) ThumbHolder(ItemCalendarThumbBinding.inflate(inflater, parent, false))
        else FileHolder(ItemCalendarFileBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val file = getItem(position)
        when (holder) {
            is ThumbHolder -> holder.bind(file)
            is FileHolder -> holder.bind(file)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        (holder as? ThumbHolder)?.cancel()
        super.onViewRecycled(holder)
    }

    private inner class ThumbHolder(val b: ItemCalendarThumbBinding) : RecyclerView.ViewHolder(b.root) {
        private var job: Job? = null
        private var boundId = -1L

        fun bind(file: TelegramFile) {
            cancel()
            boundId = file.id
            b.videoBadge.visibility = if (file.category == FileCategory.VIDEOS) View.VISIBLE else View.GONE
            b.photo.contentDescription = file.fileName
            b.root.setOnClickListener { onTap(file) }

            val ready = loader.cached(file)
            if (ready != null) {
                b.photo.setImageBitmap(ready)
                return
            }
            // Instant tiny preview, then the real thumbnail (same as the category grid).
            b.photo.setImageBitmap(loader.mini(file))
            if (file.thumbFileId == null) return
            job = scope.launch {
                val bmp = loader.load(file, thumbPx)
                if (bmp != null && boundId == file.id) b.photo.setImageBitmap(bmp)
            }
        }

        fun cancel() {
            job?.cancel()
            job = null
        }
    }

    private inner class FileHolder(val b: ItemCalendarFileBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(file: TelegramFile) {
            val ctx = b.root.context
            b.fileName.text = file.fileName
            val time = android.text.format.DateFormat.getTimeFormat(ctx).format(file.uploadedAt)
            b.fileSize.text = ctx.getString(
                R.string.calendar_file_meta, file.category.label(ctx.resources),
                Formatter.formatShortFileSize(ctx, file.fileSize), time,
            )
            b.fileIcon.setColorFilter(file.category.designColor(ctx))
            b.fileIcon.setImageResource(iconFor(file.category))
            b.root.setOnClickListener { onTap(file) }
        }
    }

    private fun iconFor(c: FileCategory) = when (c) {
        FileCategory.IMAGES -> R.drawable.ic_line_image
        FileCategory.VIDEOS -> R.drawable.ic_line_video
        FileCategory.PDFS -> R.drawable.ic_line_pdf
        FileCategory.DOCUMENTS -> R.drawable.ic_line_doc
        FileCategory.OTHER -> R.drawable.ic_line_folder
    }

    companion object {
        const val SPAN_COUNT = 4
        private const val TYPE_THUMB = 0
        private const val TYPE_FILE = 1

        private val DIFF = object : DiffUtil.ItemCallback<TelegramFile>() {
            override fun areItemsTheSame(a: TelegramFile, b: TelegramFile) = a.id == b.id
            override fun areContentsTheSame(a: TelegramFile, b: TelegramFile) = a == b
        }
    }
}
