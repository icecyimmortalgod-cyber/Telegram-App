package com.example.telegramstorage.api

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Scripts TDLib's login steps through [FakeTdTransport] and checks [AuthState]s, races, and recovery. */
class AuthServiceTest {

    private class FakeKeys : DatabaseKeys {
        var stored: ByteArray? = null
        var pending: ByteArray? = null
        var loadError: Exception? = null
        var saveError: Exception? = null
        var cleared = false
        var generatedCount = AtomicInteger(0)
        private var counter = 0

        override fun generate(): ByteArray {
            generatedCount.incrementAndGet()
            val seed = ++counter
            return ByteArray(32) { (seed + it).toByte() }
        }

        override fun load(): ByteArray? {
            loadError?.let { throw it }
            return stored
        }

        override fun save(key: ByteArray) {
            saveError?.let { throw it }
            stored = key
        }

        override fun savePending(key: ByteArray) {
            pending = key
        }

        override fun loadPending(): ByteArray? = pending

        override fun clearPending() {
            pending = null
        }

        override fun clear() {
            cleared = true
            stored = null
            pending = null
        }
    }

    private class FakeCredentials : ApiCredentials {
        var stored: ApiCredentials.Credentials? = null
        var cleared = false
        override fun load() = stored
        override fun save(apiId: Int, apiHash: String) {
            stored = ApiCredentials.Credentials(apiId, apiHash)
        }
        override fun clear() {
            cleared = true
            stored = null
        }
    }

    private class FakeAccountDataCleaner : AccountDataCleaner {
        val clearCalls = AtomicInteger(0)
        override suspend fun clearAccountData() {
            clearCalls.incrementAndGet()
        }
    }

    private class TestContext(
        private val legacyDir: File,
        private val noBackupDir: File = legacyDir,
    ) : ContextWrapper(null) {
        override fun getFilesDir(): File = legacyDir
        override fun getNoBackupFilesDir(): File = noBackupDir
    }

