package com.example.telegramstorage.ui.main

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.example.telegramstorage.R

/**
 * The one place that gives a view the "glass" look: translucent white gradient, 1dp light edge and a rounded
 * corner of [radiusDp]. [insetHorizontalDp]/[insetVerticalDp] shrink the drawn glass inside a larger
 * touch area (for 36dp buttons that need a 48dp hit target). No blur yet; that comes later.
 */
object Glass {
    fun apply(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) {
        val d = view.resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(0x2EFFFFFF, 0x0DFFFFFF)
            setStroke(d.toInt().coerceAtLeast(1), view.context.getColor(R.color.glass_edge))
        }
        val bg: Drawable = if (insetHorizontalDp > 0f || insetVerticalDp > 0f) {
            InsetDrawable(shape, (insetHorizontalDp * d).toInt(), (insetVerticalDp * d).toInt(),
                (insetHorizontalDp * d).toInt(), (insetVerticalDp * d).toInt())
        } else shape
        view.background = bg
    }

    /** A solid rounded background in [colorRes] (the info and failure banners). */
    fun solid(view: View, colorRes: Int, radiusDp: Float) {
        val d = view.resources.displayMetrics.density
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            setColor(view.context.getColor(colorRes))
        }
    }
}
