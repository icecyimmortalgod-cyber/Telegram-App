package com.example.telegramstorage.ui.calendar

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ItemCalendarThumbBinding
import com.example.telegramstorage.ui.main.GlassFolderView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal sealed class FilesItem {
    data class Folder(val category: FileCategory, val count: Int) : FilesItem()
    data class Month(val name: String, val meta: String) : FilesItem()
    data class Photo(val file: TelegramFile) : FilesItem()
}

/** The Folders view: two folders to a row, then each month's photos three to a row. */
internal class FilesAdapter(
    private val loader: ThumbnailLoader,
    private val scope: CoroutineScope,
    private val thumbPx: Int,
    private val onFolder: (FileCategory) -> Unit,
    private val onTap: (TelegramFile) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items = emptyList<FilesItem>()

    fun submit(list: List<FilesItem>) {
        if (list == items) return
        items = list
        notifyDataSetChanged()
    }

    fun spanSize(position: Int) = when (items.getOrNull(position)) {
        is FilesItem.Folder -> SPANS / 2
        is FilesItem.Photo -> SPANS / 3
        else -> SPANS
    }

    override fun getItemCount() = items.size

    override fun getItemViewType(position: Int) = when (items[position]) {
        is FilesItem.Folder -> FOLDER
        is FilesItem.Month -> MONTH
        is FilesItem.Photo -> PHOTO
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        val gap = (6 * context.resources.displayMetrics.density).toInt()
        return when (viewType) {
            FOLDER -> FolderHolder(
                GlassFolderView(context).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(gap, gap, gap, gap) }
                },
            )
            MONTH -> MonthHolder(
                LinearLayout(context).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    setPadding(gap, gap * 3, gap, gap)
                    addView(
                        TextView(context).apply { setTextAppearance(R.style.V2_Text_Section) },
                        LinearLayout.LayoutParams(0, -2, 1f),
                    )
                    addView(
                        TextView(context).apply {
                            setTextAppearance(R.style.V2_Text_Meta)
                            gravity = Gravity.END
                        },
                    )
                },
            )
            else -> PhotoHolder(ItemCalendarThumbBinding.inflate(LayoutInflater.from(context), parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is FilesItem.Folder -> (holder as FolderHolder).bind(item)
            is FilesItem.Month -> (holder as MonthHolder).bind(item)
            is FilesItem.Photo -> (holder as PhotoHolder).bind(item.file)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        (holder as? PhotoHolder)?.cancel()
    }

    private inner class FolderHolder(val view: GlassFolderView) : RecyclerView.ViewHolder(view) {
        fun bind(item: FilesItem.Folder) {
            view.category = item.category
            view.title = item.category.label(view.resources)
            view.subtitle = view.resources.getQuantityString(R.plurals.storage_files, item.count, item.count)
            view.setOnClickListener { onFolder(item.category) }
        }
    }

    private class MonthHolder(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        fun bind(item: FilesItem.Month) {
            (row.getChildAt(0) as TextView).text = item.name
            (row.getChildAt(1) as TextView).text = item.meta
        }
    }

    private inner class PhotoHolder(val b: ItemCalendarThumbBinding) : RecyclerView.ViewHolder(b.root) {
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
            b.photo.setImageBitmap(loader.mini(file))
            if (file.thumbFileId == null && file.category != FileCategory.IMAGES) return
            job = scope.launch {
                val bitmap = loader.load(file, thumbPx)
                if (bitmap != null && boundId == file.id) b.photo.setImageBitmap(bitmap)
            }
        }

        fun cancel() {
            job?.cancel()
            job = null
        }
    }

    companion object {
        const val SPANS = 6
        private const val FOLDER = 0
        private const val MONTH = 1
        private const val PHOTO = 2
    }
}
