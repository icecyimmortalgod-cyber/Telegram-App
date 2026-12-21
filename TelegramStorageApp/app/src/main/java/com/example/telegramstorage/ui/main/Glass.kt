package com.example.telegramstorage.ui.main

import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.widget.SmoothRectDrawable

/**
 * The one place that gives a view its card surface: solid card colour, 1dp outline and a smooth corner
 * (never above 20dp, the card radius). Glass itself is only for the bottom bar and image overlays.
 * [insetHorizontalDp]/[insetVerticalDp] shrink the drawn card inside a larger touch area
 * (for 36dp buttons that need a 48dp hit target).
 */
object Glass {
    fun apply(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) {
        val d = view.resources.displayMetrics.density
        val shape = SmoothRectDrawable(
            radiusPx = radiusDp.coerceAtMost(20f) * d,
            fillColor = view.context.getColor(R.color.v2_card),
            strokeColor = view.context.getColor(R.color.v2_sunken),
            strokePx = d.toInt().coerceAtLeast(1).toFloat(),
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
