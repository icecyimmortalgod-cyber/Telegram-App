package com.example.telegramstorage.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.ui.LiquidBackground
import kotlin.math.roundToInt

/** Colour of a file type in the liquid glass design. */
fun FileCategory.designColor(context: Context): Int = context.getColor(
    when (this) {
        FileCategory.IMAGES -> R.color.v2_tile_images_icon
        FileCategory.VIDEOS -> R.color.v2_tile_videos_icon
        FileCategory.PDFS -> R.color.v2_tile_pdfs_icon
        FileCategory.DOCUMENTS -> R.color.v2_tile_docs_icon
        FileCategory.OTHER -> R.color.v2_tile_other_icon
    }
)

/** The dotted storage tape (36 columns of 3 dots, filled column by column) with its legend under it. */
class StorageTapeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var segments: List<Pair<FileCategory, Long>> = emptyList()
    private var labels: List<String> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.v2_secondary)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
    }
    private val density = resources.displayMetrics.density

    fun show(data: List<Pair<FileCategory, Long>>, names: List<String>) {
        segments = data
        labels = names
        requestLayout()
        invalidate()
    }

    private fun dot(width: Int) = ((width - GAP * density * (COLUMNS - 1)) / COLUMNS).coerceAtLeast(1f)
    private fun tapeHeight(width: Int) = dot(width) * ROWS + GAP * density * (ROWS - 1)
    private fun lineHeight() = maxOf(24 * density, text.textSize * 1.6f)

    /** Where each legend entry starts, wrapping to the next line when it does not fit. */
    private fun legend(width: Int): List<Pair<Float, Int>> {
        var x = 0f
        var row = 0
        return labels.map { label ->
            val w = 14 * density + text.measureText(label)
            if (x > 0f && x + w > width) {
                x = 0f
                row++
            }
            val at = x to row
            x += w + 16 * density
            at
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val rows = legend(width).lastOrNull()?.second?.plus(1) ?: 0
        setMeasuredDimension(width, (tapeHeight(width) + 16 * density + rows * lineHeight()).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val d = dot(width)
        val step = d + GAP * density
        val owners = dotOwners(segments.map { it.second }, COLUMNS * ROWS)
        owners.forEachIndexed { n, owner ->
            paint.color = if (owner < 0) EMPTY else segments[owner].first.designColor(context)
            canvas.drawCircle(n / ROWS * step + d / 2, n % ROWS * step + d / 2, d / 2, paint)
        }
        val top = tapeHeight(width) + 16 * density
        legend(width).forEachIndexed { i, (x, row) ->
            val middle = top + row * lineHeight() + lineHeight() / 2
            paint.color = segments[i].first.designColor(context)
            canvas.drawCircle(x + 4 * density, middle, 4 * density, paint)
            canvas.drawText(labels[i], x + 14 * density, middle - (text.ascent() + text.descent()) / 2, text)
        }
    }

    companion object {
        private const val COLUMNS = 36
        private const val ROWS = 3
        private const val GAP = 3f
        private const val EMPTY = 0x1FFFFFFF

        /** For each of [count] dots, the index of the size that owns it; -1 when nothing is stored. */
        fun dotOwners(sizes: List<Long>, count: Int): List<Int> {
            val total = sizes.sum().toDouble()
            if (total <= 0.0) return List(count) { -1 }
            return List(count) { n ->
                val position = (n + 0.5) / count * total
                var sum = 0L
                sizes.indexOfFirst { sum += it; position < sum }
            }
        }
    }
}

/** The hatched progress bar with a gradient fill and the percentage in a white pill. */
class HatchBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val rect = RectF()
    private val clip = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (32 * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        clip.reset()
        clip.addRoundRect(rect, h / 2, h / 2, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        paint.shader = null
        paint.color = 0x12FFFFFF
        canvas.drawRect(rect, paint)
        paint.color = 0x3DFFFFFF
        paint.strokeWidth = 2 * density
        var x = 0f
        while (x < w + h) {
            canvas.drawLine(x, 0f, x - h, h, paint)
            x += 11 * density
        }
        canvas.restore()

        val colors = LiquidBackground.colors(context)
        val end = maxOf(w * fraction, 56 * density).coerceAtMost(w)
        rect.set(0f, 0f, end, h)
        paint.color = -1
        paint.shader = LinearGradient(0f, 0f, end, 0f, intArrayOf(colors[2], colors[3], colors[4]),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)

        val label = "${(fraction * 100).roundToInt()}%"
        val pill = text.measureText(label) + 16 * density
        rect.set(end - pill - 4 * density, 4 * density, end - 4 * density, h - 4 * density)
        paint.shader = null
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        text.color = context.getColor(R.color.v2_bg)
        canvas.drawText(label, rect.centerX(), rect.centerY() - (text.ascent() + text.descent()) / 2, text)
    }
}

/** The ring split by file type, one arc per type with a small gap between them. */
class StorageDonutView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var segments: List<Pair<FileCategory, Long>> = emptyList()
    private val oval = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 20 * resources.displayMetrics.density
    }

    fun show(data: List<Pair<FileCategory, Long>>) {
        segments = data.filter { it.second > 0L }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = paint.strokeWidth / 2 + 1
        oval.set(inset, inset, width - inset, height - inset)
        val total = segments.sumOf { it.second }.toDouble()
        if (total <= 0.0) {
            paint.color = 0x1FFFFFFF
            canvas.drawOval(oval, paint)
            return
        }
        var start = -90f
        segments.forEach { (category, bytes) ->
            val sweep = (bytes / total * 360).toFloat()
            paint.color = category.designColor(context)
            val gap = if (segments.size > 1) 2f else 0f
            canvas.drawArc(oval, start, (sweep - gap).coerceAtLeast(1f), false, paint)
            start += sweep
        }
    }
}
