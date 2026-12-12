package com.example.telegramstorage.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.widget.RemoteViews
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.data.AppDatabase
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.ui.upload.UploadActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Lets the widget read the upload queue without Hilt injection into a BroadcastReceiver. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface BackupWidgetEntryPoint {
    fun database(): AppDatabase
}

/**
 * Home-screen widget: backup status at a glance ("All safe ✓", "12 waiting", "3 failed") plus a
 * quick upload button. It never shows file names, so it reveals nothing on a locked phone, and
 * opening the app from it still goes through the app lock.
 */
class BackupWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        BackupWidget.scope.launch {
            try {
                BackupWidget.render(context, manager, appWidgetIds)
            } finally {
                pending.finish()
            }
        }
    }
}

/** What the widget shows, decided from plain numbers so it can be unit tested. */
internal sealed class WidgetState {
    object AllSafe : WidgetState()
    data class Waiting(val count: Int) : WidgetState()
    data class Failed(val count: Int) : WidgetState()

    companion object {
        /** Failures matter most (they need the user), then work still in progress, then all good. */
        fun from(waiting: Int, failed: Int): WidgetState = when {
            failed > 0 -> Failed(failed)
            waiting > 0 -> Waiting(waiting)
            else -> AllSafe
        }
    }
}

object BackupWidget {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Redraws every placed widget. Cheap and safe to call after any upload-queue change. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val ids = runCatching {
            manager.getAppWidgetIds(ComponentName(app, BackupWidgetProvider::class.java))
        }.getOrNull() ?: return
        if (ids.isEmpty()) return
        scope.launch { runCatching { render(app, manager, ids) } }
    }

    internal suspend fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        val dao = EntryPointAccessors.fromApplication(app, BackupWidgetEntryPoint::class.java)
            .database().pendingUploadDao()
        val waiting = dao.countWithStatus(PendingUpload.STATUS_QUEUED) + dao.countWithStatus(PendingUpload.STATUS_UPLOADING)
        val failed = dao.countWithStatus(PendingUpload.STATUS_FAILED)
        val views = buildViews(app, WidgetState.from(waiting, failed))
        manager.updateAppWidget(ids, views)
    }

    private fun buildViews(context: Context, state: WidgetState): RemoteViews {
        val res = context.resources
        val views = RemoteViews(context.packageName, R.layout.widget_backup)
        val status = when (state) {
            WidgetState.AllSafe -> context.getString(R.string.widget_all_safe)
            is WidgetState.Waiting -> res.getQuantityString(R.plurals.widget_waiting, state.count, state.count)
            is WidgetState.Failed -> res.getQuantityString(R.plurals.widget_failed, state.count, state.count)
        }
        views.setTextViewText(R.id.widgetStatus, status)
        views.setTextViewText(R.id.widgetDetail, detailText(context, state))

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(R.id.widgetRoot, PendingIntent.getActivity(context, 0, launch, flags))
        }
        val upload = Intent(context, UploadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        views.setOnClickPendingIntent(R.id.widgetUpload, PendingIntent.getActivity(context, 1, upload, flags))
        return views
    }

    private fun detailText(context: Context, state: WidgetState): String {
        if (state is WidgetState.Failed) return context.getString(R.string.widget_tap_to_retry)
        if (!AutoBackup.isEnabled(context)) return context.getString(R.string.widget_backup_off)
        val last = AutoBackup.lastSuccessAt(context)
        if (last <= 0L) return context.getString(R.string.widget_backup_on)
        val ago = DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        return context.getString(R.string.widget_last_backup, ago)
    }
}
