package com.example.telegramstorage.ui

import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Semantic haptic feedback taxonomy and press-anticipation physics for every interaction.
 * Respects system haptic preferences and provides API-safe fallbacks down to API 23.
 */
object Haptics {

    private val springSettle = PathInterpolator(0.22f, 1.12f, 0.36f, 1f)
    private val fastOut = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    /** Light navigation tap: tab reselect, filter chip, standard button press. */
    fun tap(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /** Crisp mechanical detent: dial ticks, timeline scrubbing, proximity snap, OTP digit entry. */
    fun tick(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Deliberate selection toggle: bottom bar tab switch, favourite star, switch toggle, menu pick. */
    fun select(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** Heavy press / hold reveal: thumb-drag upload arc open, context action mode. */
    fun longPress(view: View?) {
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Positive completion beat: vault unlock, upload queued, undo restore, settings saved. */
    fun confirm(view: View?) {
        if (view == null) return
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(constant)
    }

    /** Error / rejection beat: wrong passphrase, invalid OTP, throttled lockout. */
    fun reject(view: View?) {
        if (view == null) return
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }

    /** Gesture boundary / sheet dismiss threshold crossed or predictive back commit. */
    fun gestureStart(view: View?) {
        if (view == null) return
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.GESTURE_START
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(constant)
    }

    /** Gesture settled / completed. */
    fun gestureEnd(view: View?) {
        if (view == null) return
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.GESTURE_END
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(constant)
    }

    /**
     * Attaches interruptible anticipation press-scale ([downScale] on ACTION_DOWN, spring settle on release)
     * without swallowing normal click or accessibility listeners.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPressFeedback(view: View, downScale: Float = 0.96f, hapticOnRelease: Boolean = false) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(downScale)
                        .scaleY(downScale)
                        .setDuration(85L)
                        .setInterpolator(fastOut)
                        .start()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(springSettle)
                        .start()
                    if (hapticOnRelease) tap(v)
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(140L)
                        .setInterpolator(fastOut)
                        .start()
                }
            }
            false
        }
    }
}
