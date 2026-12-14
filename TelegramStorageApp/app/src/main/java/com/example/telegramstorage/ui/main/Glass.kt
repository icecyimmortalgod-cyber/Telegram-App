package com.example.telegramstorage.ui.main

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
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.Squircle

/**
 * Gives views the glass card look using smooth continuous superellipse (squircle) corners,
 * translucent gradient fill, and a 1dp specular hairline edge.
 */
object Glass {
    fun apply(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) {
        val d = view.resources.displayMetrics.density
        val shape = ContinuousGlassDrawable(
            radiusPx = radiusDp * d,
            topColor = 0x2EFFFFFF,
            bottomColor = 0x0DFFFFFF,
            strokeColor = view.context.getColor(R.color.glass_edge),
            strokeWidthPx = d.coerceAtLeast(1f),
        )
        val bg: Drawable = if (insetHorizontalDp > 0f || insetVerticalDp > 0f) {
            InsetDrawable(
                shape,
                (insetHorizontalDp * d).toInt(),
                (insetVerticalDp * d).toInt(),
                (insetHorizontalDp * d).toInt(),
                (insetVerticalDp * d).toInt(),
            )
        } else shape
        view.background = bg
    }

    /** A solid continuous-corner background in [colorRes] (the info and failure banners). */
    fun solid(view: View, colorRes: Int, radiusDp: Float) {
        val d = view.resources.displayMetrics.density
        val color = view.context.getColor(colorRes)
        view.background = ContinuousGlassDrawable(
            radiusPx = radiusDp * d,
            topColor = color,
            bottomColor = color,
            strokeColor = 0,
            strokeWidthPx = 0f,
        )
    }
}

private class ContinuousGlassDrawable(
    private val radiusPx: Float,
    private val topColor: Int,
    private val bottomColor: Int,
    private val strokeColor: Int,
    private val strokeWidthPx: Float,
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        color = strokeColor
    }
    private val path = Path()
    private val strokePath = Path()
    private val rectF = RectF()
    private val strokeRectF = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rectF.set(bounds)
        Squircle.continuousRoundedRect(rectF, radiusPx, path)
        if (strokeWidthPx > 0f && strokeColor != 0) {
            strokeRectF.set(rectF)
            strokeRectF.inset(strokeWidthPx * 0.5f, strokeWidthPx * 0.5f)
            Squircle.continuousRoundedRect(strokeRectF, (radiusPx - strokeWidthPx * 0.5f).coerceAtLeast(0f), strokePath)
        }
        fillPaint.shader = if (topColor != bottomColor && bounds.height() > 0) {
            LinearGradient(
                bounds.left.toFloat(), bounds.top.toFloat(),
                bounds.right.toFloat(), bounds.bottom.toFloat(),
                topColor, bottomColor, Shader.TileMode.CLAMP,
            )
        } else {
            fillPaint.color = topColor
            null
        }
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, fillPaint)
        if (strokeWidthPx > 0f && strokeColor != 0) {
            canvas.drawPath(strokePath, strokePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
