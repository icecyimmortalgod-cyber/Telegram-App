package com.example.telegramstorage.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory

/** A stacked bar of the stored bytes, one colour per file type. Empty storage shows the bare track. */
class TypeBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val box = RectF()

    var bytes: Map<FileCategory, Long> = emptyMap()
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.reset()
        clip.addRoundRect(box, height / 2f, height / 2f, Path.Direction.CW)
        canvas.clipPath(clip)

        val parts = FileCategory.values().mapNotNull { c -> bytes[c]?.takeIf { it > 0L }?.let { c to it } }
        if (parts.isEmpty()) {
            canvas.drawColor(context.getColor(R.color.pal_slate))
            return
        }
        val gap = 2f * d
        val total = parts.sumOf { it.second }.toFloat()
        val usable = width - gap * (parts.size - 1)
        var x = 0f
        for ((category, size) in parts) {
            val w = usable * (size / total)
            paint.color = context.getColor(colorOf(category))
            canvas.drawRect(x, 0f, x + w, height.toFloat(), paint)
            x += w + gap
        }
    }

    companion object {
        fun colorOf(category: FileCategory): Int = when (category) {
            FileCategory.IMAGES -> R.color.tile_images_icon
            FileCategory.VIDEOS -> R.color.tile_videos_icon
            FileCategory.PDFS -> R.color.tile_pdfs_icon
            FileCategory.DOCUMENTS -> R.color.tile_docs_icon
            FileCategory.OTHER -> R.color.tile_other_icon
        }
    }
}
