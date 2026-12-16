package com.example.telegramstorage.api

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import com.example.telegramstorage.BuildConfig
import com.example.telegramstorage.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drives TDLib's authorization state machine and exposes it as [AuthState].
 *
 * States:
 *   Initializing → NeedsApiCredentials → WaitPhone → WaitCode → [WaitPassword] → Ready
 */
sealed class AuthState {
    object Initializing : AuthState()
    object NeedsApiCredentials : AuthState()
    object WaitPhone : AuthState()
    data class WaitCode(val phoneNumber: String?) : AuthState()
    data class WaitPassword(val hint: String?) : AuthState()
    object Ready : AuthState()
    object LoggingOut : AuthState()
    object Closed : AuthState()
    data class Failed(val message: String, val canReset: Boolean = false) : AuthState()
}

/**
 * Singleton: there is exactly one TDLib client, so there must be exactly one
 * login-state tracker. Every ViewModel shares this instance (and its replayed state).
 */
@Singleton
class AuthService internal constructor(
    private val transport: TdTransport,
    private val context: Context,
    private val keyStore: DatabaseKeys,
    private val credentials: ApiCredentials,
    private val scope: CoroutineScope,
    private val accountDataCleaner: AccountDataCleaner = NoOpAccountDataCleaner,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val closeTimeoutMs: Long = CLOSE_TIMEOUT_MS,
    private val requestTimeoutMs: Long = INTERACTIVE_TIMEOUT_MS,
    private val restartBackoffMs: (Int) -> Long = { attempt ->
        (1_000L shl (attempt - 1).coerceAtMost(4)).coerceAtMost(MAX_RESTART_BACKOFF_MS)
    },
    private val appVersion: String = BuildConfig.VERSION_NAME,
) {
    @Inject
    constructor(
        transport: TdTransport,
        @ApplicationContext context: Context,
        keyStore: DatabaseKeys,
        credentials: ApiCredentials,
        scope: CoroutineScope,
        accountDataCleaner: AccountDataCleaner,
    ) : this(
        transport = transport,
        context = context,
        keyStore = keyStore,
        credentials = credentials,
        scope = scope,
        accountDataCleaner = accountDataCleaner,
        ioDispatcher = Dispatchers.IO,
    )

    private val _state = MutableSharedFlow<AuthState>(replay = 1, extraBufferCapacity = 8)
    val state: Flow<AuthState> = _state.asSharedFlow()

    /** One-shot, recoverable errors (bad phone, wrong code…) shown as a toast/error; auth state is NOT changed. */
    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errors: Flow<String> = _errors.asSharedFlow()

    /** Serializes state-machine transitions, parameter submission, restarts, and resets. */
    private val authMutex = Mutex()

    @Volatile
    private var paramsSent = false

    @Volatile
    private var started = false

    @Volatile
    private var loggingOut = false

    private var collectJob: Job? = null
    private var consecutiveRestarts = 0

    /**
     * Tells TDLib what the phone is connected to. After Wi-Fi drops and comes back TDLib otherwise waits on
     * its own retry timer; this makes it reopen its connections at once. A failure is ignored: it only speeds things up.
     */
    suspend fun notifyNetworkType(connected: Boolean, wifi: Boolean) {
        val type: TdApi.NetworkType = when {
            !connected -> TdApi.NetworkTypeNone()
            wifi -> TdApi.NetworkTypeWiFi()
            else -> TdApi.NetworkTypeMobile()
        }
        try {
            transport.sendRequest(TdApi.SetNetworkType(type))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not fatal.
        }
    }

    /**
     * Start listening to TDLib auth updates and fetch the current state. Runs on the singleton
     * [scope] so caller cancellation (e.g. ViewModel cleared while `GetAuthorizationState` is
     * pending) never tears down the singleton collector or writes a cancelled `Failed` state.
     */
    suspend fun start() {
        val job = scope.launch {
            authMutex.withLock {
                startLocked()
            }
        }
        job.join()
    }

    private suspend fun startLocked() {
        if (started) return
        started = true
        collectJob = scope.launch {
            transport.updates.collect { update ->
                try {
                    if (update is TdApi.UpdateAuthorizationState) {
                        val shouldRestart = authMutex.withLock {
                            onAuthorizationStateLocked(update.authorizationState)
                        }
                        if (shouldRestart) {
                            scope.launch { restartWithBackoff() }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One malformed update must not end the collector (it would stop all login handling).
                    Log.e(TAG, "Failed to handle authorization update (${e.javaClass.simpleName})")
                }
            }
        }
        // Ask for the current state explicitly (the first update may already have fired).
        try {
            val current = transport.sendRequest(TdApi.GetAuthorizationState())
            val shouldRestart = onAuthorizationStateLocked(current)
            if (shouldRestart) {
                scope.launch { restartWithBackoff() }
            }
        } catch (e: CancellationException) {
            started = false
            collectJob?.cancel()
            collectJob = null
            throw e
        } catch (e: Throwable) {
            started = false
            collectJob?.cancel()
            collectJob = null
            val msg = (e as? TdError)?.errorMessage ?: e.message ?: e.toString()
            _state.emit(AuthState.Failed(msg, canReset = isKeyProblem(msg)))
        }
    }

    /**
     * Handles one TDLib authorization state while holding [authMutex].
     * Returns true if a client restart should be scheduled after releasing the mutex.
     */
    private suspend fun onAuthorizationStateLocked(state: TdApi.AuthorizationState): Boolean {
        try {
            when (state) {
                is TdApi.AuthorizationStateWaitTdlibParameters -> {
                    // Guard against duplicate deliveries (UpdateAuthorizationState + GetAuthorizationState).
                    if (paramsSent) return false
                    val saved = try {
                        withContext(ioDispatcher) { credentials.load() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = e.message ?: e.javaClass.simpleName
                        _state.emit(
                            AuthState.Failed(
                                str(R.string.auth_error_secure_storage, "Could not set up secure storage: $reason", reason),
                                canReset = false,
                            ),
                        )
                        return false
                    }
                    if (saved != null) {
                        submitApiCredentialsLocked(saved.apiId, saved.apiHash)
                    } else {
                        consecutiveRestarts = 0
                        _state.emit(AuthState.NeedsApiCredentials)
                    }
                }
                is TdApi.AuthorizationStateWaitPhoneNumber -> {
                    consecutiveRestarts = 0
                    _state.emit(AuthState.WaitPhone)
                }
                is TdApi.AuthorizationStateWaitCode -> {
                    consecutiveRestarts = 0
                    _state.emit(AuthState.WaitCode(state.codeInfo?.phoneNumber))
                }
                is TdApi.AuthorizationStateWaitPassword -> {
                    consecutiveRestarts = 0
                    _state.emit(AuthState.WaitPassword(state.passwordHint))
                }
                is TdApi.AuthorizationStateReady -> {
                    consecutiveRestarts = 0
                    loggingOut = false
                    clearStaleDataOnAccountSwitch()
                    _state.emit(AuthState.Ready)
                }
                is TdApi.AuthorizationStateLoggingOut -> {
                    loggingOut = true
                    _state.emit(AuthState.LoggingOut)
                }
                is TdApi.AuthorizationStateClosing -> { /* no-op */ }
                is TdApi.AuthorizationStateClosed -> {
                    paramsSent = false
                    if (loggingOut) {
                        loggingOut = false
                        clearAccountSessionData()
                    }
                    _state.emit(AuthState.Closed)
                    return true
                }
                else -> {
                    val step = state.javaClass.simpleName
                    _state.emit(
                        AuthState.Failed(
                            str(R.string.auth_error_unsupported_step, "Unsupported login step: $step", step),
                        ),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            paramsSent = false
            val msg = (e as? TdError)?.errorMessage ?: e.message ?: e.toString()
            _state.emit(AuthState.Failed(msg, canReset = isKeyProblem(msg)))
        }
        return false
    }

    /** Call with the user's API ID / hash (from my.telegram.org). */
    suspend fun submitApiCredentials(apiId: Int, apiHash: String) {
        val job = scope.async {
            authMutex.withLock {
                submitApiCredentialsLocked(apiId, apiHash)
            }
        }
        job.await()
    }

    private suspend fun submitApiCredentialsLocked(apiId: Int, apiHash: String) {
        if (paramsSent) return
        paramsSent = true

        val (dbDir, filesDir) = try {
            withContext(ioDispatcher) { prepareStorageDirs() }
        } catch (e: CancellationException) {
            paramsSent = false
            throw e
        } catch (e: Exception) {
            paramsSent = false
            val reason = e.message ?: e.javaClass.simpleName
            _state.emit(
                AuthState.Failed(
                    str(R.string.auth_error_secure_storage, "Could not set up secure storage: $reason", reason),
                    canReset = true,
                ),
            )
            return
        }

        // Which key opens the database?
        //  - a stored primary key     -> use it
        //  - a staged pending key     -> interrupted legacy encryption upgrade: try it first;
        //                                promote on success, or fall back to empty key if TDLib
        //                                had not applied it yet
        //  - no key, data on disk     -> legacy unencrypted DB: open with empty key then encrypt
        //  - no key, empty directory  -> brand new: generate + store a key before TDLib creates DB
        var encryptLegacy = false
        var usingPendingKey = false
        val key: ByteArray = try {
            withContext(ioDispatcher) {
                keyStore.load() ?: run {
                    val pending = keyStore.loadPending()
                    when {
                        pending != null -> {
                            usingPendingKey = true
                            pending
                        }
                        dbDir.listFiles()?.isNotEmpty() == true -> {
                            encryptLegacy = true
                            ByteArray(0)
                        }
                        else -> keyStore.generate().also { keyStore.save(it) }
                    }
                }
            }
        } catch (e: CancellationException) {
            paramsSent = false
            throw e
        } catch (e: KeyLostException) {
            paramsSent = false
            _state.emit(
                AuthState.Failed(
                    e.message ?: str(R.string.auth_error_key_lost, "Database key lost"),
                    canReset = true,
                ),
            )
            return
        } catch (e: Exception) {
            paramsSent = false
            val reason = e.message ?: e.javaClass.simpleName
            _state.emit(
                AuthState.Failed(
                    str(R.string.auth_error_secure_storage, "Could not set up secure storage: $reason", reason),
                    canReset = true,
                ),
            )
            return
        }

        val trimmedHash = apiHash.trim()
        try {
            sendTdlibParameters(apiId, trimmedHash, dbDir, filesDir, key)
            if (usingPendingKey) {
                withContext(ioDispatcher) {
                    keyStore.save(key)
                    keyStore.clearPending()
                }
            }
            withContext(ioDispatcher) { credentials.save(apiId, trimmedHash) }
            if (encryptLegacy) encryptLegacyDatabase()
        } catch (e: CancellationException) {
            paramsSent = false
            throw e
        } catch (e: Throwable) {
            val msg = (e as? TdError)?.errorMessage ?: e.message ?: e.toString()
            if (usingPendingKey && isKeyProblem(msg)) {
                // Process died before TDLib applied the staged key: DB is still legacy unencrypted.
                withContext(ioDispatcher) { keyStore.clearPending() }
                try {
                    sendTdlibParameters(apiId, trimmedHash, dbDir, filesDir, ByteArray(0))
                    withContext(ioDispatcher) { credentials.save(apiId, trimmedHash) }
                    encryptLegacyDatabase()
                    return
                } catch (retryError: CancellationException) {
                    paramsSent = false
                    throw retryError
                } catch (retryError: Throwable) {
                    paramsSent = false
                    val retryMsg = (retryError as? TdError)?.errorMessage ?: retryError.message ?: retryError.toString()
                    _state.emit(AuthState.Failed(retryMsg, canReset = isKeyProblem(retryMsg)))
                    return
                }
            }

            paramsSent = false
            if (isKeyProblem(msg)) {
                // The credentials are fine; the database can't be opened. Offer a reset.
                _state.emit(AuthState.Failed(msg, canReset = true))
                return
            }
            if (isCredentialProblem(msg)) {
                // Wrong/rejected credentials must not stay saved, or we would loop on them.
                withContext(ioDispatcher) { credentials.clear() }
                _errors.tryEmit(msg)
                _state.emit(AuthState.NeedsApiCredentials)
                return
            }
            // Non-credential failure: keep valid saved credentials and offer retry.
            _state.emit(AuthState.Failed(msg, canReset = false))
        }
    }

    private suspend fun sendTdlibParameters(
        apiId: Int,
        apiHash: String,
        dbDir: File,
        filesDir: File,
        key: ByteArray,
    ) {
        val params = TdApi.SetTdlibParameters()
        params.useTestDc = false
        params.useFileDatabase = true
        params.useChatInfoDatabase = true
        params.useMessageDatabase = false
        params.useSecretChats = false
        params.apiId = apiId
        params.apiHash = apiHash.trim()
        params.systemLanguageCode = Locale.getDefault().language.ifBlank { "en" }
        params.deviceModel = "Android"
        params.systemVersion = android.os.Build.VERSION.RELEASE ?: "Android"
        params.applicationVersion = appVersion.ifBlank { "1.0.0" }
        params.databaseDirectory = dbDir.absolutePath
        params.filesDirectory = filesDir.absolutePath
        params.databaseEncryptionKey = key
        transport.sendRequest(params)
    }

    /**
     * One-time upgrade of a database that an older build created without encryption.
     * The replacement key is staged to the pending slot BEFORE asking TDLib to re-encrypt so a
     * crash or write failure after `SetDatabaseEncryptionKey` succeeds can still recover the key
     * on the next launch.
     */
    private suspend fun encryptLegacyDatabase() {
        try {
            val newKey = withContext(ioDispatcher) {
                keyStore.generate().also { keyStore.savePending(it) }
            }
            transport.sendRequest(TdApi.SetDatabaseEncryptionKey(newKey))
            withContext(ioDispatcher) {
                keyStore.save(newKey)
                keyStore.clearPending()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Could not encrypt existing TDLib database; will retry next launch (${e.javaClass.simpleName})")
        }
    }

    private fun isKeyProblem(message: String): Boolean {
        val m = message.lowercase(Locale.US)
        return m.contains("encryption key") || m.contains("wrong key")
    }

    private fun isCredentialProblem(message: String): Boolean {
        val m = message.uppercase(Locale.US)
        return m.contains("API_ID_INVALID") ||
            m.contains("API_HASH_INVALID") ||
            m.contains("INVALID_API") ||
            m.contains("API_ID_PUBLISHED_FLOOD")
    }

    /** Phone in international format, e.g. +919876543210. */
    suspend fun submitPhone(phone: String) {
        val normalized = phone.trim().replace(" ", "").replace("-", "")
        try {
            withTimeout(requestTimeoutMs) {
                transport.sendRequest(TdApi.SetAuthenticationPhoneNumber(normalized, null))
            }
        } catch (e: TimeoutCancellationException) {
            _errors.tryEmit(str(R.string.auth_error_timeout, "Request timed out. Check your connection and try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val rawMsg = (e as? TdError)?.errorMessage ?: e.message ?: e.toString()
            _errors.tryEmit(friendly(e))
            if (isCredentialProblem(rawMsg)) {
                // Telegram validates api_id / api_hash here rather than at SetTdlibParameters.
                // Forget the invalid credentials and restart TDLib so the user can re-enter them.
                changeApiCredentials()
            }
        }
    }

    suspend fun submitCode(code: String) = guarded {
        withTimeout(requestTimeoutMs) {
            transport.sendRequest(TdApi.CheckAuthenticationCode(code.trim()))
        }
    }

    suspend fun submitPassword(password: String) = guarded {
        withTimeout(requestTimeoutMs) {
            transport.sendRequest(TdApi.CheckAuthenticationPassword(password))
        }
    }

    /** Request Telegram to re-send the login verification code. */
    suspend fun resendCode(): Boolean {
        return try {
            withTimeout(requestTimeoutMs) {
                transport.sendRequest(TdApi.ResendAuthenticationCode())
            }
            true
        } catch (e: TimeoutCancellationException) {
            _errors.tryEmit(str(R.string.auth_error_timeout, "Request timed out. Check your connection and try again."))
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _errors.tryEmit(friendly(e))
            false
        }
    }

    /** Restart TDLib back to phone-number entry while keeping saved API credentials. */
    suspend fun changePhoneNumber() {
        val job = scope.launch {
            try {
                withTimeout(requestTimeoutMs) {
                    transport.sendRequest(TdApi.Close())
                }
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                authMutex.withLock { restartLocked() }
            } catch (e: Throwable) {
                Log.w(TAG, "TDLib close failed when changing phone (${e.javaClass.simpleName})")
                authMutex.withLock { restartLocked() }
            }
        }
        job.join()
    }

    /** Forget saved API credentials and return to [AuthState.NeedsApiCredentials]. */
    suspend fun changeApiCredentials() {
        val job = scope.launch {
            withContext(ioDispatcher) { credentials.clear() }
            val wasStarted = authMutex.withLock {
                paramsSent = false
                started
            }
            if (!wasStarted) {
                _state.emit(AuthState.NeedsApiCredentials)
                return@launch
            }
            try {
                withTimeout(requestTimeoutMs) {
                    transport.sendRequest(TdApi.Close())
                }
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                authMutex.withLock { restartLocked() }
            } catch (e: Throwable) {
                Log.w(TAG, "TDLib close failed when changing credentials (${e.javaClass.simpleName})")
                authMutex.withLock { restartLocked() }
            }
        }
        job.join()
    }

    /** Retry initialization after a non-fatal [AuthState.Failed] state. */
    suspend fun retry() {
        val job = scope.launch {
            authMutex.withLock {
                consecutiveRestarts = 0
                _state.emit(AuthState.Initializing)
                if (started) {
                    restartLocked()
                } else {
                    startLocked()
                }
            }
        }
        job.join()
    }

    /** Runs a TDLib call; failures become a user-facing message instead of a crash. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: TimeoutCancellationException) {
            _errors.tryEmit(str(R.string.auth_error_timeout, "Request timed out. Check your connection and try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _errors.tryEmit(friendly(e))
        }
    }

    private fun friendly(e: Throwable): String {
        val msg = (e as? TdError)?.errorMessage ?: e.message ?: e.toString()
        return when {
            msg.contains("PHONE_NUMBER_INVALID") ->
                str(R.string.auth_error_phone_invalid, "Invalid phone number. Use international format, e.g. +919876543210.")
            msg.contains("PHONE_NUMBER_FLOOD") || msg.contains("FLOOD") ->
                str(R.string.auth_error_flood, "Too many attempts. Wait a while and try again.")
            msg.contains("PHONE_CODE_INVALID") ->
                str(R.string.auth_error_code_invalid, "Wrong code.")
            msg.contains("PHONE_CODE_EXPIRED") ->
                str(R.string.auth_error_code_expired, "Code expired. Tap Resend code or change phone number.")
            msg.contains("PASSWORD_HASH_INVALID") ->
                str(R.string.auth_error_password_invalid, "Wrong 2-step verification password.")
            msg.contains("API_ID_INVALID") || msg.contains("API_HASH_INVALID") ->
                str(R.string.auth_error_api_invalid, "Invalid API ID / API hash.")
            else -> msg
        }
    }

    suspend fun logOut() {
        val job = scope.launch {
            // Best effort: a failure or slow network must not stop the user logging out.
            try {
                withTimeoutOrNull(requestTimeoutMs) { accountDataCleaner.beforeLogout() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not remove shared files before logout (${e.javaClass.simpleName})")
            }
            guarded {
                loggingOut = true
                try {
                    withTimeout(requestTimeoutMs) {
                        transport.sendRequest(TdApi.LogOut())
                    }
                } catch (e: Throwable) {
                    loggingOut = false
                    throw e
                }
            }
        }
        job.join()
    }

    /** Tear down the current TDLib client and start over with exponential backoff and a restart cap. */
    private suspend fun restartWithBackoff() {
        val delayMs: Long
        val exceeded: Boolean
        authMutex.withLock {
            consecutiveRestarts++
            exceeded = consecutiveRestarts > MAX_CONSECUTIVE_RESTARTS
            delayMs = if (consecutiveRestarts > 1) restartBackoffMs(consecutiveRestarts - 1) else 0L
            if (exceeded) {
                collectJob?.cancel()
                collectJob = null
                transport.close()
                paramsSent = false
                started = false
                _state.emit(
                    AuthState.Failed(
                        str(
                            R.string.auth_error_restart_limit,
                            "Connection kept closing unexpectedly. Tap Retry to try again.",
                        ),
                        canReset = false,
                    ),
                )
            }
        }
        if (exceeded) return
        if (delayMs > 0L) delay(delayMs)
        authMutex.withLock {
            restartLocked()
        }
    }

    private suspend fun restartLocked() {
        collectJob?.cancel()
        collectJob = null
        transport.close()
        paramsSent = false
        started = false
        startLocked()
    }

    /**
     * Recovery when the database can't be opened (e.g. the encryption key was lost):
     * close TDLib, verify it actually closed before deleting its database and file cache,
     * drop the key, and restart so the user goes through phone login again. The saved API
     * ID/hash is kept. Runs on the singleton [scope] so caller cancellation cannot strand
     * the service with `started = true` and no collector.
     */
    suspend fun resetLocalData() {
        val job = scope.async {
            authMutex.withLock {
                resetLocalDataLocked()
            }
        }
        job.await()
    }

    private suspend fun resetLocalDataLocked() {
        _state.emit(AuthState.Initializing)
        collectJob?.cancel()
        collectJob = null

        // Ask TDLib to close and wait until it confirms Closed so we never delete live DB files.
        val closedUpdate = coroutineScope {
            val closed = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(closeTimeoutMs) {
                    transport.updates.first { u ->
                        u is TdApi.UpdateAuthorizationState && u.authorizationState is TdApi.AuthorizationStateClosed
                    }
                }
            }
            try {
                transport.sendRequest(TdApi.Close())
            } catch (e: CancellationException) {
                closed.cancel()
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "TDLib close failed during reset (${e.javaClass.simpleName})")
            }
            closed.await()
        }

        if (closedUpdate == null) {
            // TDLib did not confirm closure within the timeout; abort rather than corrupting live files.
            started = false
            paramsSent = false
            _state.emit(
                AuthState.Failed(
                    str(
                        R.string.auth_error_reset_timeout,
                        "Could not close Telegram cleanly before resetting. Try again.",
                    ),
                    canReset = true,
                ),
            )
            return
        }

        transport.close()

        val deletedAll = withContext(ioDispatcher) {
            deleteTdlibDirectories()
        }
        if (!deletedAll) {
            started = false
            paramsSent = false
            _state.emit(
                AuthState.Failed(
                    str(
                        R.string.auth_error_reset_delete_failed,
                        "Could not remove local Telegram files. Try again.",
                    ),
                    canReset = true,
                ),
            )
            return
        }

        withContext(ioDispatcher) {
            keyStore.clear()
        }
        clearAccountSessionData()

        paramsSent = false
        started = false
        consecutiveRestarts = 0
        loggingOut = false
        startLocked()
    }

    // ---- Storage & account helpers ------------------------------------------

    /**
     * Resolves TDLib's directories under `noBackupFilesDir` (excluded from Android backup and D2D
     * transfer), migrating an existing installation from `filesDir` once if needed.
     */
    private fun prepareStorageDirs(): Pair<File, File> {
        val targetRoot = tdlibRootDir()
        val legacyRoot = context.filesDir
        val dbDir = migrateDirIfNeeded(File(legacyRoot, TDLIB_DB_DIR), File(targetRoot, TDLIB_DB_DIR))
        val filesDir = migrateDirIfNeeded(File(legacyRoot, TDLIB_FILES_DIR), File(targetRoot, TDLIB_FILES_DIR))
        return dbDir to filesDir
    }

    private fun tdlibRootDir(): File = context.noBackupFilesDir ?: context.filesDir

    private fun migrateDirIfNeeded(legacy: File, target: File): File {
        val samePath = runCatching { legacy.canonicalPath == target.canonicalPath }.getOrDefault(legacy == target)
        if (!samePath && legacy.exists() && legacy.listFiles()?.isNotEmpty() == true) {
            val targetHasData = target.exists() && target.listFiles()?.isNotEmpty() == true
            if (!targetHasData) {
                target.parentFile?.mkdirs()
                if (target.exists()) target.deleteRecursively()
                if (!legacy.renameTo(target)) {
                    if (legacy.copyRecursively(target, overwrite = true)) {
                        legacy.deleteRecursively()
                    }
                }
            }
        }
        target.mkdirs()
        return target
    }

    private fun deleteTdlibDirectories(): Boolean {
        val dirs = linkedSetOf(
            File(tdlibRootDir(), TDLIB_DB_DIR),
            File(tdlibRootDir(), TDLIB_FILES_DIR),
            File(context.filesDir, TDLIB_DB_DIR),
            File(context.filesDir, TDLIB_FILES_DIR),
        )
        var allDeleted = true
        for (dir in dirs) {
            if (dir.exists()) {
                val ok = dir.deleteRecursively()
                if (!ok || dir.exists()) allDeleted = false
            }
        }
        return allDeleted
    }

    /** If a different Telegram user signed in, wipe previous account's Room rows and channel ids. */
    private suspend fun clearStaleDataOnAccountSwitch() {
        val currentUserId = try {
            withTimeoutOrNull(ACCOUNT_CHECK_TIMEOUT_MS) {
                transport.sendRequest(TdApi.GetMe()).id
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return
        if (currentUserId == 0L) return

        val previousUserId = withContext(ioDispatcher) { loadLastUserId() }
        if (previousUserId != 0L && previousUserId != currentUserId) {
            runCatching { accountDataCleaner.clearAccountData() }
                .onFailure { Log.w(TAG, "Could not clear previous account data (${it.javaClass.simpleName})") }
        }
        withContext(ioDispatcher) { saveLastUserId(currentUserId) }
    }

    private suspend fun clearAccountSessionData() {
        withContext(ioDispatcher) { clearLastUserId() }
        runCatching { accountDataCleaner.clearAccountData() }
            .onFailure { Log.w(TAG, "Could not clear account data (${it.javaClass.simpleName})") }
    }

    private fun sessionPrefs() = runCatching {
        context.getSharedPreferences(PREFS_ACCOUNT_SESSION, Context.MODE_PRIVATE)
    }.getOrNull()

    private fun loadLastUserId(): Long = sessionPrefs()?.getLong(KEY_LAST_USER_ID, 0L) ?: 0L

    private fun saveLastUserId(userId: Long) {
        sessionPrefs()?.edit()?.putLong(KEY_LAST_USER_ID, userId)?.commit()
    }

    private fun clearLastUserId() {
        sessionPrefs()?.edit()?.remove(KEY_LAST_USER_ID)?.commit()
    }

    private fun str(@StringRes resId: Int, fallback: String, vararg args: Any): String {
        return try {
            val resolved = if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
            resolved.takeIf { !it.isNullOrBlank() } ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    private companion object {
        const val TAG = "AuthService"
        const val TDLIB_DB_DIR = "tdlib"
        const val TDLIB_FILES_DIR = "tdlib_files"
        const val PREFS_ACCOUNT_SESSION = "auth_account_session"
        const val KEY_LAST_USER_ID = "last_user_id"
        const val CLOSE_TIMEOUT_MS = 10_000L
        const val INTERACTIVE_TIMEOUT_MS = 30_000L
        const val ACCOUNT_CHECK_TIMEOUT_MS = 5_000L
        const val MAX_CONSECUTIVE_RESTARTS = 5
        const val MAX_RESTART_BACKOFF_MS = 16_000L
    }
}
