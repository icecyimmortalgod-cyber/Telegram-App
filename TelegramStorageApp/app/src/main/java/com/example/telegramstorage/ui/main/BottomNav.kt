package com.example.telegramstorage.ui.main

import android.app.Activity
import android.content.Intent
import android.view.View
import com.example.telegramstorage.databinding.BarV2Binding
import com.example.telegramstorage.ui.calendar.CalendarActivity
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.ui.storage.StorageActivity

/** The four screens of the bottom bar. */
enum class Tab { HOME, FILES, STORAGE, SETTINGS }

/**
 * Wires the bottom bar. The tabs never pile up: the stack is Home, plus at most one other tab on top of it.
 * Call [selectTab] from onResume so the circle is right after coming back.
 */
fun Activity.setupBottomNav(bar: BarV2Binding, current: Tab, onReselect: () -> Unit = {}) {
    fun go(tab: Tab) {
        if (tab == current) return onReselect()
        val intent = when (tab) {
            Tab.HOME -> MainActivity.intent(this)
            Tab.FILES -> Intent(this, CalendarActivity::class.java)
            Tab.STORAGE -> Intent(this, StorageActivity::class.java)
            Tab.SETTINGS -> Intent(this, SettingsActivity::class.java)
        }.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        if (current != Tab.HOME) finish()
        noTransition()
    }
    bar.navHome.setOnClickListener { go(Tab.HOME) }
    bar.navFiles.setOnClickListener { go(Tab.FILES) }
    bar.navStorage.setOnClickListener { go(Tab.STORAGE) }
    bar.navAccount.setOnClickListener { go(Tab.SETTINGS) }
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
    bar.navUpload.setOnClickListener {
        startActivity(MainActivity.intent(this, openUpload = true))
        finish()
    }
}

/** Tabs swap in place, so the sliding circle is the only movement. */
@Suppress("DEPRECATION")
private fun Activity.noTransition() = overridePendingTransition(0, 0)
