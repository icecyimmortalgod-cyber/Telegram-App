package com.example.telegramstorage.ui.viewer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** An image that fits the view at first, then supports pinch zoom, drag and double-tap zoom. */
class ZoomImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    private val matrix0 = Matrix()
    private val values = FloatArray(9)
    private var fitScale = 1f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale() > fitScale * 1.05f) fitScale else fitScale * DOUBLE_TAP_ZOOM
                zoomBy(target / currentScale(), e.x, e.y)
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (scaleDetector.isInProgress) return false
                matrix0.postTranslate(-distanceX, -distanceY)
                apply()
                return true
            }
        },
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        fitScale = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        matrix0.reset()
        matrix0.postScale(fitScale, fitScale)
        apply()
    }

    private fun currentScale(): Float {
        matrix0.getValues(values)
        return values[Matrix.MSCALE_X]
    }

    private fun zoomBy(factor: Float, px: Float, py: Float) {
        val current = currentScale()
        if (current <= 0f) return
        val target = (current * factor).coerceIn(fitScale, fitScale * MAX_ZOOM)
        val f = target / current
        matrix0.postScale(f, f, px, py)
        apply()
    }

    /** Keeps the picture from being dragged off screen (centred while it is smaller than the view), then draws. */
    private fun apply() {
        val d = drawable
        if (d != null) {
            matrix0.getValues(values)
            val s = values[Matrix.MSCALE_X]
            val w = d.intrinsicWidth * s
            val h = d.intrinsicHeight * s
            val tx = values[Matrix.MTRANS_X]
            val ty = values[Matrix.MTRANS_Y]
            val fx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
            val fy = if (h <= height) (height - h) / 2f else ty.coerceIn(height - h, 0f)
            matrix0.postTranslate(fx - tx, fy - ty)
        }
        imageMatrix = matrix0
    }

    private companion object {
        const val MAX_ZOOM = 5f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
