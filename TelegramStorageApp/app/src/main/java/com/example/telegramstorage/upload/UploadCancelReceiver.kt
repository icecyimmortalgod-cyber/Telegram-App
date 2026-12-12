package com.example.telegramstorage.upload

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.example.telegramstorage.R
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Cancel" button of the upload notification: stops the running upload and empties the queue. */
class UploadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val queue = EntryPointAccessors.fromApplication(app, UploadEntryPoint::class.java).uploadQueue()
                val cancelled = queue.cancelAll()
                if (cancelled > 0) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(app, R.string.upload_cancelled, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Throwable) {
                Log.w("UploadCancelReceiver", "Could not cancel uploads (${e.javaClass.simpleName})")
            } finally {
                pending.finish()
            }
        }
    }
}
