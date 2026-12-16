package com.example.telegramstorage.ui

import android.app.Dialog
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AlertDialog
import com.example.telegramstorage.R

private const val GROW_MS = 250L
private const val START_SCALE = 0.86f

/**
 * Shows the dialog growing out of the spot the finger just tapped, so it reads as coming from that button.
 * Without a recent tap (keyboard, shortcut, a dialog opened from another dialog) it shows with the normal
 * fade-and-scale from the theme. The pivot is kept inside the dialog's own window, because the window clips
 * anything drawn outside it, so a far-away tap makes it grow towards the nearest edge or corner.
 */
fun Dialog.showFromTap() {
    val touch = TouchFeedback.recentTouch()
    val window = window
    if (touch == null || window == null) {
        show()
        return
    }
    // Keep the theme's exit; the enter is done here with the tap as the pivot.
    window.setWindowAnimations(R.style.App_Dialog_AnimationExitOnly)
    show()
    val decor = window.decorView
    decor.alpha = 0f // hidden until the first layout, so there is no full-size flash
    decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            decor.viewTreeObserver.removeOnPreDrawListener(this)
            val at = IntArray(2).also { decor.getLocationOnScreen(it) }
            decor.pivotX = (touch.x - at[0]).coerceIn(0f, decor.width.toFloat())
            decor.pivotY = (touch.y - at[1]).coerceIn(0f, decor.height.toFloat())
            decor.scaleX = START_SCALE
            decor.scaleY = START_SCALE
            decor.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(GROW_MS)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
            return true
        }
    })
}

/** Builds the dialog and shows it with [showFromTap]. */
fun AlertDialog.Builder.showFromTap(): AlertDialog = create().also { it.showFromTap() }
