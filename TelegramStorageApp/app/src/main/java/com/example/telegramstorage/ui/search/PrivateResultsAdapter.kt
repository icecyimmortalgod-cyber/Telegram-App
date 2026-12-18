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
import com.example.telegramstorage.search.PrivateHit
import java.util.concurrent.Executors

class PrivateResultsAdapter(
    private val onTap: (PrivateHit) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var hits: List<PrivateHit> = emptyList()
    private var matched: Set<String> = emptySet()

    fun submit(newHits: List<PrivateHit>, matchedCodes: Set<String>) {
        hits = newHits
        matched = matchedCodes
        notifyDataSetChanged()
    }

    override fun getItemCount() = if (hits.isEmpty()) 0 else hits.size + 1

    override fun getItemViewType(position: Int) = if (position == 0) TYPE_HEADER else TYPE_ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        return if (viewType == TYPE_HEADER) {
            val tv = TextView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 4))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setText(R.string.private_results_header)
            }
            object : RecyclerView.ViewHolder(tv) {}
        } else {
            RowHolder(buildRow(ctx))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is RowHolder) return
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
        val IO = Executors.newSingleThreadExecutor()

        fun dp(ctx: android.content.Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    }
}
