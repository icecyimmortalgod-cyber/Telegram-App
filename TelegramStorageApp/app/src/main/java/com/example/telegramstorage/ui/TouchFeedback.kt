package com.example.telegramstorage.ui

import android.app.Activity
import android.graphics.PointF
import android.os.SystemClock
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import com.example.telegramstorage.ui.main.TimelineRailView
import com.example.telegramstorage.ui.main.UploadArc
import kotlin.math.hypot

/**
 * Press squash for every tappable view in an activity window. The haptic is not here: [com.example.telegramstorage.ui.haptics.HapticTouchHost]
 * fires it when a click really happens.
 * Dialogs and sheets have their own windows and are not covered.
 */
class TouchFeedback private constructor(
    private val window: Window,
    private val base: Window.Callback
) : Window.Callback by base {
    private val slop = ViewConfiguration.get(window.context).scaledTouchSlop
    private var target: View? = null
    private var downX = 0f
    private var downY = 0f
    private val squash = Runnable {
        target?.let {
            val to = if (it.width > it.rootView.width / 2) 0.98f else 0.94f
            it.animate().scaleX(to).scaleY(to).setDuration(90).start()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastDown = PointF(event.rawX, event.rawY)
                lastDownAt = event.eventTime
                target = find(window.decorView, event.x.toInt(), event.y.toInt())
                target?.postDelayed(squash, ViewConfiguration.getTapTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE ->
                if (hypot(event.x - downX, event.y - downY) > slop) release(false)
            MotionEvent.ACTION_UP -> release(
                SystemClock.uptimeMillis() - event.downTime < ViewConfiguration.getLongPressTimeout()
            )
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> release(false)
        }
        return base.dispatchTouchEvent(event)
    }

    private fun release(tapped: Boolean) {
        val view = target ?: return
        target = null
        view.removeCallbacks(squash)
        view.animate().scaleX(1f).scaleY(1f).setDuration(220)
            .setInterpolator(OvershootInterpolator(2f)).start()
    }

    private fun find(view: View, x: Int, y: Int): View? {
        val bounds = android.graphics.Rect()
        if (view.visibility != View.VISIBLE || !view.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) return null
        // These draw and vibrate for themselves.
        if (view is UploadArc || view is TimelineRailView) return null
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) find(view.getChildAt(i), x, y)?.let { return it }
        }
        return view.takeIf { it.isClickable && it.isEnabled && it !is EditText }
    }

    companion object {
        private var lastDown: PointF? = null
        private var lastDownAt = 0L

        /** Screen position of the latest finger-down, if recent; screens that grow out of a tap start there. */
        fun recentTouch(maxAgeMs: Long = 1000L): PointF? =
            lastDown?.takeIf { SystemClock.uptimeMillis() - lastDownAt <= maxAgeMs }

        fun install(activity: Activity) {
            val window = activity.window
            val current = window.callback ?: return
            if (current !is TouchFeedback) window.callback = TouchFeedback(window, current)
        }
    }
}
