package com.example.telegramstorage.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.ui.UiText
import com.example.telegramstorage.ui.displayText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: TelegramRepository,
) : ViewModel() {

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _messages = Channel<UiText>(Channel.BUFFERED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    /** Create the private Telegram channel for every category that lacks one. */
    fun setupChannels() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val created = withContext(NonCancellable) {
                    repository.setupChannels()
                }
                _messages.trySend(
                    if (created.isEmpty()) UiText.of(R.string.channels_already_set_up)
                    else UiText.plural(R.plurals.channels_created, created.size),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(UiText.of(R.string.channel_setup_failed, e.displayText()))
            } finally {
                _busy.value = false
            }
        }
    }

    /** Load available admin channels under the shared [busy] lock so channel operations never race. */
    suspend fun loadChannels(): List<TelegramRepository.ChannelChoice>? {
        if (_busy.value) return null
        _busy.value = true
        return try {
            repository.listChannels()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.trySend(e.displayText())
            null
        } finally {
            _busy.value = false
        }
    }

    /** Switch [category] to [choice] and import its files under the shared [busy] lock. */
    fun useExistingChannel(category: FileCategory, choice: TelegramRepository.ChannelChoice) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val result = withContext(NonCancellable) {
                    repository.useExistingChannel(category, choice.chatId)
                    repository.refresh(category)
                }
                _messages.trySend(UiText.of(R.string.choose_channel_done, choice.title, result.added))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(e.displayText())
            } finally {
                _busy.value = false
            }
        }
    }
}
