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
import com.example.telegramstorage.ui.haptics.Haptics
import com.example.telegramstorage.ui.widget.LiquidPillView
import com.example.telegramstorage.upload.UploadQueueModel

/** The list in the upload queue sheet: section headers and one row per file. */
class UploadsAdapter(
    private val onCancel: (Long) -> Unit,
    private val onHeaderAction: (Action) -> Unit,
) : ListAdapter<UploadsAdapter.Entry, RecyclerView.ViewHolder>(DIFF) {

    enum class Action { RETRY, CLEAR }

    /** The last state each row was drawn in, so a change to done or failed gives one haptic. */
    private val lastState = HashMap<Long, UploadQueueModel.State>()
    private var lastBuzzMs = 0L

    override fun submitList(list: List<Entry>?) {
        val ids = list.orEmpty().mapNotNullTo(HashSet()) { (it as? Entry.FileRow)?.row?.id }
        lastState.keys.retainAll(ids)
        super.submitList(list)
    }

    /** Several files finishing together would buzz in a stack; one buzz per 400 ms is enough. */
    private fun buzz(view: View, block: (View) -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBuzzMs < BUZZ_GAP_MS) return
        lastBuzzMs = now
        block(view)
    }

    private fun uploadingCount() = currentList.count {
        it is Entry.FileRow && it.row.state == UploadQueueModel.State.UPLOADING
    }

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

            val pill = b.rowPill
            // Light ticks at 25/50/75% only when one file is uploading, so a busy queue does not chatter.
            pill.onMilestone = { _ -> if (uploadingCount() == 1) buzz(pill) { Haptics.select(it) } }
            pill.bind(
                r.id,
                when (r.state) {
                    UploadQueueModel.State.UPLOADING ->
                        if (r.percent >= 0) LiquidPillView.Mode.PROGRESS else LiquidPillView.Mode.INDETERMINATE
                    UploadQueueModel.State.PREPARING, UploadQueueModel.State.STARTING -> LiquidPillView.Mode.INDETERMINATE
                    UploadQueueModel.State.WAITING -> LiquidPillView.Mode.EMPTY
                    UploadQueueModel.State.DONE -> LiquidPillView.Mode.DONE
                    UploadQueueModel.State.FAILED -> LiquidPillView.Mode.FAILED
                },
                r.percent,
            )
            val before = lastState.put(r.id, r.state)
            val wasActive = before == UploadQueueModel.State.UPLOADING ||
                before == UploadQueueModel.State.PREPARING || before == UploadQueueModel.State.STARTING
            if (wasActive && r.state == UploadQueueModel.State.DONE) buzz(pill) { Haptics.success(it) }
            if (wasActive && r.state == UploadQueueModel.State.FAILED) buzz(pill) { Haptics.error(it) }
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
        const val BUZZ_GAP_MS = 400L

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
