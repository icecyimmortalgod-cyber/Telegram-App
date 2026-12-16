package com.example.telegramstorage.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * A loading placeholder shaped like the grid it stands in for (3 columns of rounded tiles) with a soft shimmer
 * sweeping across, instead of a spinner. It only animates while it is on screen, and it stands still when the
 * system "animator duration scale" is off.
 */
open class SkeletonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    protected val density = resources.displayMetrics.density
    private val gap = 8f * density
    private val radius = 14f * density
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1F8A8A8A }
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tiles = Path()
    private val shaderMatrix = Matrix()
    private var shader: LinearGradient? = null
    private var phase = 0f
    private var animator: ValueAnimator? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        tiles.reset()
        buildShapes(tiles, w, h)
        val g = LinearGradient(
            0f, 0f, w * SHIMMER_WIDTH, 0f,
            intArrayOf(0x00FFFFFF, 0x40FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        shader = g
        shimmerPaint.shader = g
    }

    /** Adds the placeholder shapes to [path]; the default is the 3-column tile grid. */
    protected open fun buildShapes(path: Path, w: Int, h: Int) {
        val inner = (w - paddingLeft - paddingRight).toFloat()
        val side = (inner - gap * (COLUMNS - 1)) / COLUMNS
        if (side <= 0f) return
        var top = paddingTop.toFloat()
        while (top < h - paddingBottom) {
            for (c in 0 until COLUMNS) {
                val left = paddingLeft + c * (side + gap)
                path.addRoundRect(left, top, left + side, top + side, radius, radius, Path.Direction.CW)
            }
            top += side + gap
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(tiles, basePaint)
        val w = width.toFloat()
        shaderMatrix.setTranslate(-w * SHIMMER_WIDTH + phase * w * (1f + SHIMMER_WIDTH), 0f)
        shader?.setLocalMatrix(shaderMatrix)
        canvas.drawPath(tiles, shimmerPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimation()
    }

    private fun updateAnimation() {
        if (isAttachedToWindow && isShown) startAnimation() else stopAnimation()
    }

    private fun startAnimation() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    private companion object {
        const val COLUMNS = 3
        const val SHIMMER_WIDTH = 0.6f
        const val SWEEP_MS = 1300L
    }
}
