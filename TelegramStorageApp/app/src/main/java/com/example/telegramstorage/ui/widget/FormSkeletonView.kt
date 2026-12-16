package com.example.telegramstorage.ui.widget

import android.content.Context
import android.graphics.Path
import android.util.AttributeSet

/** Two input fields and a button as shimmering bars: the sign-in form's shape while it is still loading. */
class FormSkeletonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : SkeletonView(context, attrs, defStyleAttr) {

    override fun buildShapes(path: Path, w: Int, h: Int) {
        val left = paddingLeft.toFloat()
        val right = (w - paddingRight).toFloat()
        val bar = 60f * density
        val gap = 16f * density
        val radius = 16f * density
        var top = paddingTop.toFloat()
        repeat(2) {
            path.addRoundRect(left, top, right, top + bar, radius, radius, Path.Direction.CW)
            top += bar + gap
        }
        top += gap
        path.addRoundRect(left, top, right, top + bar, radius, radius, Path.Direction.CW)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (60f * 3 + 16f * 4) * density
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            h.toInt() + paddingTop + paddingBottom,
        )
    }
}
