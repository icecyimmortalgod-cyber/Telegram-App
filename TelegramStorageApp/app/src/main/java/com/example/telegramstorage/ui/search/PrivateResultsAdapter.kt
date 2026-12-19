package com.example.telegramstorage.ui.search

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.scan.LabelTaxonomy
import com.example.telegramstorage.search.PrivateDateRange
import com.example.telegramstorage.search.PrivateHit
import com.example.telegramstorage.search.PrivateKind
import java.util.concurrent.Executors

class PrivateResultsAdapter(
    private val onTap: (PrivateHit) -> Unit,
    private val onFilterChanged: (PrivateKind, PrivateDateRange) -> Unit = { _, _ -> },
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var kind = PrivateKind.ANY
    private var range = PrivateDateRange.ANY

    /** Highlights the chosen chips. Does not search; the screen does that from the same choice. */
    fun setFilter(newKind: PrivateKind, newRange: PrivateDateRange) {
        if (newKind == kind && newRange == range) return
        kind = newKind
        range = newRange
        notifyDataSetChanged()
    }

    private var hits: List<PrivateHit> = emptyList()
    private var matched: Set<String> = emptySet()

    fun submit(newHits: List<PrivateHit>, matchedCodes: Set<String>) {
        hits = newHits
        matched = matchedCodes
        notifyDataSetChanged()
    }

    // The header (with the filter chips) stays while a filter is on, so a filter that finds nothing can be undone.
    override fun getItemCount() =
        if (hits.isEmpty() && kind == PrivateKind.ANY && range == PrivateDateRange.ANY) 0 else hits.size + 1

    override fun getItemViewType(position: Int) = if (position == 0) TYPE_HEADER else TYPE_ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        return if (viewType == TYPE_HEADER) {
            val header = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 4))
                addView(
                    TextView(ctx).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setText(R.string.private_results_header)
                    },
                )
                addView(
                    HorizontalScrollView(ctx).apply {
                        isHorizontalScrollBarEnabled = false
                        setPadding(0, dp(ctx, 8), 0, dp(ctx, 4))
                        addView(LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; tag = CHIP_ROW })
                    },
                )
            }
            object : RecyclerView.ViewHolder(header) {}
        } else {
            RowHolder(buildRow(ctx))
        }
    }

    private fun bindHeader(view: View) {
        val ctx = view.context
        val row = view.findViewWithTag<LinearLayout>(CHIP_ROW) ?: return
        row.removeAllViews()
        fun chip(label: Int, selected: Boolean, onClick: () -> Unit) {
            row.addView(
                TextView(ctx).apply {
                    setText(label)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5))
                    setBackgroundResource(R.drawable.private_chip_bg)
                    alpha = if (selected) 1f else 0.55f
                    setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    isClickable = true
                    setOnClickListener { onClick() }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(ctx, 6) }
                },
            )
        }
        fun pickKind(k: PrivateKind) { kind = k; notifyDataSetChanged(); onFilterChanged(kind, range) }
        fun pickRange(r: PrivateDateRange) { range = r; notifyDataSetChanged(); onFilterChanged(kind, range) }
        chip(R.string.private_filter_any, kind == PrivateKind.ANY) { pickKind(PrivateKind.ANY) }
        chip(R.string.private_filter_videos, kind == PrivateKind.VIDEO) { pickKind(PrivateKind.VIDEO) }
        chip(R.string.private_filter_photos, kind == PrivateKind.IMAGE) { pickKind(PrivateKind.IMAGE) }
        chip(R.string.private_range_any, range == PrivateDateRange.ANY) { pickRange(PrivateDateRange.ANY) }
        chip(R.string.private_range_day, range == PrivateDateRange.DAY) { pickRange(PrivateDateRange.DAY) }
        chip(R.string.private_range_week, range == PrivateDateRange.WEEK) { pickRange(PrivateDateRange.WEEK) }
        chip(R.string.private_range_month, range == PrivateDateRange.MONTH) { pickRange(PrivateDateRange.MONTH) }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is RowHolder) {
            bindHeader(holder.itemView)
            return
        }
        val hit = hits[position - 1]
        val ctx = holder.itemView.context
        holder.bindThumb(hit.thumbPath)
        holder.date.text = DateUtils.getRelativeTimeSpanString(
            hit.indexedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
        )
        holder.chips.removeAllViews()
        val shown = hit.labels.filter { it in matched }.ifEmpty { hit.labels }
        for (code in shown) {
            holder.chips.addView(
                TextView(ctx).apply {
                    text = LabelTaxonomy.byCode(code)?.text ?: code
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4))
                    setBackgroundResource(R.drawable.private_chip_bg)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(ctx, 6) }
                },
            )
        }
        holder.itemView.setOnClickListener { onTap(hit) }
    }

    private fun buildRow(ctx: android.content.Context): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8))
            isClickable = true
            isFocusable = true
        }
        val thumb = ImageView(ctx).apply {
            id = R.id.private_row_thumb
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.drawable.private_thumb_placeholder)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 56), dp(ctx, 56)).apply { marginEnd = dp(ctx, 12) }
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val scroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(chips)
        val date = TextView(ctx).apply {
            id = R.id.private_row_date
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(ctx, 4), 0, 0)
        }
        column.addView(scroll)
        column.addView(date)
        row.addView(thumb)
        row.addView(column)
        return row
    }

    private class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.private_row_thumb)
        val date: TextView = view.findViewById(R.id.private_row_date)
        val chips: LinearLayout = ((view as LinearLayout).getChildAt(1) as LinearLayout).getChildAt(0).let { (it as HorizontalScrollView).getChildAt(0) as LinearLayout }
        private var token: Any? = null

        fun bindThumb(path: String?) {
            val mine = Any()
            token = mine
            thumb.setImageDrawable(null)
            if (path == null) return
            IO.execute {
                val bmp: Bitmap? = runCatching {
                    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 4 })
                }.getOrNull()
                thumb.post { if (token === mine && bmp != null) thumb.setImageBitmap(bmp) }
            }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ROW = 1
        const val CHIP_ROW = "private_filter_chips"
        val IO = Executors.newSingleThreadExecutor()

        fun dp(ctx: android.content.Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    }
}
