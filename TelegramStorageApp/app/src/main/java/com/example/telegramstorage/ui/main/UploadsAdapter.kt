package com.example.telegramstorage.ui.main

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.databinding.ItemUploadHeaderBinding
import com.example.telegramstorage.databinding.ItemUploadRowBinding
import com.example.telegramstorage.upload.UploadQueueModel

/** The list in the upload queue sheet: section headers and one row per file. */
class UploadsAdapter(
    private val onCancel: (Long) -> Unit,
    private val onHeaderAction: (Action) -> Unit,
) : ListAdapter<UploadsAdapter.Entry, RecyclerView.ViewHolder>(DIFF) {

    enum class Action { RETRY, CLEAR }

    sealed interface Entry {
        data class Header(val title: String, val actionLabel: String?, val action: Action?) : Entry

        /** [detail] and [percentText] are already formatted, so a change in either redraws the row. */
        data class FileRow(val row: UploadQueueModel.Row, val detail: String, val percentText: String) : Entry
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is Entry.Header) TYPE_HEADER else TYPE_ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemUploadHeaderBinding.inflate(inflater, parent, false))
        } else {
            RowHolder(ItemUploadRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val e = getItem(position)) {
            is Entry.Header -> (holder as HeaderHolder).bind(e)
            is Entry.FileRow -> (holder as RowHolder).bind(e)
        }
    }

    private inner class HeaderHolder(private val b: ItemUploadHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(e: Entry.Header) {
            b.headerTitle.text = e.title
            val action = e.action
            if (action == null || e.actionLabel == null) {
                b.headerAction.visibility = View.GONE
            } else {
                b.headerAction.visibility = View.VISIBLE
                b.headerAction.text = e.actionLabel
                b.headerAction.setOnClickListener { onHeaderAction(action) }
            }
        }
    }

    private inner class RowHolder(private val b: ItemUploadRowBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(e: Entry.FileRow) {
            val ctx = b.root.context
            val r = e.row
            b.rowName.text = r.name
            b.rowDetail.text = e.detail
            b.rowDetail.setTextColor(ctx.getColor(if (r.state == UploadQueueModel.State.FAILED) R.color.v2_error else R.color.v2_secondary))
            b.rowIcon.setImageResource(iconFor(r.category))
            b.rowPercent.rollKey = r.id // a recycled row switches instantly; the same upload rolls
            b.rowPercent.text = e.percentText
            b.rowDone.visibility = if (r.state == UploadQueueModel.State.DONE) View.VISIBLE else View.GONE

            when (r.state) {
                UploadQueueModel.State.UPLOADING -> {
                    b.rowBar.visibility = View.VISIBLE
                    b.rowBar.isIndeterminate = false
                    b.rowBar.setProgressCompat(r.percent.coerceIn(0, 100), true)
                }
                UploadQueueModel.State.PREPARING, UploadQueueModel.State.STARTING -> {
                    b.rowBar.visibility = View.VISIBLE
                    b.rowBar.isIndeterminate = true
                }
                else -> b.rowBar.visibility = View.GONE
            }
            val cancellable = r.state != UploadQueueModel.State.FAILED && r.state != UploadQueueModel.State.DONE
            b.rowCancel.visibility = if (cancellable) View.VISIBLE else View.GONE
            b.rowCancel.setOnClickListener { onCancel(r.id) }
        }
    }

    private fun iconFor(c: FileCategory) = when (c) {
        FileCategory.IMAGES -> R.drawable.ic_line_image
        FileCategory.VIDEOS -> R.drawable.ic_line_video
        FileCategory.PDFS -> R.drawable.ic_line_pdf
        FileCategory.DOCUMENTS -> R.drawable.ic_line_doc
        FileCategory.OTHER -> R.drawable.ic_line_folder
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ROW = 1

        val DIFF = object : DiffUtil.ItemCallback<Entry>() {
            override fun areItemsTheSame(a: Entry, b: Entry): Boolean = when {
                a is Entry.Header && b is Entry.Header -> a.title == b.title
                a is Entry.FileRow && b is Entry.FileRow -> a.row.id == b.row.id
                else -> false
            }

            override fun areContentsTheSame(a: Entry, b: Entry): Boolean = a == b
        }
    }
}
