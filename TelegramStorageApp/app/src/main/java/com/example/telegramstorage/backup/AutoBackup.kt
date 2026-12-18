package com.example.telegramstorage.backup

import android.Manifest
import android.app.NotificationChannel
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import android.content.ContentUris
import android.content.Context
import com.example.telegramstorage.widget.BackupWidget
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.telegramstorage.R
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.UploadPolicy
import com.example.telegramstorage.upload.UploadQueue
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Lets the background worker reach the app's singletons without hilt-work. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface BackupEntryPoint {
    fun repository(): TelegramRepository
    fun authService(): AuthService
    fun uploadQueue(): UploadQueue
}

/**
 * Automatic backup of NEW photos and videos.
 *
 * - Turning it on remembers the newest existing photo/video; only files added after that are uploaded.
 * - "Back up existing" ([startBackfill]) goes back to the oldest one and skips files already in Telegram.
 * - A content-URI trigger wakes the worker shortly after a new photo/video appears.
 * - A 15-minute periodic run is the safety net (also catches anything missed or that failed).
 */
object AutoBackup {
    private const val TAG = "AutoBackup"
    private const val PREFS = "auto_backup"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_IMAGE = "last_image_id"
    private const val KEY_LAST_VIDEO = "last_video_id"
    private const val KEY_FAIL_ID = "fail_id"
    private const val KEY_FAIL_COUNT = "fail_count"
    private const val KEY_BACKOFF_UNTIL = "backoff_until"
    private const val KEY_LAST_SUCCESS_AT = "last_success_at"
    private const val KEY_LAST_STATUS = "last_status"

    private const val KEY_BACKFILL_IMAGE = "backfill_image_id"
    private const val KEY_BACKFILL_VIDEO = "backfill_video_id"
    private const val KEY_NEEDS_SYNC = "needs_sync"
    private const val KEY_GENERATION = "generation"
    private const val KEY_BF_ACTIVE = "bf_active"
    private const val KEY_BF_TOTAL = "bf_total"
    private const val KEY_BF_DONE = "bf_done"
    private const val KEY_BF_ENQUEUED = "bf_enqueued_all"
    private const val KEY_LAST_FILE_AT = "last_file_at"
    private const val KEY_FAILED_COUNT = "failed_count"
    private const val KEY_NOTIFY = "notify_results"
    private const val RESULT_CHANNEL = "backup_results"
    private const val RESULT_NOTIFICATION_ID = 2003

    const val KEY_TRIGGER = "trigger"
    private const val PERIODIC_WORK = "auto_backup_periodic"
    private const val TRIGGER_WORK = "auto_backup_trigger"
    private const val MORE_WORK = "auto_backup_more"

    /** Queuing a file is cheap (the upload lanes do the real work), so a run can queue many at once. */
    private const val BATCH = 100
    private const val SETTLE_SECONDS = 10L
    private const val AUTH_WAIT_MS = 60_000L

    /** One backup run at a time, even if the periodic and trigger workers overlap. */
    private val lock = Mutex()

    /** Upload lanes finish files at the same time; their counters in the preferences must not overwrite each other. */
    private val prefsLock = Any()

    private class Source(val base: Uri, val category: FileCategory, val key: String, val backfillKey: String)

    private val sources = listOf(
        Source(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, FileCategory.IMAGES, KEY_LAST_IMAGE, KEY_BACKFILL_IMAGE),
        Source(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, FileCategory.VIDEOS, KEY_LAST_VIDEO, KEY_BACKFILL_VIDEO),
    )

    /** [uri] is what gets uploaded; [plainUri] is the same file without the "original bytes" request. */
    private class Item(val id: Long, val uri: Uri, val plainUri: Uri, val inPrivateFolder: Boolean = false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, false)

    /** Epoch millis of the last completed backup check, or 0 if none yet (P7-08). */
    fun lastSuccessAt(ctx: Context): Long = prefs(ctx).getLong(KEY_LAST_SUCCESS_AT, 0L)

