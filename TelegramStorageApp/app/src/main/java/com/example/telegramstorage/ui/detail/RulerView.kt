package com.example.telegramstorage.ui.detail

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.example.telegramstorage.R

/** A row of fine tick marks with a grey marker at [fraction] (0f..1f); a decorative scale under a stat. */
class RulerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d; strokeCap = Paint.Cap.ROUND }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND; color = context.getColor(R.color.ruler_marker)
    }

    /** Where the marker sits, 0f (left) .. 1f (right). */
    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    /** Colour of the fine ticks. */
    var tickColor: Int = context.getColor(R.color.detail_ruler)
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val gap = 5f * d
        val count = ((width - 2f * d) / gap).toInt().coerceAtLeast(2)
        val step = (width - 2f * d) / count
        val shortTop = height * 0.30f
        val shortBottom = height * 0.80f
        tick.color = tickColor
        for (i in 0..count) {
            val x = d + i * step
            canvas.drawLine(x, shortTop, x, shortBottom, tick)
        }
        val mx = d + fraction * (width - 2f * d)
        canvas.drawLine(mx, 0f, mx, height.toFloat(), marker)
    }
}
