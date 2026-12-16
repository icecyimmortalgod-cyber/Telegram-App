package com.example.telegramstorage.ui.main

import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.widget.SmoothRectDrawable

/**
 * The one place that gives a view the "glass" look: translucent white gradient, 1dp light edge and a smooth
 * corner of [radiusDp]. [insetHorizontalDp]/[insetVerticalDp] shrink the drawn glass inside a larger
 * touch area (for 36dp buttons that need a 48dp hit target). No blur yet; that comes later.
 */
object Glass {
    fun apply(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) {
        val d = view.resources.displayMetrics.density
        val shape = SmoothRectDrawable(
            radiusPx = radiusDp * d,
            fillColor = 0,
            strokeColor = view.context.getColor(R.color.glass_edge),
            strokePx = d.toInt().coerceAtLeast(1).toFloat(),
            gradient = intArrayOf(0x2EFFFFFF, 0x0DFFFFFF),
        )
        val bg: Drawable = if (insetHorizontalDp > 0f || insetVerticalDp > 0f) {
            InsetDrawable(shape, (insetHorizontalDp * d).toInt(), (insetVerticalDp * d).toInt(),
                (insetHorizontalDp * d).toInt(), (insetVerticalDp * d).toInt())
        } else shape
        view.background = bg
    }

    /** A solid smooth-cornered background in [colorRes] (the info and failure banners). */
    fun solid(view: View, colorRes: Int, radiusDp: Float) {
        val d = view.resources.displayMetrics.density
        view.background = SmoothRectDrawable(radiusPx = radiusDp * d, fillColor = view.context.getColor(colorRes))
    }
}
