package com.example.telegramstorage.ui.haptics

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * The one place that decides which vibration means what, so the whole app feels the same.
 *
 * Everything goes through [View.performHapticFeedback], so the system "touch feedback" setting and the view's own
 * hapticFeedbackEnabled flag are respected (no VIBRATE permission is needed) and every call is a no-op when the user
 * has haptics off. Newer phones get the richer constants (API 30 gestures/confirm/reject, API 34 toggles/ticks);
 * older ones fall back to the closest classic one.
 *
 * Plain taps never need a call here: [HapticTouchHost] adds [tap] / [toggle] to every real click automatically.
 * Call these for the moments a click does not cover: gestures, thresholds, results and warnings.
 */
object Haptics {
    private val main = Handler(Looper.getMainLooper())

    /** A plain tap on a button, row, chip or icon: the lightest tick. */
    fun tap(v: View?) = go(v, HapticFeedbackConstants.CONTEXT_CLICK)

    /** Moving between discrete choices: a tab, a page, a picker row, a selection added or removed. */
    fun select(v: View?) = go(
        v,
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK,
    )

    /** A switch, checkbox or chip flipped: a firm press for ON, a softer release for OFF. */
    fun toggle(v: View?, on: Boolean) = go(
        v,
        when {
            Build.VERSION.SDK_INT >= 34 -> if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
            Build.VERSION.SDK_INT >= 27 -> if (on) HapticFeedbackConstants.VIRTUAL_KEY else HapticFeedbackConstants.VIRTUAL_KEY_RELEASE
            else -> HapticFeedbackConstants.VIRTUAL_KEY
        },
    )

    /** A long press that starts something (multi-select, drag). The system's own long-press buzz. */
    fun longPress(v: View?) = go(v, HapticFeedbackConstants.LONG_PRESS)

    /** A drag or swipe begins. */
    fun gestureStart(v: View?) = go(
        v,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.LONG_PRESS,
    )

    /** A sheet settles, pull-to-refresh triggers, or a drag crosses a threshold. */
    fun snap(v: View?) = go(
        v,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CLOCK_TICK,
    )

    /** An action worked: saved, restored, uploaded, unlocked. */
    fun success(v: View?) = go(
        v,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP,
    )

    /** An action was refused or failed: wrong passphrase, invalid input, failed upload. */
    fun error(v: View?) {
        if (Build.VERSION.SDK_INT >= 30) {
            go(v, HapticFeedbackConstants.REJECT)
        } else {
            go(v, HapticFeedbackConstants.LONG_PRESS)
            main.postDelayed({ go(v, HapticFeedbackConstants.LONG_PRESS) }, ERROR_GAP_MS)
        }
    }

    /** A heads-up that something is being removed (move to trash). */
    fun warning(v: View?) = go(v, HapticFeedbackConstants.LONG_PRESS)

    private fun go(v: View?, constant: Int) {
        if (v != null && v.isAttachedToWindow) v.performHapticFeedback(constant)
    }

    private const val ERROR_GAP_MS = 90L
}
