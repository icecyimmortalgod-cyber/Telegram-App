package com.example.telegramstorage.ui.main

import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.widget.SmoothRectDrawable

/**
 * The one place that gives a view its card surface. [apply] is the glass look (a translucent white fill with a
 * light edge, drawn over the window's colour pools); [solid card] is for dense lists where text contrast matters
 * (use [card]); [private] is the lilac glass for Private and Vault. Corners are smooth and never above 20dp.
 * [insetHorizontalDp]/[insetVerticalDp] shrink the drawn card inside a larger touch area
 * (for 36dp buttons that need a 48dp hit target).
 */
object Glass {
    fun apply(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) =
        surface(view, radiusDp, R.color.v2_glass_fill, R.color.v2_glass_edge, insetHorizontalDp, insetVerticalDp)

    /** Solid card for dense lists (file rows, settings rows) where text contrast matters more than glass. */
    fun card(view: View, radiusDp: Float, insetHorizontalDp: Float = 0f, insetVerticalDp: Float = 0f) =
        surface(view, radiusDp, R.color.v2_card, R.color.v2_sunken, insetHorizontalDp, insetVerticalDp)

    /** Lilac glass: Private and Vault only. */
    fun privateGlass(view: View, radiusDp: Float) =
        surface(view, radiusDp, R.color.v2_glass_private_fill, R.color.v2_glass_private_edge, 0f, 0f)

    private fun surface(
        view: View, radiusDp: Float, fillRes: Int, edgeRes: Int,
        insetHorizontalDp: Float, insetVerticalDp: Float,
    ) {
        val d = view.resources.displayMetrics.density
        val shape = SmoothRectDrawable(
            radiusPx = radiusDp.coerceAtMost(20f) * d,
            fillColor = view.context.getColor(fillRes),
            strokeColor = view.context.getColor(edgeRes),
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
