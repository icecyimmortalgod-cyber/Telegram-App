package com.example.telegramstorage.vault.panic

import android.content.Context
import com.example.telegramstorage.vault.VaultTempFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real [VaultTempFiles]: the only place decrypted data may touch disk. Files live in a private
 * folder inside the app cache. When the singleton is first created it wipes anything left over
 * from a previous run (crash, force-stop) on a background daemon thread so process start never
 * blocks the main thread; [newTempFile] joins that startup wipe before handing out a fresh file.
 */
@Singleton
class VaultTempFilesImpl @Inject constructor(
    @ApplicationContext context: Context,
) : VaultTempFiles {

    private val tempDir = SecureTempDir(File(context.cacheDir, DIR_NAME))

    private val startupWipe: Thread = Thread(
        { runCatching { tempDir.wipeAll() } },
        "vault-tmp-startup-wipe",
    ).apply {
        isDaemon = true
        start()
    }

    override fun newTempFile(prefix: String): File {
        awaitStartupWipe()
        return tempDir.newFile(prefix)
    }

    override fun wipeAll() {
        awaitStartupWipe()
        tempDir.wipeAll()
    }

    private fun awaitStartupWipe() {
        if (Thread.currentThread() === startupWipe) return
        try {
            startupWipe.join(STARTUP_WIPE_JOIN_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val DIR_NAME = "vault_temp"
        const val STARTUP_WIPE_JOIN_MS = 10_000L
    }
}
