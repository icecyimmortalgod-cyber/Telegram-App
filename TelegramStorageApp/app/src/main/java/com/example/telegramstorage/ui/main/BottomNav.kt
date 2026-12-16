package com.example.telegramstorage.ui.main

import android.app.Activity
import android.content.Intent
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.example.telegramstorage.R
import com.example.telegramstorage.databinding.BarV2Binding
import com.example.telegramstorage.ui.calendar.CalendarActivity
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.ui.storage.StorageActivity

/** The four screens of the bottom bar. */
enum class Tab { HOME, FILES, STORAGE, SETTINGS }

/**
 * Wires the bottom bar. Each tab is created once and then kept: switching only brings it to the front, so
 * nothing is rebuilt and scroll positions stay. Back on another tab goes Home; back on Home leaves the app.
 * Call [selectTab] from onResume so the circle is right after coming back.
 */
fun ComponentActivity.setupBottomNav(bar: BarV2Binding, current: Tab, onReselect: () -> Unit = {}) {
    fun go(tab: Tab) = if (tab == current) onReselect() else openTab(tab)
    bar.navHome.setOnClickListener { go(Tab.HOME) }
    bar.navFiles.setOnClickListener { go(Tab.FILES) }
    bar.navStorage.setOnClickListener { go(Tab.STORAGE) }
    bar.navAccount.setOnClickListener { go(Tab.SETTINGS) }
    // Android 14+: the screen follows the back swipe, then springs back if the swipe is cancelled.
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        private val page: View get() = findViewById(android.R.id.content)

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val scale = 1f - 0.08f * backEvent.progress
            page.scaleX = scale
            page.scaleY = scale
        }

        override fun handleOnBackCancelled() = settle()

        override fun handleOnBackPressed() {
            if (current == Tab.HOME) {
                page.scaleX = 1f
                page.scaleY = 1f
                moveTaskToBack(true)
            } else {
                openTab(Tab.HOME)
                settle() // this screen is kept, so it must not stay shrunk
            }
        }

        private fun settle() = page.animate().scaleX(1f).scaleY(1f).setDuration(200L).start()
    })
}

/** Cross-fades to [tab], reusing its screen if it is already open. */
fun Activity.openTab(tab: Tab) {
    val screen = when (tab) {
        Tab.HOME -> MainActivity::class.java
        Tab.FILES -> CalendarActivity::class.java
        Tab.STORAGE -> StorageActivity::class.java
        Tab.SETTINGS -> SettingsActivity::class.java
    }
    startActivity(Intent(this, screen).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    fade()
}

/** Opens Home with the upload sheet. */
fun Activity.openUploadOnHome() {
    startActivity(MainActivity.intent(this, openUpload = true))
    fade()
}

fun selectTab(bar: BarV2Binding, tab: Tab) {
    bar.root.select(
        when (tab) {
            Tab.HOME -> bar.navHome
            Tab.FILES -> bar.navFiles
            Tab.STORAGE -> bar.navStorage
            Tab.SETTINGS -> bar.navAccount
        },
    )
}

/** For Storage and Settings, which have no upload button of their own: it opens Home with the upload sheet. */
fun Activity.showNavUpload(bar: BarV2Binding) {
    bar.navUpload.visibility = View.VISIBLE
    bar.navUpload.setOnClickListener { openUploadOnHome() }
}

/** The new screen fades in over the old one, which stays fully drawn underneath, so nothing blinks. */
@Suppress("DEPRECATION")
private fun Activity.fade() = overridePendingTransition(R.anim.tab_fade_in, R.anim.tab_hold)