    /** Short diagnostic status recorded on the last run (permission_revoked, waiting_network, ok). */
    fun lastStatus(ctx: Context): String? = prefs(ctx).getString(KEY_LAST_STATUS, null)

    internal fun recordStatus(ctx: Context, status: String) {
        prefs(ctx).edit().putString(KEY_LAST_STATUS, status).apply()
    }

    /**
     * Android 14+ lets the user pick "Select photos and videos", which grants only
     * READ_MEDIA_VISUAL_USER_SELECTED. It must be requested together with the two full-access
     * permissions, otherwise the system never offers the choice and a partial grant looks like a denial.
     */
    fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        Build.VERSION.SDK_INT >= 29 -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    /** Full access to all photos and videos. */
    fun hasFullAccess(ctx: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 33 ->
            granted(ctx, Manifest.permission.READ_MEDIA_IMAGES) && granted(ctx, Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Android 14+ "Select photos and videos": the app only sees what the user picked, not new photos. */
    fun hasPartialAccessOnly(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 && !hasFullAccess(ctx) &&
            granted(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    /** Enough access to run (full or partial). Use [hasPartialAccessOnly] to warn that coverage is incomplete. */
    fun hasPermission(ctx: Context): Boolean = hasFullAccess(ctx) || hasPartialAccessOnly(ctx)

    /**
     * Turn on: only files added from now on are backed up.
     * Refuses to enable if media permission is missing so the watermark can never be initialized to 0 (P7-07).
     */
    fun enable(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!hasPermission(app)) {
            Log.w(TAG, "Refusing to enable auto backup without media permission")
            return false
        }
        prefs(app).edit()
            .putBoolean(KEY_ENABLED, true)
            .putLong(KEY_LAST_IMAGE, maxId(app, MediaStore.Images.Media.EXTERNAL_CONTENT_URI))
            .putLong(KEY_LAST_VIDEO, maxId(app, MediaStore.Video.Media.EXTERNAL_CONTENT_URI))
            .remove(KEY_FAIL_ID)
            .remove(KEY_FAIL_COUNT)
            .remove(KEY_BACKOFF_UNTIL)
            .remove(KEY_BACKFILL_IMAGE)
            .remove(KEY_BACKFILL_VIDEO)
            .remove(KEY_NEEDS_SYNC)
            .remove(KEY_BF_ENQUEUED)
            .putBoolean(KEY_BF_ACTIVE, false)
            .putInt(KEY_GENERATION, prefs(app).getInt(KEY_GENERATION, 0) + 1)
            .putString(KEY_LAST_STATUS, "enabled")
            .apply()
        schedule(app)
        BackupWidget.refresh(app)
        return true
    }

    /**
     * Also back up the photos and videos already on the phone, oldest first. Turns auto backup on.
     * Needs access to all photos and videos. Returns false without it.
     */
    fun startBackfill(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!hasFullAccess(app) || !enable(app)) return false
        val p = prefs(app)
        val imageMark = p.getLong(KEY_LAST_IMAGE, 0L) // everything up to here already existed
        val videoMark = p.getLong(KEY_LAST_VIDEO, 0L)
        val total = countUpTo(app, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, imageMark) +
            countUpTo(app, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoMark)
        p.edit()
            .putLong(KEY_BACKFILL_IMAGE, imageMark)
            .putLong(KEY_BACKFILL_VIDEO, videoMark)
            .putLong(KEY_LAST_IMAGE, 0L)
            .putLong(KEY_LAST_VIDEO, 0L)
            .putBoolean(KEY_NEEDS_SYNC, true)
            .putBoolean(KEY_BF_ACTIVE, true)
            .putBoolean(KEY_BF_ENQUEUED, false)
            .putInt(KEY_BF_TOTAL, total)
            .putInt(KEY_BF_DONE, 0)
            .putInt(KEY_FAILED_COUNT, 0)
            .apply()
        scheduleFollowUp(app)
        return true
    }

    fun disable(ctx: Context) {
        val app = ctx.applicationContext
        prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
        val wm = WorkManager.getInstance(app)
        wm.cancelUniqueWork(PERIODIC_WORK)
        wm.cancelUniqueWork(TRIGGER_WORK)
        wm.cancelUniqueWork(MORE_WORK)
        // Files already queued for backup must not keep uploading after the user turned backup off.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                EntryPointAccessors.fromApplication(app, BackupEntryPoint::class.java).uploadQueue().cancelQueuedBackup()
            }
        }
        BackupWidget.refresh(app)
    }

