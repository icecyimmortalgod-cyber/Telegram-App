package com.example.telegramstorage.release

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

object UploadPolicy {
    private const val PREFS = "smart_upload_policy"
    fun chargingOnly(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("charging_only", false)
    fun setChargingOnly(context: Context, value: Boolean) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("charging_only", value).apply() }

    private fun isPluggedIn(intent: Intent?): Boolean {
        if (intent == null) return false
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        if (plugged != 0) return true
        return intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING
    }

    fun isCharging(context: Context): Boolean {
        val intent = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return isPluggedIn(intent)
    }

    fun canUpload(context: Context): Boolean = !chargingOnly(context) || isCharging(context)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun chargingFlow(context: Context): Flow<Boolean> = callbackFlow {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(isPluggedIn(intent))
            }
        }
        val app = context.applicationContext
        val initial = if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(receiver, filter)
        }
        trySend(isPluggedIn(initial))
        awaitClose { runCatching { app.unregisterReceiver(receiver) } }
    }.distinctUntilChanged()
}
