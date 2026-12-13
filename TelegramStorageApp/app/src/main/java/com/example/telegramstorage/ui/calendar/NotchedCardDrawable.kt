package com.example.telegramstorage.ui.calendar

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/** A calendar row as the design draws it: two sheets peeking out behind a tinted glass card with a notched top. */
class NotchedCardDrawable(private val tint: Int, private val density: Float) : Drawable() {
    private val face = Path()
    private val sheet = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var shade: Shader? = null

    private fun dp(value: Float) = value * density

    override fun onBoundsChange(bounds: Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val top = dp(14f)
        val low = top + dp(22f)
        val r = dp(20f)
        face.reset()
        face.moveTo(0f, top + r)
        face.quadTo(0f, top, r, top)
        face.lineTo(w * 0.46f, top)
        face.cubicTo(w * 0.54f, top, w * 0.54f, low, w * 0.62f, low)
        face.lineTo(w - r, low)
        face.quadTo(w, low, w, low + r)
        face.lineTo(w, h - r)
        face.quadTo(w, h, w - r, h)
        face.lineTo(r, h)
        face.quadTo(0f, h, 0f, h - r)
        face.close()
        shade = LinearGradient(0f, top, 0f, h, intArrayOf(0x26FFFFFF, 0x08FFFFFF, 0x420B1613), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        drawSheet(canvas, w - dp(146f), dp(6f), -6f)
        drawSheet(canvas, w - dp(104f), dp(10f), 5f)
        fill.shader = null
        // Mostly opaque, so the white text stays readable where a sheet sits behind the card.
        fill.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(0xFF0B1613.toInt(), tint, 0.26f), 0xE0)
        canvas.drawPath(face, fill)
        fill.color = -1
        fill.shader = shade
        canvas.drawPath(face, fill)
        fill.shader = null
        line.strokeWidth = dp(1f)
        line.color = 0x52FFFFFF
        canvas.drawPath(face, line)
    }

    private fun drawSheet(canvas: Canvas, x: Float, y: Float, degrees: Float) {
        canvas.save()
        sheet.set(x, y, x + dp(88f), y + dp(70f))
        canvas.rotate(degrees, sheet.centerX(), sheet.centerY())
        fill.shader = null
        fill.color = 0xFFEEF2F0.toInt()
        canvas.drawRoundRect(sheet, dp(10f), dp(10f), fill)
        line.strokeWidth = dp(5f)
        line.color = 0x2E0B1613
        for (row in 0..2) {
            val at = y + dp(14f + row * 12f)
            canvas.drawLine(x + dp(12f), at, x + dp(70f), at, line)
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
