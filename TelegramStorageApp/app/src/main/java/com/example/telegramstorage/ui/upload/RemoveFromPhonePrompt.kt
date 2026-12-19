package com.example.telegramstorage.ui.upload

import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.example.telegramstorage.R
import com.example.telegramstorage.upload.RemoveAfterUpload
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Asks once, after private uploads finished, whether to remove the phone's own copies. Shows a count
 * only (never a name). Declining, or the system dialog being cancelled, forgets the list so the user is
 * not asked again about the same files. Create it as an activity property so the launcher registers early.
 */
class RemoveFromPhonePrompt(private val activity: ComponentActivity) {
    private var showing = false

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        showing = false
        // Whatever the answer, the list is done: removed, or the user said no.
        RemoveAfterUpload.clearReady(activity)
    }

    /** Call from onResume. */
    fun check() {
        if (showing || !RemoveAfterUpload.isSupported()) return
        val uris = RemoveAfterUpload.readyMediaUris(activity)
        if (uris.isEmpty()) return
        showing = true
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.remove_phone_title)
            .setMessage(activity.resources.getQuantityString(R.plurals.remove_phone_message, uris.size, uris.size))
            .setNegativeButton(R.string.remove_phone_keep) { _, _ ->
                showing = false
                RemoveAfterUpload.clearReady(activity)
            }
            .setPositiveButton(R.string.remove_phone_confirm) { _, _ ->
                val sender = RemoveAfterUpload.deleteRequest(activity, uris)
                if (sender == null) {
                    showing = false
                } else {
                    launcher.launch(IntentSenderRequest.Builder(sender).build())
                }
            }
            .setOnCancelListener {
                showing = false
                RemoveAfterUpload.clearReady(activity)
            }
            .show()
    }
}