    private val td = FakeTdTransport()
    private val keys = FakeKeys()
    private val creds = FakeCredentials()
    private val accountCleaner = FakeAccountDataCleaner()
    private val states = CopyOnWriteArrayList<AuthState>()
    private val errors = CopyOnWriteArrayList<String>()
    private lateinit var filesDir: File
    private lateinit var noBackupDir: File
    private lateinit var scope: CoroutineScope
    private lateinit var service: AuthService

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("auth-test-files").toFile()
        noBackupDir = Files.createTempDirectory("auth-test-nobackup").toFile()
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        service = buildService()
    }

    private fun buildService(
        closeTimeoutMs: Long = 500L,
        requestTimeoutMs: Long = 2_000L,
        restartBackoffMs: (Int) -> Long = { 5L },
    ): AuthService {
        states.clear()
        errors.clear()
        return AuthService(
            transport = td,
            context = TestContext(filesDir, noBackupDir) as Context,
            keyStore = keys,
            credentials = creds,
            scope = scope,
            accountDataCleaner = accountCleaner,
            ioDispatcher = Dispatchers.Default,
            closeTimeoutMs = closeTimeoutMs,
            requestTimeoutMs = requestTimeoutMs,
            restartBackoffMs = restartBackoffMs,
            appVersion = "1.4.2",
        ).also { s ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) { s.state.collect { states += it } }
            scope.launch(start = CoroutineStart.UNDISPATCHED) { s.errors.collect { errors += it } }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        filesDir.deleteRecursively()
        noBackupDir.deleteRecursively()
    }

    private fun tdlibIsAt(state: TdApi.AuthorizationState) {
        td.respond(TdApi.GetAuthorizationState::class.java, state)
    }

    private fun push(state: TdApi.AuthorizationState) {
        td.emitUpdate(TdApi.UpdateAuthorizationState(state))
    }

    private suspend fun waitUntil(cond: () -> Boolean) = withTimeout(5_000) { while (!cond()) delay(2) }

    /** Starts the service and waits until its update collector is listening. */
    private suspend fun startService() {
        service.start()
        waitUntil { td.updateSubscribers > 0 }
    }

    private suspend fun awaitState(expected: AuthState) = waitUntil { expected in states }

    // ---- first launch & races --------------------------------------------

    @Test
    fun withoutSavedCredentialsTheAppAsksForThem() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())
        startService()
        awaitState(AuthState.NeedsApiCredentials)
        assertTrue(td.requestsOfType<TdApi.SetTdlibParameters>().isEmpty())
    }

    @Test
    fun savedCredentialsStartTdlibWithAFreshDatabaseKeyInNoBackupDir() = runBlocking {
        creds.stored = ApiCredentials.Credentials(123, " abc ")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())
        startService()
        waitUntil { td.requestsOfType<TdApi.SetTdlibParameters>().isNotEmpty() }

        val params = td.requestsOfType<TdApi.SetTdlibParameters>().single()
        assertEquals(123, params.apiId)
        assertEquals("abc", params.apiHash)
        assertEquals("1.4.2", params.applicationVersion)
        assertTrue(params.databaseDirectory.startsWith(noBackupDir.absolutePath))
        assertTrue(params.databaseDirectory.endsWith("tdlib"))
        assertEquals(32, params.databaseEncryptionKey.size)
        assertArrayEquals("the key sent to TDLib is the one that was saved", params.databaseEncryptionKey, keys.stored)
        assertEquals("api credentials stay saved", "abc", creds.stored?.apiHash)
    }

    @Test
    fun concurrentWaitTdlibParametersDoesNotSendDuplicateParamsOrWipeCredentials() = runBlocking {
        creds.stored = ApiCredentials.Credentials(123, "0123456789abcdef0123456789abcdef")
        val releaseParams = CompletableDeferred<Unit>()
        td.onAsync(TdApi.SetTdlibParameters::class.java) { _, onResult, _ ->
            scope.launch {
                releaseParams.await()
                onResult(TdApi.Ok())
            }
        }
        td.on(TdApi.GetAuthorizationState::class.java) {
            // Simulate TDLib pushing WaitTdlibParameters simultaneously with GetAuthorizationState.
            push(TdApi.AuthorizationStateWaitTdlibParameters())
            TdApi.AuthorizationStateWaitTdlibParameters()
        }

        val startJob = launch { service.start() }
        waitUntil { td.requestsOfType<TdApi.SetTdlibParameters>().size == 1 }
        // Push another duplicate WaitTdlibParameters while SetTdlibParameters is still in flight.
        push(TdApi.AuthorizationStateWaitTdlibParameters())
        delay(30)
        releaseParams.complete(Unit)
        startJob.join()

        assertEquals("only one SetTdlibParameters sent", 1, td.requestsOfType<TdApi.SetTdlibParameters>().size)
        assertEquals("only one key generated", 1, keys.generatedCount.get())
        assertFalse("valid credentials must not be cleared", creds.cleared)
        assertNotNull(creds.stored)
    }

    @Test
    fun nonCredentialErrorOnSetTdlibParametersKeepsSavedCredentials() = runBlocking {
        creds.stored = ApiCredentials.Credentials(123, "0123456789abcdef0123456789abcdef")
        td.fail(TdApi.SetTdlibParameters::class.java, TdError(500, "Unexpected internal error"))
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        awaitState(AuthState.Failed("Unexpected internal error", canReset = false))

        assertFalse("non-credential failure must not clear valid credentials", creds.cleared)
        assertNotNull(creds.stored)
    }

    @Test
    fun databaseKeyProblemFromSetTdlibParametersOffersResetWithoutClearingCredentials() = runBlocking {
        creds.stored = ApiCredentials.Credentials(123, "0123456789abcdef0123456789abcdef")
        keys.stored = ByteArray(32) { 1 }
        td.fail(TdApi.SetTdlibParameters::class.java, TdError(400, "Wrong encryption key"))
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        awaitState(AuthState.Failed("Wrong encryption key", canReset = true))

        assertFalse("credentials stay saved when DB key is wrong", creds.cleared)
        assertNotNull(creds.stored)
    }

    @Test
    fun keystoreWriteFailureEmitsFailedWithResetNotNeedsApiCredentials() = runBlocking {
        creds.stored = ApiCredentials.Credentials(123, "0123456789abcdef0123456789abcdef")
        keys.saveError = IOException("disk full")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        waitUntil { states.any { it is AuthState.Failed && it.canReset } }

        assertFalse(AuthState.NeedsApiCredentials in states)
        assertFalse(creds.cleared)
    }

    @Test
    fun migratesLegacyFilesDirToNoBackupFilesDir() = runBlocking {
        val legacyBinlog = File(filesDir, "tdlib").apply { mkdirs() }.resolve("td.binlog")
        legacyBinlog.writeText("existing-db")
        creds.stored = ApiCredentials.Credentials(1, "h")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        waitUntil { td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().isNotEmpty() }

        val migratedBinlog = File(noBackupDir, "tdlib/td.binlog")
        assertTrue("legacy DB moved into noBackupFilesDir", migratedBinlog.exists())
        assertEquals("existing-db", migratedBinlog.readText())
    }

    @Test
    fun anUnencryptedDatabaseFromAnOlderBuildIsOpenedThenEncrypted() = runBlocking {
        File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").writeText("old data")
        creds.stored = ApiCredentials.Credentials(1, "h")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())
        startService()
        waitUntil { td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().isNotEmpty() }

        assertEquals("opened with the empty key", 0, td.requestsOfType<TdApi.SetTdlibParameters>().single().databaseEncryptionKey.size)
        val newKey = td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().single().newEncryptionKey
        assertArrayEquals(newKey, keys.stored)
        assertNull("pending key cleared after promotion", keys.pending)
    }

    @Test
    fun legacyEncryptionCrashAfterTdlibReencryptRecoversPendingKeyOnNextLaunch() = runBlocking {
        File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").writeText("old data")
        creds.stored = ApiCredentials.Credentials(1, "h")
        keys.saveError = IOException("crash before primary save")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        waitUntil { td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().isNotEmpty() }
        val stagedKey = td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().single().newEncryptionKey
        assertArrayEquals("staged key survives failed primary save", stagedKey, keys.pending)
        assertNull(keys.stored)

        // Next launch: storage recovers, primary is still null, pending is present.
        keys.saveError = null
        val secondService = buildService()
        secondService.start()
        waitUntil { td.requestsOfType<TdApi.SetTdlibParameters>().size == 2 }

        assertArrayEquals(
            "second launch opens DB with staged pending key",
            stagedKey,
            td.requestsOfType<TdApi.SetTdlibParameters>().last().databaseEncryptionKey,
        )
        assertArrayEquals("pending key promoted to primary", stagedKey, keys.stored)
        assertNull("pending slot cleared", keys.pending)
    }

    @Test
    fun legacyEncryptionCrashBeforeTdlibReencryptFallsBackToEmptyKey() = runBlocking {
        File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").writeText("old data")
        creds.stored = ApiCredentials.Credentials(1, "h")
        keys.pending = ByteArray(32) { 9 }
        var attempts = 0
        td.on(TdApi.SetTdlibParameters::class.java) { req ->
            attempts++
            if (req.databaseEncryptionKey.isNotEmpty()) {
                throw TdError(400, "Wrong encryption key")
            }
            TdApi.Ok()
        }
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())

        startService()
        waitUntil { td.requestsOfType<TdApi.SetDatabaseEncryptionKey>().isNotEmpty() }

        assertEquals("tried pending key then fell back to empty key", 2, attempts)
        assertNotNull("new key saved after fallback encryption", keys.stored)
        assertNull("stale pending key cleared", keys.pending)
    }

    @Test
    fun aLostDatabaseKeyOffersAResetAndDoesNotStartTdlib() = runBlocking {
        keys.loadError = KeyLostException("key gone")
        creds.stored = ApiCredentials.Credentials(1, "h")
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())
        startService()
        awaitState(AuthState.Failed("key gone", canReset = true))
        assertTrue(td.requestsOfType<TdApi.SetTdlibParameters>().isEmpty())
    }

    @Test
    fun rejectedCredentialsAreForgottenSoTheAppDoesNotLoopOnThem() = runBlocking {
        creds.stored = ApiCredentials.Credentials(1, "bad")
        td.fail(TdApi.SetTdlibParameters::class.java, TdError(400, "API_ID_INVALID"))
        tdlibIsAt(TdApi.AuthorizationStateWaitTdlibParameters())
        startService()
        awaitState(AuthState.NeedsApiCredentials)

        assertTrue(creds.cleared)
        assertNull(creds.stored)
        waitUntil { errors.isNotEmpty() }
        assertEquals("API_ID_INVALID", errors.first())
    }

    @Test
    fun apiIdInvalidAtSubmitPhoneClearsCredentialsAndReturnsToNeedsApiCredentials() = runBlocking {
        creds.stored = ApiCredentials.Credentials(1, "0123456789abcdef0123456789abcdef")
        var phase = 0
        td.on(TdApi.GetAuthorizationState::class.java) {
            if (phase == 0) TdApi.AuthorizationStateWaitPhoneNumber()
            else TdApi.AuthorizationStateWaitTdlibParameters()
        }
        td.fail(TdApi.SetAuthenticationPhoneNumber::class.java, TdError(400, "API_ID_INVALID"))
        td.on(TdApi.Close::class.java) {
            phase = 1
            push(TdApi.AuthorizationStateClosed())
            TdApi.Ok()
        }

        startService()
        awaitState(AuthState.WaitPhone)

        service.submitPhone("+919876543210")

        awaitState(AuthState.NeedsApiCredentials)
        assertTrue("bad credentials cleared", creds.cleared)
        assertNull(creds.stored)
        assertEquals(1, td.requestsOfType<TdApi.Close>().size)
        waitUntil { errors.isNotEmpty() }
        assertTrue(errors.first().contains("Invalid API ID"))
    }

    @Test
    fun getAuthorizationStateFailureEmitsFailedAndRetryRecovers() = runBlocking {
        td.fail(TdApi.GetAuthorizationState::class.java, TdError(-1, "Native init failed"))
        service.start()
        awaitState(AuthState.Failed("Native init failed", canReset = false))

        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        service.retry()
        awaitState(AuthState.WaitPhone)
    }

    @Test
    fun cancellingStartCallerDoesNotKillCollectorOrEmitFailed() = runBlocking {
        val releaseGetState = CompletableDeferred<Unit>()
        td.onAsync(TdApi.GetAuthorizationState::class.java) { _, onResult, _ ->
            scope.launch {
                releaseGetState.await()
                onResult(TdApi.AuthorizationStateWaitPhoneNumber())
            }
        }

        val caller = launch(Dispatchers.Default) { service.start() }
        waitUntil { td.requestsOfType<TdApi.GetAuthorizationState>().isNotEmpty() }
        caller.cancel()
        caller.join()

        releaseGetState.complete(Unit)
        awaitState(AuthState.WaitPhone)
        assertTrue("no Failed state emitted on caller cancel", states.none { it is AuthState.Failed })
    }

    // ---- phone, code, two-step password ----------------------------------

    @Test
    fun phoneCodeAndPasswordLoginReachesReady() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        startService()
        awaitState(AuthState.WaitPhone)

        service.submitPhone(" +91 98765-43210 ")
        assertEquals("+919876543210", td.requestsOfType<TdApi.SetAuthenticationPhoneNumber>().single().phoneNumber)

        push(TdApi.AuthorizationStateWaitCode().also { it.codeInfo = TdApi.AuthenticationCodeInfo().also { c -> c.phoneNumber = "+919876543210" } })
        awaitState(AuthState.WaitCode("+919876543210"))
        service.submitCode(" 12345 ")
        assertEquals("12345", td.requestsOfType<TdApi.CheckAuthenticationCode>().single().code)

        push(TdApi.AuthorizationStateWaitPassword().also { it.passwordHint = "pet" })
        awaitState(AuthState.WaitPassword("pet"))
        service.submitPassword("secret")
        assertEquals("secret", td.requestsOfType<TdApi.CheckAuthenticationPassword>().single().password)

        push(TdApi.AuthorizationStateReady())
        awaitState(AuthState.Ready)
        assertEquals(
            listOf(AuthState.WaitPhone, AuthState.WaitCode("+919876543210"), AuthState.WaitPassword("pet"), AuthState.Ready),
            states.toList(),
        )
    }

    @Test
    fun resendCodeAndChangePhoneActionsSendExpectedTdlibRequests() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitCode().also { it.codeInfo = TdApi.AuthenticationCodeInfo() })
        td.on(TdApi.Close::class.java) {
            tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
            push(TdApi.AuthorizationStateClosed())
            TdApi.Ok()
        }
        startService()
        awaitState(AuthState.WaitCode(null))

        assertTrue(service.resendCode())
        assertEquals(1, td.requestsOfType<TdApi.ResendAuthenticationCode>().size)

        service.changePhoneNumber()
        awaitState(AuthState.WaitPhone)
    }

    @Test
    fun aWrongCodeShowsAMessageAndStaysOnTheCodeStep() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitCode().also { it.codeInfo = TdApi.AuthenticationCodeInfo() })
        startService()
        awaitState(AuthState.WaitCode(null))
        td.fail(TdApi.CheckAuthenticationCode::class.java, TdError(400, "PHONE_CODE_INVALID"))

        service.submitCode("00000")

        waitUntil { errors.isNotEmpty() }
        assertEquals("Wrong code.", errors.single())
        assertEquals(listOf<AuthState>(AuthState.WaitCode(null)), states.toList())
    }

    @Test
    fun aWrongTwoStepPasswordShowsAMessage() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitPassword())
        startService()
        awaitState(AuthState.WaitPassword(null))
        td.fail(TdApi.CheckAuthenticationPassword::class.java, TdError(400, "PASSWORD_HASH_INVALID"))

        service.submitPassword("nope")

        waitUntil { errors.isNotEmpty() }
        assertEquals("Wrong 2-step verification password.", errors.single())
    }

    @Test
    fun tooManyPhoneAttemptsGetsAReadableMessage() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        startService()
        awaitState(AuthState.WaitPhone)
        td.fail(TdApi.SetAuthenticationPhoneNumber::class.java, TdError(429, "Too Many Requests: PHONE_NUMBER_FLOOD"))

        service.submitPhone("+919876543210")

        waitUntil { errors.isNotEmpty() }
        assertTrue(errors.single().startsWith("Too many attempts"))
    }

    // ---- close, log out, reset, backoff -----------------------------------

    @Test
    fun whenTdlibClosesAFreshClientIsStartedAndLoginBeginsAgain() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        startService()
        awaitState(AuthState.WaitPhone)

        push(TdApi.AuthorizationStateClosed())

        waitUntil { states.toList() == listOf(AuthState.WaitPhone, AuthState.Closed, AuthState.WaitPhone) }
        assertTrue("the dead client was dropped", td.closed)
        assertEquals(2, td.requestsOfType<TdApi.GetAuthorizationState>().size)
    }

    @Test
    fun repeatedClosedStatesStopAfterRestartLimitWithFailed() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateClosed())
        startService()

        waitUntil { states.any { it is AuthState.Failed && !it.canReset } }
        val getStateCalls = td.requestsOfType<TdApi.GetAuthorizationState>().size
        delay(50)
        assertEquals("no infinite restart loop after cap", getStateCalls, td.requestsOfType<TdApi.GetAuthorizationState>().size)
    }

    @Test
    fun logOutClearsPerAccountDataWhenClosed() = runBlocking {
        tdlibIsAt(TdApi.AuthorizationStateReady())
        td.on(TdApi.LogOut::class.java) {
            push(TdApi.AuthorizationStateLoggingOut())
            tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
            push(TdApi.AuthorizationStateClosed())
            TdApi.Ok()
        }
        startService()
        awaitState(AuthState.Ready)

        service.logOut()
        awaitState(AuthState.WaitPhone)

        assertTrue("account data cleared on logout", accountCleaner.clearCalls.get() >= 1)
    }

    @Test
    fun resettingLocalDataClosesTdlibDeletesItsFilesAndForgetsTheKey() = runBlocking {
        File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").writeText("x")
        File(noBackupDir, "tdlib_files").apply { mkdirs() }.resolve("cache").writeText("y")
        creds.stored = ApiCredentials.Credentials(1, "h")
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        td.on(TdApi.Close::class.java) {
            push(TdApi.AuthorizationStateClosed())
            TdApi.Ok()
        }
        startService()
        awaitState(AuthState.WaitPhone)

        service.resetLocalData()

        assertTrue(keys.cleared)
        assertFalse(File(noBackupDir, "tdlib").exists())
        assertFalse(File(noBackupDir, "tdlib_files").exists())
        assertEquals("the saved API id/hash is kept", 1, creds.stored?.apiId)
        assertTrue(td.closed)
        assertEquals(1, td.requestsOfType<TdApi.Close>().size)
        assertTrue(AuthState.Initializing in states)
        assertTrue(accountCleaner.clearCalls.get() >= 1)
    }

    @Test
    fun resetLocalDataAbortsWithoutDeletingFilesWhenTdlibDoesNotCloseInTime() = runBlocking {
        service = buildService(closeTimeoutMs = 80L)
        val binlog = File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").apply { writeText("live") }
        keys.stored = ByteArray(32) { 7 }
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        // Close never emits AuthorizationStateClosed.
        td.respond(TdApi.Close::class.java, TdApi.Ok())

        startService()
        awaitState(AuthState.WaitPhone)

        service.resetLocalData()

        waitUntil { states.any { it is AuthState.Failed && it.canReset } }
        assertTrue("live DB files must NOT be deleted after close timeout", binlog.exists())
        assertFalse("key must NOT be cleared after close timeout", keys.cleared)
    }

    @Test
    fun cancellingResetCallerStillCompletesResetAndRestoresService() = runBlocking {
        val binlog = File(noBackupDir, "tdlib").apply { mkdirs() }.resolve("td.binlog").apply { writeText("x") }
        val closeIssued = CompletableDeferred<Unit>()
        val allowClosed = CompletableDeferred<Unit>()
        tdlibIsAt(TdApi.AuthorizationStateWaitPhoneNumber())
        td.on(TdApi.Close::class.java) {
            closeIssued.complete(Unit)
            scope.launch {
                allowClosed.await()
                push(TdApi.AuthorizationStateClosed())
            }
            TdApi.Ok()
        }
        startService()
        awaitState(AuthState.WaitPhone)

        val caller = launch(Dispatchers.Default) { service.resetLocalData() }
        closeIssued.await()
        caller.cancel()
        caller.join()

        allowClosed.complete(Unit)
        waitUntil { !binlog.exists() && td.requestsOfType<TdApi.GetAuthorizationState>().size >= 2 }
        assertTrue("key cleared after reset finishes", keys.cleared)
    }
}
