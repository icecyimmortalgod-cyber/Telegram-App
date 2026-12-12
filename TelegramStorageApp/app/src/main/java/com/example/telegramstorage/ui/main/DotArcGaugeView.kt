package com.example.telegramstorage.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.telegramstorage.R

/**
 * The dotted arc on the storage card: [DOTS] rounded dashes laid along an open arc, the first
 * `fraction * DOTS` in the dust colour (dust) and the rest in white. Left to right, like a speedometer.
 * The view is drawn at 2:1 (width : height); it centres the arc in whatever size it gets.
 */
class DotArcGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = context.getColor(R.color.gauge_dot_on)
    }
    private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = context.getColor(R.color.gauge_dot_off)
    }
    private val box = RectF()

    /** 0f..1f: how much of the arc is dust-coloured. */
    var fraction: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (v != field) { field = v; invalidate() }
        }

    override fun onDraw(canvas: Canvas) {
        val dash = 9f * d            // stroke width of one dash (its thickness)
        on.strokeWidth = dash; off.strokeWidth = dash
        // The arc's circle: as wide as fits, leaving room for the dash thickness at both ends.
        val radius = minOf((width - dash) / 2f, (height - dash))
        if (radius <= 0f) return
        val cx = width / 2f
        val cy = radius + dash / 2f
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // Any dust at all shows at least one dust-coloured dash, so a small amount is still visible.
        val litCount = if (fraction > 0f) Math.round(fraction * DOTS).coerceAtLeast(1) else 0
        val step = SWEEP / (DOTS - 1)
        // Each dash covers a short piece of the arc; round caps add the rest of its length.
        val dashSweep = Math.toDegrees((3.0 * d / radius)).toFloat()
        for (i in 0 until DOTS) {
            val angle = START + i * step - dashSweep / 2f
            canvas.drawArc(box, angle, dashSweep, false, if (i < litCount) on else off)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).takeIf { MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED }
            ?: (112 * d).toInt()
        setMeasuredDimension(w, (w * 0.56f).toInt())
    }

    private companion object {
        const val DOTS = 11
        /** Android arc angles: 0 = right, 90 = down, so 180 = left and 270 = top. */
        const val START = 180f
        const val SWEEP = 180f
    }
}
