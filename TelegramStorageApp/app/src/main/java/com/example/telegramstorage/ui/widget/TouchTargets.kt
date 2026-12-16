package com.example.telegramstorage.ui.widget

import android.graphics.Rect
import android.view.TouchDelegate
import android.view.View

/** Makes a small view easy to hit: touches up to [minDp] around it count, without changing how it looks. */
object TouchTargets {
    fun expand(view: View, minDp: Int = 48) {
        fun apply() {
            val parent = view.parent as? View ?: return
            val min = (minDp * view.resources.displayMetrics.density).toInt()
            val hit = Rect()
            view.getHitRect(hit)
            hit.inset(-((min - hit.width()).coerceAtLeast(0) / 2), -((min - hit.height()).coerceAtLeast(0) / 2))
            parent.touchDelegate = TouchDelegate(hit, view)
        }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        if (view.isLaidOut) apply()
    }
}
