package com.example.telegramstorage.ui.onboarding

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.roundToInt

/** One page dot: a 8x4dp pill that grows to 28dp when selected, inside a 32dp tall touch target. */
class OnboardingDotView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OFF_COLOR }
    private val rect = RectF()
    private var pillWidth = 8f * density
    private var animator: ValueAnimator? = null

    fun setOn(on: Boolean, animate: Boolean) {
        paint.color = if (on) ON_COLOR else OFF_COLOR
        isSelected = on
        val target = (if (on) 28f else 8f) * density
        animator?.cancel()
        if (animate) {
            animator = ValueAnimator.ofFloat(pillWidth, target).apply {
                duration = 300
                interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f) // CSS "ease"
                addUpdateListener {
                    pillWidth = it.animatedValue as Float
                    requestLayout()
                    invalidate()
                }
                start()
            }
        } else {
            pillWidth = target
            requestLayout()
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            pillWidth.roundToInt() + paddingLeft + paddingRight,
            (32 * density).roundToInt(),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val h = 4 * density
        rect.set(paddingLeft.toFloat(), (height - h) / 2, paddingLeft + pillWidth, (height + h) / 2)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
    }

    private companion object {
        const val ON_COLOR = 0xFF8AB8F0.toInt()
        const val OFF_COLOR = 0xFF4A6B60.toInt()
    }
}
