package com.example.telegramstorage.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.widget.Toast
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.haptics.Haptics
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "Undo" snackbars instead of "Are you sure?" dialogs. The action happens at once; the snackbar is the way back.
 * Only for things that really can be undone (moving to the 30-day trash). Permanent deletes keep their dialog.
 */
object Undo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private class Pending(val message: String, val onUndo: suspend () -> Unit)

    private var pending: Pending? = null

    /** Shows the snackbar on [activity] now. */
    fun show(activity: Activity, message: String, onUndo: suspend () -> Unit) {
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        try {
            Snackbar.make(root, message, Snackbar.LENGTH_LONG)
                .setAnchorView(activity.findViewById<View>(R.id.bottomBar))
                .setAction(R.string.undo_action) {
                    Haptics.success(root)
                    scope.launch { onUndo() }
                }
                .show()
        } catch (_: IllegalArgumentException) {
            // A screen without a Material theme cannot draw a snackbar; a toast still tells the person.
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    /** For a screen that is closing (file detail): the snackbar appears on the screen that comes to the front next. */
    fun showNext(message: String, onUndo: suspend () -> Unit) {
        pending = Pending(message, onUndo)
    }

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val p = pending ?: return
                if (activity.isFinishing) return
                pending = null
                show(activity, p.message, p.onUndo)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
