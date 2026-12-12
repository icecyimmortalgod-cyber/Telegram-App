package com.example.telegramstorage.ui.main

import android.content.Context

/** Where the upload button sits and which way its arc opens, so it suits the hand that holds the phone. */
enum class UploadHand {
    LEFT, CENTER, RIGHT;

    companion object {
        private const val PREFS = "ui_prefs"
        private const val KEY = "upload_hand"

        fun get(ctx: Context): UploadHand =
            runCatching { valueOf(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, RIGHT.name)!!) }
                .getOrDefault(RIGHT)

        fun set(ctx: Context, hand: UploadHand) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, hand.name).apply()
        }
    }
}
