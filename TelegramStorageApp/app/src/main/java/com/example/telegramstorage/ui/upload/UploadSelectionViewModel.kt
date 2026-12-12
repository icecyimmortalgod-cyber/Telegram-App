package com.example.telegramstorage.ui.upload

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.ThumbMaker
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.vault.VaultFileService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Survives configuration changes for [UploadActivity] so large multi-file selections never hit
 * Binder parcel limits and an in-progress Vault encryption is not cancelled on rotation.
 */
@HiltViewModel
class UploadSelectionViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val vaultFileService: VaultFileService,
) : ViewModel() {

    data class SelectionUi(
        val items: List<Pair<Uri, FileCategory>> = emptyList(),
        val fromShare: Boolean = false,
        val fileLabel: String = "",
        val categoryLabel: String = "",
        val preview: Bitmap? = null,
        val loading: Boolean = false,
    )

    sealed class VaultProtectState {
        object Idle : VaultProtectState()
        object Running : VaultProtectState()
        object Done : VaultProtectState()
        data class Failed(val message: String) : VaultProtectState()
    }

    private val _selection = MutableStateFlow(SelectionUi())
    val selection: StateFlow<SelectionUi> = _selection.asStateFlow()

    private val _vaultProtectState = MutableStateFlow<VaultProtectState>(VaultProtectState.Idle)
    val vaultProtectState: StateFlow<VaultProtectState> = _vaultProtectState.asStateFlow()

    private var selectionJob: Job? = null
    private var protectJob: Job? = null

    fun setSelection(uris: List<Uri>, fromShare: Boolean) {
        val unique = uris.distinct()
        if (unique.isEmpty()) return
        selectionJob?.cancel()
        _selection.value = _selection.value.copy(loading = true, fromShare = fromShare)
        selectionJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pairs = unique.map { it to categoryOf(it) }
                val first = pairs.first()
                val fileLabel = if (pairs.size == 1) {
                    displayName(first.first)
                } else {
                    appContext.resources.getQuantityString(R.plurals.upload_files_selected, pairs.size, pairs.size)
                }
                val labels = pairs.map { it.second }.distinct().joinToString(", ") { it.label(appContext.resources) }
                val categoryLabel = appContext.getString(R.string.upload_goes_to, labels)
                val preview = ThumbMaker.previewBitmap(appContext, first.first, first.second)
                SelectionUi(
                    items = pairs,
                    fromShare = fromShare,
                    fileLabel = fileLabel,
                    categoryLabel = categoryLabel,
                    preview = preview,
                    loading = false,
                )
            }
            _selection.value = loaded
        }
    }

    fun startProtectedUpload() {
        if (protectJob?.isActive == true) return
        val items = _selection.value.items
        if (items.isEmpty()) return
        _vaultProtectState.value = VaultProtectState.Running
        protectJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    items.forEach { (uri, category) ->
                        vaultFileService.protect(
                            source = uri,
                            category = category,
                            displayName = displayName(uri),
                            hideOriginal = false,
                        )
                    }
                }
                _vaultProtectState.value = VaultProtectState.Done
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable, not Exception: a missing native crypto library raises an Error, which
                // would otherwise crash the app instead of showing a message.
                android.util.Log.w("VaultUpload", "Protect failed", e)
                _vaultProtectState.value = VaultProtectState.Failed(
                    appContext.getString(R.string.upload_vault_protect_failed) + "\n" +
                        e.displayText().resolve(appContext),
                )
            }
        }
    }

    fun clearVaultProtectState() {
        if (_vaultProtectState.value !is VaultProtectState.Running) {
            _vaultProtectState.value = VaultProtectState.Idle
        }
    }

    private fun categoryOf(uri: Uri): FileCategory {
        val byMime = FileCategory.fromMimeType(appContext.contentResolver.getType(uri))
        return if (byMime == FileCategory.DOCUMENTS || byMime == FileCategory.OTHER) {
            FileCategory.fromExtension(displayName(uri)).takeIf { it != FileCategory.OTHER } ?: byMime
        } else {
            byMime
        }
    }

    private fun displayName(uri: Uri): String {
        val name = try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        }
        return name ?: uri.lastPathSegment ?: uri.toString()
    }
}
