package com.example.telegramstorage.vault.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.keys.VaultAutoLock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Adds files to the Vault outside any screen, so leaving or recreating the Vault screen does not
 * cancel an upload. The inactivity auto-lock waits while this works; screen-off and panic still lock.
 */
@Singleton
class VaultImportRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileService: VaultFileService,
) {
    /** [pending] files still to add; [message] is the summary of the last finished batch. */
    data class Status(val pending: Int = 0, val message: String? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val oneAtATime = Mutex()
    private val mutableStatus = MutableStateFlow(Status())
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    fun add(uris: List<Uri>) {
        // Keeps read access after the screen that picked the files is gone.
        uris.forEach { runCatching { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        mutableStatus.value = Status(pending = mutableStatus.value.pending + uris.size)
        VaultAutoLock.beginWork()
        scope.launch {
            try {
                oneAtATime.withLock { importAll(uris) }
            } finally {
                VaultAutoLock.endWork()
            }
        }
    }

    fun messageShown() {
        mutableStatus.value = mutableStatus.value.copy(message = null)
    }

    private suspend fun importAll(uris: List<Uri>) {
        var added = 0
        var lastReason: String? = null
        for (uri in uris) {
            try {
                val name = displayName(uri)
                val detected = FileCategory.fromMimeType(context.contentResolver.getType(uri))
                val category = if (detected == FileCategory.OTHER) FileCategory.fromExtension(name) else detected
                fileService.protect(uri, category, name, hideOriginal = false)
                added++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("VaultUpload", "Protect failed", e)
                lastReason = e.displayText().resolve(context)
            } finally {
                runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                mutableStatus.value = mutableStatus.value.let { it.copy(pending = it.pending - 1) }
            }
        }
        val failed = uris.size - added
        val summary = when {
            failed == 0 -> "Encrypted & added $added ${if (added == 1) "file" else "files"} to Vault"
            added > 0 -> "Added $added to Vault ($failed could not be added)"
            else -> "Could not add selected files to Vault."
        }
        mutableStatus.value = mutableStatus.value.copy(message = summary + (lastReason?.let { "\nReason: $it" } ?: ""))
    }

    private fun displayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)?.trim()
                    if (!name.isNullOrEmpty()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null }
            ?: "private_file_${System.currentTimeMillis()}"
    }
}
