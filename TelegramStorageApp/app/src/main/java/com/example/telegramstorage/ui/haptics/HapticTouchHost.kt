package com.example.telegramstorage.ui.haptics

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.Checkable
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import com.example.telegramstorage.R
import com.google.android.material.button.MaterialButton

/**
 * Gives every real click in the app a haptic, without touching each screen.
 *
 * Every Activity's content is wrapped in a small [FrameLayout] that, when a finger goes down, puts a tiny
 * accessibility delegate on the clickable views under the finger. Android reports TYPE_VIEW_CLICKED from
 * View.performClick() (after the click listener ran, and after a checkbox/switch changed state), and that report is
 * what triggers the haptic. So there are no guesses: it fires only when a click really happened, also for keyboard
 * and TalkBack clicks, and never for scrolls, drags or taps on dead space.
 *
 * - Checkable views (switch, checkbox, chip, checkable button) get [Haptics.toggle]; everything else [Haptics.tap].
 * - Views that already vibrate by themselves can opt out: set a tag with id R.id.haptics_handled on them or on a parent.
 * - A view that already has its own accessibility delegate (some Material widgets) is left alone.
 * - Dialogs and popup menus are separate windows and are not covered here.
 */
object HapticTouchHost {

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = wrap(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun wrap(activity: Activity) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (content.childCount == 0 || content.getChildAt(0) is HapticFrameLayout) return
        val host = HapticFrameLayout(activity)
        val kids = List(content.childCount) { content.getChildAt(it) }
        content.removeAllViews()
        kids.forEach { host.addView(it) } // each child keeps its own FrameLayout.LayoutParams
        content.addView(host, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Called by [ClickHaptics] when a click really happened on [v]. */
    internal fun clicked(v: View) {
        if (!v.isAttachedToWindow) return
        var p: View? = v
        while (p != null) {
            if (p.getTag(R.id.haptics_handled) != null) return
            p = p.parent as? View
        }
        val checkable = v is Checkable && (v !is MaterialButton || v.isCheckable)
        if (checkable) Haptics.toggle(v, (v as Checkable).isChecked) else Haptics.tap(v)
    }

    private class HapticFrameLayout(context: Context) : FrameLayout(context) {
        private val loc = IntArray(2)

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) arm(this, ev.rawX, ev.rawY)
            return super.dispatchTouchEvent(ev)
        }

        /** Puts the click-haptic delegate on every clickable view that contains the touch point. */
        private fun arm(v: View, x: Float, y: Float) {
            if (v.visibility != View.VISIBLE) return
            v.getLocationOnScreen(loc)
            val left = loc[0]
            val top = loc[1]
            if (x < left || x >= left + v.width || y < top || y >= top + v.height) return
            if (v.isClickable && v.isEnabled && v !is EditText && !ViewCompat.hasAccessibilityDelegate(v)) {
                ViewCompat.setAccessibilityDelegate(v, ClickHaptics)
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) arm(v.getChildAt(i), x, y)
        }
    }

    private object ClickHaptics : AccessibilityDelegateCompat() {
        override fun sendAccessibilityEvent(host: View, eventType: Int) {
            super.sendAccessibilityEvent(host, eventType)
            if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) clicked(host)
        }
    }
}
