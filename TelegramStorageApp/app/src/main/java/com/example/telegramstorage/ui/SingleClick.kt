package com.example.telegramstorage.ui

import android.os.SystemClock
import android.view.View
import com.example.telegramstorage.R

/**
 * Guards a button against a double tap. Put `if (SingleClick.isRepeat(it)) return@setOnClickListener` first in the
 * click listener: the second tap inside [windowMs] is ignored, so "Upload" or "Send code" never runs twice.
 */
object SingleClick {
    fun isRepeat(view: View, windowMs: Long = 700L): Boolean {
        val now = SystemClock.elapsedRealtime()
        val last = view.getTag(R.id.single_click_last) as? Long
        if (last != null && now - last < windowMs) return true
        view.setTag(R.id.single_click_last, now)
        return false
    }
}
