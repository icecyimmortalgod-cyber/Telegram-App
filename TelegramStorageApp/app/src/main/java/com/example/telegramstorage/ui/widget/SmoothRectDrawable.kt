package com.example.telegramstorage.ui.widget

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * A rounded rectangle with continuous ("squircle") corners: the curve eases into the straight edge instead of
 * switching to a circular arc, so large corners look softer. A full pill (radius = half the height) stays a
 * true semicircle. The same path draws the fill and the edge and is the view's outline (shadow and clipping).
 */
class SmoothRectDrawable(
    private val radiusPx: Float,
    private val fillColor: Int,
    private val strokeColor: Int = 0,
    private val strokePx: Float = 0f,
    /** Optional top-left to bottom-right gradient that replaces [fillColor]. */
    private val gradient: IntArray? = null,
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fillColor }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = strokeColor
        strokeWidth = strokePx
    }
    private val path = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        build(bounds)
        gradient?.let {
            fillPaint.color = -0x1000000 // the shader supplies the colours; the paint must stay opaque
            fillPaint.shader = LinearGradient(
                bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
                it, null, Shader.TileMode.CLAMP,
            )
        }
    }

    private fun build(b: Rect) {
        path.reset()
        val inset = strokePx / 2f
        val l = b.left + inset
        val t = b.top + inset
        val r = b.right - inset
        val btm = b.bottom - inset
        val w = r - l
        val h = btm - t
        if (w <= 0f || h <= 0f) return
        val radius = min(radiusPx, min(w, h) / 2f)
        if (radius <= 0f) {
            path.addRect(l, t, r, btm, Path.Direction.CW)
            return
        }
        val pill = radius * 2f >= min(w, h) - 1f
        val e = if (pill) radius else min(radius * EXTENT, min(w, h) / 2f)
        val power = if (pill) 1f else 2f / N // 1 = circle; below 1 = squarer, eased corner
        // One corner as offsets from the corner's two edges, from the side edge to the top edge.
        val px = FloatArray(STEPS + 1)
        val py = FloatArray(STEPS + 1)
        for (i in 0..STEPS) {
            val a = (Math.PI / 2 * i / STEPS)
            px[i] = (e * (1.0 - cos(a).pow(power.toDouble()))).toFloat()
            py[i] = (e * (1.0 - sin(a).pow(power.toDouble()))).toFloat()
        }
        path.moveTo(l, t + py[0])
        for (i in 0..STEPS) path.lineTo(l + px[i], t + py[i]) // top left
        for (i in STEPS downTo 0) path.lineTo(r - px[i], t + py[i]) // top right
        for (i in 0..STEPS) path.lineTo(r - px[i], btm - py[i]) // bottom right
        for (i in STEPS downTo 0) path.lineTo(l + px[i], btm - py[i]) // bottom left
        path.close()
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, fillPaint)
        if (strokePx > 0f && strokeColor != 0) canvas.drawPath(path, strokePaint)
    }

    override fun getOutline(outline: Outline) {
        // The shape is convex, so it works as the shadow and clip outline on every API level.
        @Suppress("DEPRECATION")
        outline.setConvexPath(path)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val STEPS = 14
        const val N = 3f // corner "squareness"; 2 would be a plain circle
        const val EXTENT = 1.2f // how far along each edge the easing reaches, in radii
    }
}
