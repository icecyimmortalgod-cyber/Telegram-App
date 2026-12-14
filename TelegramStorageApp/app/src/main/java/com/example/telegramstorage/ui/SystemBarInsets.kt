package com.example.telegramstorage.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Applies system bar (status bar / navigation bar) and display cutout safe-area insets as padding
 * to [view] without clobbering its original XML padding on repeated inset passes.
 */
fun applySystemBarInsets(
    view: View,
    applyTop: Boolean = true,
    applyBottom: Boolean = true,
) {
    val initialLeft = view.paddingLeft
    val initialTop = view.paddingTop
    val initialRight = view.paddingRight
    val initialBottom = view.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        v.updatePadding(
            left = initialLeft + bars.left,
            top = initialTop + if (applyTop) bars.top else 0,
            right = initialRight + bars.right,
            bottom = initialBottom + if (applyBottom) bars.bottom else 0,
        )
        insets
    }
    ViewCompat.requestApplyInsets(view)
}

/** Convenience receiver extension delegating to [applySystemBarInsets]. */
fun View.applySystemBarPadding(
    applyTop: Boolean = true,
    applyBottom: Boolean = true,
) = applySystemBarInsets(this, applyTop, applyBottom)