    /** Wi-Fi only (UNMETERED) by default; any connection if the user turned that off. */
    private fun networkType(ctx: Context) =
        if (NetworkPolicy.isWifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED

    private fun networkConstraints(ctx: Context) = Constraints.Builder()
        .setRequiredNetworkType(networkType(ctx))
        .setRequiresCharging(UploadPolicy.chargingOnly(ctx))
        .build()

    /** Call after the Wi-Fi-only or charging-only setting changes so already-queued work uses the new rule. */
    fun onNetworkPolicyChanged(ctx: Context) {
        if (!isEnabled(ctx)) return
        val app = ctx.applicationContext
        val periodic = PeriodicWorkRequestBuilder<AutoBackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints(app))
            .build()
        WorkManager.getInstance(app)
            .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, periodic)
        scheduleTrigger(app, ExistingWorkPolicy.REPLACE)
    }

    /** Make sure the periodic run and the new-file trigger are scheduled (safe to call repeatedly). */
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        val periodic = PeriodicWorkRequestBuilder<AutoBackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints(ctx.applicationContext))
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, periodic)
        scheduleTrigger(ctx, ExistingWorkPolicy.KEEP)
    }

    /** One-shot work that fires when a photo/video is added (Android 7+). */
    fun scheduleTrigger(ctx: Context, policy: ExistingWorkPolicy) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType(ctx.applicationContext))
            .setRequiresCharging(UploadPolicy.chargingOnly(ctx.applicationContext))
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(15, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(60, TimeUnit.SECONDS)
            .build()
        val request = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_TRIGGER to true))
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(TRIGGER_WORK, policy, request)
    }

    /** Run again right away (more files were waiting than one batch handles). */
    fun scheduleFollowUp(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setConstraints(networkConstraints(ctx.applicationContext))
            .build()
        WorkManager.getInstance(ctx.applicationContext)
            .enqueueUniqueWork(MORE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * Upload everything new. Returns true if more files are waiting than one batch handles.
     * A file that fails is retried on later runs; after [BackupPolicy.MAX_ATTEMPTS] it is moved to the failed list
     * (visible in the app with a Retry button) so one bad file can never block the rest.
     * Flood-wait / "retry after" errors and Wi-Fi/connectivity loss are not the file's fault and never count.
     */
    suspend fun runOnce(ctx: Context): Boolean = lock.withLock {
        val deps = EntryPointAccessors.fromApplication(ctx.applicationContext, BackupEntryPoint::class.java)
        val auth = deps.authService()
        val repo = deps.repository()

        if (!NetworkPolicy.canUpload(ctx)) {
            recordStatus(ctx, "waiting_policy")
            return@withLock false
        }
        if (BackupPolicy.isBackedOff(System.currentTimeMillis(), prefs(ctx).getLong(KEY_BACKOFF_UNTIL, 0L))) {
            recordStatus(ctx, "rate_limited")
            return@withLock false
        }

        auth.start()
        val state = withTimeoutOrNull(AUTH_WAIT_MS) { auth.state.first { it !is AuthState.Initializing } }
        if (state !is AuthState.Ready) {
            recordStatus(ctx, "auth_unavailable")
            return@withLock false
        }

        val p = prefs(ctx)
        // Turning backup on again or starting a backfill moves the watermarks; a run that started before must not.
        val generation = p.getInt(KEY_GENERATION, 0)
        if (p.getBoolean(KEY_NEEDS_SYNC, false)) {
            // Learn what is already in Telegram (e.g. after a reinstall) before comparing files with it.
            try {
                sources.forEach { repo.refresh(it.category) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the library before backup (${e.javaClass.simpleName})")
                recordStatus(ctx, "waiting_network")
                return@withLock false
            }
            p.edit().putBoolean(KEY_NEEDS_SYNC, false).apply()
        }
        val requireOriginal = Build.VERSION.SDK_INT >= 29 && granted(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION)
        val queue = deps.uploadQueue()
        var more = false
        var failed = false
        for (src in sources) {
            val items = queryNew(ctx, src.base, p.getLong(src.key, 0L), BATCH, requireOriginal)
            if (items.size >= BATCH) more = true
            for (item in items) {
                if (!isEnabled(ctx) || p.getInt(KEY_GENERATION, 0) != generation) return@withLock false
                try {
                    // Hand the file to the shared upload queue: UploadWorker sends several files at once, shows
                    // progress, and retries. Files already in Telegram are skipped there, in parallel.
                    // A file inside a private folder never goes to a normal channel; the watermark still moves past it.
                    if (!item.inPrivateFolder) queue.enqueue(item.uri, src.category, PendingUpload.SOURCE_BACKUP)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val decision = BackupPolicy.decide(
                        error = e,
                        itemId = item.id,
                        previousFailId = p.getLong(KEY_FAIL_ID, -1L),
                        previousFailCount = p.getInt(KEY_FAIL_COUNT, 0),
                        nowMillis = System.currentTimeMillis(),
                    )
                    when (decision) {
                        FailureDecision.WifiLost -> {
                            recordStatus(ctx, "waiting_network")
                            return@withLock false
                        }
                        is FailureDecision.RateLimited -> {
                            p.edit().putLong(KEY_BACKOFF_UNTIL, decision.backoffUntilMillis).apply()
                            Log.w(TAG, "Rate limited, pausing backup for ${decision.waitSeconds}s")
                            recordStatus(ctx, "rate_limited")
                            return@withLock false
                        }
                        is FailureDecision.Retry -> {
                            Log.w(TAG, "Automatic backup item failed (${e.javaClass.simpleName})")
                            p.edit().putLong(KEY_FAIL_ID, item.id).putInt(KEY_FAIL_COUNT, decision.attempts).apply()
                            failed = true
                            break
                        }
                        is FailureDecision.GiveUp -> {
                            Log.w(TAG, "Automatic backup stopped after ${decision.attempts} attempts")
                            deps.uploadQueue().recordFailure(
                                item.uri, src.category, BackupPolicy.describe(e), PendingUpload.SOURCE_BACKUP,
                            )
                            p.edit().remove(KEY_FAIL_ID).remove(KEY_FAIL_COUNT).putInt(KEY_FAILED_COUNT, p.getInt(KEY_FAILED_COUNT, 0) + 1).apply()
                        }
                    }
                }
                if (p.getInt(KEY_GENERATION, 0) != generation) return@withLock true // run again from the new position
                p.edit().putLong(src.key, item.id).apply()
            }
        }
        if (!failed) {
            p.edit()
                .putLong(KEY_LAST_SUCCESS_AT, System.currentTimeMillis())
                .putString(KEY_LAST_STATUS, if (hasPartialAccessOnly(ctx)) "partial_access" else "ok")
                .apply()
            BackupWidget.refresh(ctx)
        }
        // Everything is queued once no batch is left, nothing failed, and the watermarks actually moved
        // (they stay at 0 if the media query returned nothing, e.g. it failed). The files are really
        // uploaded when the queue has no backup files left; see [finishBackfillIfDrained].
        if (!more && !failed && p.getBoolean(KEY_BF_ACTIVE, false) &&
            (p.getInt(KEY_BF_TOTAL, 0) == 0 || p.getLong(KEY_LAST_IMAGE, 0L) + p.getLong(KEY_LAST_VIDEO, 0L) > 0L)
        ) {
            p.edit().putBoolean(KEY_BF_ENQUEUED, true).apply()
            finishBackfillIfDrained(ctx, queue)
        }
        // A file that failed is retried straight away (max 3 tries), not after the next 15-min run.
        more || failed
    }

    /** True while "back up existing" is running (used by the upload lanes to skip files already in Telegram). */
    fun isBackfillActive(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BF_ACTIVE, false)

    /**
     * Skip check for a backup file, run by an upload lane while "back up existing" is active: true when the
     * same bytes are already in Telegram (or waiting in the recycle bin), so nothing needs to be sent.
     */
    suspend fun isAlreadyBackedUp(ctx: Context, repo: TelegramRepository, item: PendingUpload): Boolean {
        if (item.source != PendingUpload.SOURCE_BACKUP || !isBackfillActive(ctx)) return false
        val uri = Uri.parse(item.uri)
        val plain = uri.buildUpon().clearQuery().build() // the same photo without the "original bytes" request
        return try {
            repo.isAlreadyStored(uri, plain)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false // cannot tell: upload it, the upload checks for duplicates again
        }
    }

    /** An upload lane saved (or found already stored) one backup file. */
    fun onBackupFileSaved(ctx: Context) {
        synchronized(prefsLock) {
            val p = prefs(ctx)
            val edit = p.edit().putLong(KEY_LAST_FILE_AT, System.currentTimeMillis())
            if (p.getBoolean(KEY_BF_ACTIVE, false)) edit.putInt(KEY_BF_DONE, p.getInt(KEY_BF_DONE, 0) + 1)
            edit.apply()
        }
    }

    /**
     * An upload run ended. Completes "back up existing" when its last file is done and, for new
     * photos and videos, shows the one quiet "Backed up N new files" notification.
     */
    suspend fun onBackupRunFinished(ctx: Context, queue: UploadQueue, photos: Int, videos: Int) {
        val wasBackfill = isBackfillActive(ctx)
        finishBackfillIfDrained(ctx, queue)
        if (wasBackfill || photos + videos <= 0) return
        val res = ctx.resources
        val parts = listOfNotNull(
            if (photos > 0) res.getQuantityString(R.plurals.backup_notify_photos, photos, photos) else null,
            if (videos > 0) res.getQuantityString(R.plurals.backup_notify_videos, videos, videos) else null,
        )
        notifyResult(ctx, res.getQuantityString(R.plurals.backup_notify_new, photos + videos, photos + videos), parts.joinToString(", "))
    }

    /** "Back up existing" is finished when every file has been queued and the queue holds no more backup files. */
    private suspend fun finishBackfillIfDrained(ctx: Context, queue: UploadQueue) {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_BF_ACTIVE, false) || !p.getBoolean(KEY_BF_ENQUEUED, false)) return
        if (queue.activeBackupCount() > 0) return
        val total = synchronized(prefsLock) {
            if (!p.getBoolean(KEY_BF_ACTIVE, false)) return // another lane finished it first
            val t = p.getInt(KEY_BF_TOTAL, 0)
            p.edit().putBoolean(KEY_BF_ACTIVE, false).putInt(KEY_BF_DONE, t).apply()
            t
        }
        notifyResult(ctx, ctx.getString(R.string.backup_notify_existing_done), ctx.getString(R.string.backup_notify_existing_done_text, total))
    }

    /** Number of photos/videos in [base] with an id up to [maxId] (what "back up existing" has to go through). */
    private fun countUpTo(ctx: Context, base: Uri, maxId: Long): Int = try {
        ctx.contentResolver.query(
            base, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns._ID} <= ?", arrayOf(maxId.toString()), null,
        )?.use { it.count } ?: 0
    } catch (e: Exception) {
        0
    }

    fun notifyEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_NOTIFY, true)

    fun setNotifyEnabled(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_NOTIFY, value).apply()
    }

    fun registerListener(ctx: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(ctx).registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(ctx: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(ctx).unregisterOnSharedPreferenceChangeListener(l)

    /** What the Settings status card shows: progress, last backup, failures and why nothing is moving. */
    fun progress(ctx: Context): BackupProgress {
        val p = prefs(ctx)
        val total = p.getInt(KEY_BF_TOTAL, 0)
        return BackupProgress(
            enabled = isEnabled(ctx),
            backfillActive = p.getBoolean(KEY_BF_ACTIVE, false),
            total = total,
            done = p.getInt(KEY_BF_DONE, 0).coerceIn(0, maxOf(total, 0)),
            lastFileAt = p.getLong(KEY_LAST_FILE_AT, 0L),
            failed = p.getInt(KEY_FAILED_COUNT, 0),
            reason = waitReason(ctx),
        )
    }

    /** Why backup is not moving right now, worked out live from the current settings and network. */
    fun waitReason(ctx: Context): WaitReason {
        if (!isEnabled(ctx)) return WaitReason.NONE
        if (!hasPermission(ctx)) return WaitReason.PERMISSION
        if (!NetworkPolicy.canUpload(ctx)) {
            return when {
                NetworkPolicy.isWifiOnly(ctx) && !NetworkPolicy.isOnUnmeteredWifi(ctx) ->
                    if (NetworkPolicy.isOnMeteredWifi(ctx)) WaitReason.METERED_WIFI else WaitReason.NEEDS_WIFI
                else -> WaitReason.NEEDS_CHARGING
            }
        }
        return when (lastStatus(ctx)) {
            "auth_unavailable" -> WaitReason.SIGN_IN
            "rate_limited" -> WaitReason.RATE_LIMITED
            "waiting_network" -> WaitReason.NETWORK
            "partial_access" -> WaitReason.PARTIAL
            else -> WaitReason.NONE
        }
    }

    /** One quiet notification per finished batch ("Backed up 12 new files"); the same one is replaced, never stacked. */
    @SuppressLint("MissingPermission")
    private fun notifyResult(ctx: Context, title: String, text: String) {
        if (!notifyEnabled(ctx)) return
        // POST_NOTIFICATIONS not granted (Android 13+): backup still runs, just without this notification.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching {
            val nm = NotificationManagerCompat.from(ctx)
            if (!nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val sys = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                sys.createNotificationChannel(
                    NotificationChannel(RESULT_CHANNEL, ctx.getString(R.string.backup_notify_channel), NotificationManager.IMPORTANCE_LOW),
                )
            }
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
                PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val n = NotificationCompat.Builder(ctx, RESULT_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            nm.notify(RESULT_NOTIFICATION_ID, n)
        }
    }

    private fun maxId(ctx: Context, base: Uri): Long = try {
        ctx.contentResolver.query(
            base, arrayOf(MediaStore.MediaColumns._ID), null, null, "${MediaStore.MediaColumns._ID} DESC",
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
    } catch (e: Exception) {
        0L
    }

    /**
     * Items newer than [lastId], oldest first.
     * Stops (breaks instead of continuing) on any pending or zero-size item so the watermark never
     * skips past a video still being recorded or a pending capture (P7-02).
     * Wraps URIs with [MediaStore.setRequireOriginal] when ACCESS_MEDIA_LOCATION is granted (P7-32).
     */
    private fun queryNew(
        ctx: Context,
        base: Uri,
        lastId: Long,
        limit: Int,
        requireOriginal: Boolean,
    ): List<Item> {
        val out = ArrayList<Item>()
        val cutoff = System.currentTimeMillis() / 1000 - SETTLE_SECONDS
        val projection = if (Build.VERSION.SDK_INT >= 29) {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.RELATIVE_PATH,
            )
        } else {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.SIZE,
                @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
            )
        }
        val privatePaths = com.example.telegramstorage.backup.PrivateFolders.relativePaths(ctx)
        try {
            ctx.contentResolver.query(
                base,
                projection,
                "${MediaStore.MediaColumns._ID} > ?",
                arrayOf(lastId.toString()),
                "${MediaStore.MediaColumns._ID} ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val dateAdded = c.getLong(1)
                    val size = c.getLong(2)
                    val isPending = if (Build.VERSION.SDK_INT >= 29) c.getInt(3) != 0 else false
                    // Stop before advancing past any in-progress, pending, or zero-size media row
                    // so it will be picked up cleanly once finalised instead of skipped forever.
                    if (isPending || dateAdded > cutoff) break
                    if (size <= 0L) {
                        // If a zero-size row is very recent (within 5 minutes), wait for it to finish
                        // writing rather than jumping the watermark past it.
                        if (dateAdded > System.currentTimeMillis() / 1000 - 300L) break
                        continue
                    }
                    val id = c.getLong(0)
                    var uri = ContentUris.withAppendedId(base, id)
                    if (requireOriginal && Build.VERSION.SDK_INT >= 29) {
                        uri = runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
                    }
                    val inPrivate = privatePaths.isNotEmpty() && com.example.telegramstorage.backup.PrivateFolders.matches(
                        privatePaths,
                        relativePath = if (Build.VERSION.SDK_INT >= 29) c.getString(4) else null,
                        fullPath = if (Build.VERSION.SDK_INT < 29) c.getString(3) else null,
                    )
                    out += Item(id, uri, ContentUris.withAppendedId(base, id), inPrivate)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Media query failed (${e.javaClass.simpleName})")
        }
        return out
    }
}

class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!AutoBackup.isEnabled(ctx)) return Result.success()
        if (!AutoBackup.hasPermission(ctx)) {
            AutoBackup.recordStatus(ctx, "permission_revoked")
            return Result.success()
        }
        // Promote to a foreground data-sync service when permitted so large video backups are not
        // terminated at WorkManager's 10-minute background cap (P7-06).
        try {
            setForeground(createForegroundInfo(ctx))
        } catch (e: Exception) {
            Log.d("AutoBackup", "Foreground promotion skipped (${e.javaClass.simpleName})")
        }

        var more = false
        try {
            more = AutoBackup.runOnce(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AutoBackup", "Backup run failed (${e.javaClass.simpleName})")
        } finally {
            // The trigger worker is one-shot: queue the next one so new photos keep being detected.
            if (inputData.getBoolean(AutoBackup.KEY_TRIGGER, false) && AutoBackup.isEnabled(ctx)) {
                AutoBackup.scheduleTrigger(ctx, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        }
        if (more) AutoBackup.scheduleFollowUp(ctx)
        // Waiting on sign-in or network: let WorkManager retry with backoff instead of waiting 15 min.
        val transient = AutoBackup.lastStatus(ctx) in setOf("auth_unavailable", "waiting_network")
        if (transient && AutoBackup.isEnabled(ctx) && !inputData.getBoolean(AutoBackup.KEY_TRIGGER, false)) {
            return Result.retry()
        }
        return Result.success()
    }

    private fun createForegroundInfo(ctx: Context): ForegroundInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, ctx.getString(R.string.upload_channel_name), NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(ctx.getString(R.string.auto_backup_title))
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val CHANNEL_ID = "uploads"
        const val NOTIFICATION_ID = 2002
    }
}

enum class WaitReason { NONE, NEEDS_WIFI, METERED_WIFI, NEEDS_CHARGING, SIGN_IN, RATE_LIMITED, NETWORK, PERMISSION, PARTIAL }

data class BackupProgress(
    val enabled: Boolean,
    val backfillActive: Boolean,
    val total: Int,
    val done: Int,
    val lastFileAt: Long,
    val failed: Int,
    val reason: WaitReason,
)
