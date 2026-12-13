package com.example.telegramstorage.ui.calendar

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** The ring around a day number: a faint track, with an arc that grows with the number of file types that day. */
class DayRingDrawable(
    private val fraction: Float,
    private val track: Int,
    private val arc: Int,
    private val stroke: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
    }
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        oval.set(bounds)
        oval.inset(stroke + 1f, stroke + 1f)
        paint.color = track
        canvas.drawOval(oval, paint)
        if (fraction <= 0f) return
        paint.color = arc
        canvas.drawArc(oval, -90f, 360f * fraction, false, paint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
