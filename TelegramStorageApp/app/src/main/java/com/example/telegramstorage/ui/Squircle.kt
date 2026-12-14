package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import kotlin.math.min

/**
 * Smooth continuous superellipse corner geometry and lightweight shimmer skeleton drawables.
 */
object Squircle {

    /**
     * Builds a G2-continuous rounded rectangle path (smooth corner transition using cubic Bézier
     * curvature instead of abrupt circular arc tangents).
     */
    fun continuousRoundedRect(bounds: RectF, radiusPx: Float, out: Path = Path()): Path {
        out.reset()
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0f || h <= 0f) return out

        val r = min(radiusPx, min(w, h) * 0.5f)
        if (r <= 0.5f) {
            out.addRect(bounds, Path.Direction.CW)
            return out
        }

        // Smoothness factor pulls curve start slightly back along each edge for continuous curvature.
        val s = min(r * 1.28f, min(w, h) * 0.5f)
        val c = r * 0.4477f
        val left = bounds.left
        val top = bounds.top
        val right = bounds.right
        val bottom = bounds.bottom

        out.moveTo(left + s, top)
        out.lineTo(right - s, top)
        out.cubicTo(right - c, top, right, top + c, right, top + s)
        out.lineTo(right, bottom - s)
        out.cubicTo(right, bottom - c, right - c, bottom, right - s, bottom)
        out.lineTo(left + s, bottom)
        out.cubicTo(left + c, bottom, left, bottom - c, left, bottom - s)
        out.lineTo(left, top + s)
        out.cubicTo(left, top + c, left + c, top, left + s, top)
        out.close()
        return out
    }
}

/**
 * Animated shimmer skeleton placeholder drawable used in place of blank rows or spinning loaders.
 * Automatically starts/stops its sweep animator based on drawable visibility.
 */
class SkeletonDrawable(
    private val cornerRadiusPx: Float,
    private val baseColor: Int = 0x1AFFFFFF,
    private val highlightColor: Int = 0x38FFFFFF,
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val boundsF = RectF()
    private val shaderMatrix = Matrix()
    private var shader: LinearGradient? = null
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1150L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        boundsF.set(bounds)
        Squircle.continuousRoundedRect(boundsF, cornerRadiusPx, path)
        val w = bounds.width().coerceAtLeast(1).toFloat()
        shader = LinearGradient(
            -w, 0f, 0f, 0f,
            intArrayOf(baseColor, highlightColor, baseColor),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) {
            if (!animator.isRunning) animator.start()
        } else {
            animator.cancel()
        }
        return changed
    }

    override fun draw(canvas: Canvas) {
        val w = boundsF.width()
        if (w <= 0f || boundsF.height() <= 0f) return
        if (!animator.isRunning && isVisible) animator.start()
        val s = shader
        if (s != null) {
            shaderMatrix.setTranslate(phase * w * 2f, 0f)
            s.setLocalMatrix(shaderMatrix)
            paint.shader = s
        } else {
            paint.shader = null
            paint.color = baseColor
        }
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
