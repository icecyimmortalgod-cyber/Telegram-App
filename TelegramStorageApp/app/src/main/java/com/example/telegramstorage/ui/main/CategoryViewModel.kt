package com.example.telegramstorage.ui.main

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.example.telegramstorage.R
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.ListSpec
import com.example.telegramstorage.data.MonthBucket
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.ui.UiText
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.upload.UploadQueue
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Result of handing a file to the background upload queue. */
sealed class UploadState {
    object Idle : UploadState()
    object Queued : UploadState()
    data class Failure(val error: UiText) : UploadState()
}

@HiltViewModel
class CategoryViewModel @Inject constructor(
    application: Application,
    private val repository: TelegramRepository,
    private val uploadQueue: UploadQueue,
) : AndroidViewModel(application) {

    private val categoryFiles = HashMap<FileCategory, StateFlow<List<TelegramFile>>>()

    fun filesByCategory(category: FileCategory): StateFlow<List<TelegramFile>> =
        categoryFiles.getOrPut(category) {
            repository.filesByCategory(category)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
        }

    private val allFilesFlow: StateFlow<List<TelegramFile>> by lazy {
        repository.allFiles()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    fun allFiles(): StateFlow<List<TelegramFile>> = allFilesFlow

    private val paged = HashMap<FileCategory, Flow<PagingData<TelegramFile>>>()

    /** The filters the list was last started from (so the screen only resets the position when they change). */
    var lastFilterKey: Any? = null

    /** Row the list starts at (the timeline jump); 0 = from the newest. Reset by the screen when a filter changes. */
    val startOffset = MutableStateFlow(0)

    /** Paged, cached list for [category] with the given filters; survives configuration changes. */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun pagedFiles(category: FileCategory, specs: Flow<ListSpec>): Flow<PagingData<TelegramFile>> =
        paged.getOrPut(category) {
            combine(specs.debounce(150), startOffset) { spec, offset -> spec to offset }
                .distinctUntilChanged()
                .flatMapLatest { (spec, offset) -> repository.pagedFiles(spec, offset) }
                .cachedIn(viewModelScope)
        }

    /** Months for the timeline rail (files and dusty files per month). */
    suspend fun monthBuckets(spec: ListSpec): List<MonthBucket> = repository.monthBuckets(spec)

    private fun launchGuarded(
        onError: (Exception) -> UiText = { it.displayText() },
        block: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(onError(e))
            }
        }
    }

    /**
     * "Keep forever": if every selected file is already kept this clears the mark, otherwise it sets it.
     * The result arrives as a toast via [messages].
     */
    fun toggleKeepForever(files: List<TelegramFile>) {
        if (files.isEmpty()) return
        launchGuarded {
            val clear = files.all { it.keepForever }
            withContext(NonCancellable) {
                repository.setKeepForever(files, !clear)
            }
            _messages.trySend(UiText.plural(if (clear) R.plurals.selection_unkept else R.plurals.selection_kept, files.size))
        }
    }

    private val _uploadState = MutableStateFlow<UploadState>(UploadState.Idle)
    val uploadState: StateFlow<UploadState> = _uploadState.asStateFlow()

    /** Clears one-shot [UploadState.Queued]/[UploadState.Failure] after the screen has handled it. */
    fun uploadStateHandled() {
        _uploadState.value = UploadState.Idle
    }

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** One-shot messages for a toast; buffered so rotations/pauses do not silently drop feedback. */
    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    /** Sync [category] with its Telegram channel (pull-to-refresh). */
    fun refresh(category: FileCategory) {
        if (_refreshing.value) return
        viewModelScope.launch {
            _refreshing.value = true
            try {
                val r = repository.refresh(category)
                when {
                    !r.channelConfigured -> _messages.trySend(UiText.of(R.string.refresh_no_channel))
                    r.added > 0 || r.removed > 0 ->
                        _messages.trySend(UiText.of(R.string.refresh_synced, r.added, r.removed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(UiText.of(R.string.refresh_failed, e.displayText()))
            } finally {
                _refreshing.value = false
            }
        }
    }

    /** Move the selected files to the trash (kept 30 days, restorable); the result arrives as a toast via [messages]. */
    fun deleteFiles(files: List<TelegramFile>, announce: Boolean = true) {
        if (files.isEmpty()) return
        launchGuarded(onError = { UiText.of(R.string.selection_delete_failed, it.displayText()) }) {
            withContext(NonCancellable) {
                repository.moveToTrash(files)
            }
            // The screen shows an Undo snackbar of its own when it passes announce = false.
            if (announce) _messages.trySend(UiText.plural(R.plurals.selection_deleted, files.size))
        }
    }

    /** The "Undo" of [deleteFiles]: the files come straight back (the list updates itself from Room). */
    suspend fun undoDelete(files: List<TelegramFile>) {
        withContext(NonCancellable) { repository.undoTrash(files) }
    }

    /** Move the selected files to [target]'s channel; the result arrives as a toast via [messages]. */
    fun moveFiles(files: List<TelegramFile>, target: FileCategory) {
        if (files.isEmpty()) return
        launchGuarded(onError = { UiText.of(R.string.selection_move_failed, it.displayText()) }) {
            val moved = withContext(NonCancellable) {
                repository.moveFiles(files, target)
            }
            _messages.trySend(UiText.plural(R.plurals.selection_moved, moved))
        }
    }

    fun moveFilesToPrivate(files: List<TelegramFile>) {
        if (files.isEmpty()) return
        launchGuarded(onError = { UiText.of(R.string.selection_move_failed, it.displayText()) }) {
            var moved = 0
            var failed = 0
            var reason: UiText? = null
            _messages.trySend(UiText.plural(R.plurals.selection_moving_private, files.size))
            withContext(NonCancellable) {
                for (file in files) {
                    try {
                        repository.moveToPrivate(file)
                        moved++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        if (reason == null) reason = e.displayText()
                    }
                }
            }
            _messages.trySend(
                if (failed == 0) UiText.plural(R.plurals.selection_moved_private, moved)
                else UiText.of(R.string.selection_moved_private_partial, moved, failed, reason ?: UiText.of(R.string.selection_move_failed, "")),
            )
        }
    }

    fun logout() {
        launchGuarded {
            withContext(NonCancellable) {
                repository.logout()
            }
        }
    }

    /** Download [file] in a non-cancellable coroutine so rotation or leaving Home does not abort it. */
    fun downloadFile(file: TelegramFile) {
        launchGuarded {
            val path = withContext(NonCancellable) {
                repository.startDownload(file).await()
            }
            _messages.trySend(UiText.of(R.string.detail_download_complete, repository.displayLocation(path)))
        }
    }

    /** Failed uploads / backups, for the "N files failed" banner. */
    val failedCount: StateFlow<Int> =
        uploadQueue.failedCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val activeCount: StateFlow<Int> =
        uploadQueue.activeCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Waiting and running uploads (oldest first) and failed ones, for the upload queue sheet. */
    val activeUploads: StateFlow<List<PendingUpload>> =
        uploadQueue.activeItems.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val failedUploads: StateFlow<List<PendingUpload>> =
        uploadQueue.failedItems.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Cancel one upload from the queue sheet. */
    fun cancelUpload(id: Long) {
        launchGuarded { uploadQueue.cancel(id) }
    }

    /** Stop the running upload and drop everything still waiting. */
    fun cancelUploads() {
        launchGuarded {
            uploadQueue.cancelAll()
            _messages.trySend(UiText.of(R.string.upload_cancelled))
        }
    }

    fun retryFailed() {
        launchGuarded { uploadQueue.retryFailed() }
    }

    fun dismissFailed() {
        launchGuarded { uploadQueue.dismissFailed() }
    }

    /**
     * Queue [uri] under [category]. The upload itself runs in WorkManager as a foreground job, so it
     * continues (and is saved to Room) even after this screen is closed.
     */
    fun upload(uri: Uri, category: FileCategory) = uploadAll(listOf(uri to category))

    /**
     * Queue every file with its own category, then report [UploadState.Queued] once. [shared] marks
     * files that came from the share sheet (their read grant is temporary, so they are copied first).
     */
    fun uploadAll(items: List<Pair<Uri, FileCategory>>, shared: Boolean = false, toPrivate: Boolean = false) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            var queued = 0
            _uploadState.value = try {
                for ((uri, category) in items) {
                    uploadQueue.enqueue(uri, category, copyIfGrantIsTemporary = shared, toPrivate = toPrivate)
                    queued++
                }
                UploadState.Queued
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val baseError = (e as? TdError)?.uiText ?: e.displayText()
                if (queued > 0) {
                    UploadState.Failure(
                        UiText.of(R.string.upload_queue_partial_failed, queued, items.size, baseError),
                    )
                } else {
                    UploadState.Failure(baseError)
                }
            }
        }
    }
}
