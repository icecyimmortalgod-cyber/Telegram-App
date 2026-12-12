package com.example.telegramstorage.release

import android.util.Log
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultTempFiles
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** Watches Saved Messages for signed commands. It only locks/wipes previews; it never deletes vault keys. */
@Singleton
class RemoteLockAgent @Inject constructor(
    private val transport: TdTransport,
    private val secrets: RemoteLockSecretStore,
    private val keyManager: VaultKeyManager,
    private val tempFiles: VaultTempFiles,
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.w(TAG, "Remote lock watcher error (${t.javaClass.simpleName})")
        },
    )

    init {
        start()
    }

    /** Idempotent start hook called once during application startup. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            var selfId = runCatching { transport.sendRequest(TdApi.GetMe()).id }.getOrNull()
            transport.updates.collect { update ->
                // Guard each update individually so one unexpected failure never terminates the watcher (P7-09).
                try {
                    if (selfId == null) {
                        selfId = runCatching { transport.sendRequest(TdApi.GetMe()).id }.getOrNull()
                    }
                    val message = (update as? TdApi.UpdateNewMessage)?.message ?: return@collect
                    if (selfId == null || message.chatId != selfId) return@collect
                    val text = (message.content as? TdApi.MessageText)?.text?.text ?: return@collect
                    if (!text.startsWith("/vault-lock:")) return@collect
                    val code = secrets.pairingCode() ?: return@collect
                    val verified = RemoteLockProtocol.verify(code, text, notBefore = secrets.pairedAt())
                    if (verified == null) {
                        Log.w(TAG, "Rejected invalid or expired remote-lock command")
                        return@collect
                    }
                    if (!secrets.isReplay(verified.first, verified.second)) {
                        runCatching { keyManager.lock() }
                        runCatching { tempFiles.wipeAll() }
                    } else {
                        Log.w(TAG, "Rejected replayed remote-lock command")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to process remote-lock update (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private companion object {
        const val TAG = "RemoteLockAgent"
    }
}
