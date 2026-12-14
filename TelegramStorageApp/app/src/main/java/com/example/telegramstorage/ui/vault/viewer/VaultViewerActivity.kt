package com.example.telegramstorage.ui.vault.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.ui.viewer.ZoomImageView
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultRoutes
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.VaultTempFiles
import com.example.telegramstorage.vault.finishWhenVaultLeavesUnlocked
import com.example.telegramstorage.vault.secureVaultWindow
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

@AndroidEntryPoint
class VaultViewerActivity : AppCompatActivity() {
    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var store: VaultStore
    @Inject lateinit var fileService: VaultFileService
    @Inject lateinit var tempFiles: VaultTempFiles

    private lateinit var root: FrameLayout
    private var bitmap: Bitmap? = null
    private var video: VideoView? = null
    private var loadJob: Job? = null

    private sealed class Loaded {
        data class Image(val bitmap: Bitmap) : Loaded()
        data class Pdf(val bitmap: Bitmap) : Loaded()
        data class Video(val file: File) : Loaded()
        data object Unsupported : Loaded()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureVaultWindow()
        if (keyManager.state.value != VaultLockState.UNLOCKED) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        finishWhenVaultLeavesUnlocked(keyManager)
        val id = intent.getStringExtra(VaultRoutes.EXTRA_ENTRY_ID)
        if (id.isNullOrBlank()) { finish(); return }
        loadJob = lifecycleScope.launch { loadEntry(id) }
    }

    private suspend fun loadEntry(id: String) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val entry = store.get(id) ?: throw IllegalArgumentException("Missing entry")
                fileService.openDecrypted(id).use { input ->
                    when (entry.category) {
                        FileCategory.IMAGES -> {
                            val bytes = input.readBytesCancellable()
                            try {
                                val decoded = decodeBoundedBitmap(bytes, MAX_IMAGE_DIM)
                                    ?: throw IllegalArgumentException("Unsupported image")
                                Loaded.Image(decoded)
                            } finally {
                                bytes.fill(0)
                            }
                        }
                        FileCategory.PDFS -> {
                            Loaded.Pdf(renderFirstPdfPageInMemoryOrTemp(input))
                        }
                        FileCategory.VIDEOS -> {
                            val file = tempFiles.newTempFile("vaultvid")
                            try {
                                input.copyToCancellable(file)
                                Loaded.Video(file)
                            } catch (failure: Throwable) {
                                tempFiles.wipeAll()
                                throw failure
                            }
                        }
                        else -> Loaded.Unsupported
                    }
                }
            }
            when (loaded) {
                is Loaded.Image -> showBitmap(loaded.bitmap, "Protected image")
                is Loaded.Pdf -> showBitmap(loaded.bitmap, "Protected PDF, first page")
                is Loaded.Video -> {
                    video = VideoView(this).also { view ->
                        // Centred: a VideoView keeps the video's shape and would otherwise sit at the top.
                        root.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                        view.setVideoPath(loaded.file.absolutePath)
                        view.setOnPreparedListener { player -> player.isLooping = false; view.start() }
                    }
                }
                Loaded.Unsupported -> showMessage("Preview is not available for this file type.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: VaultTamperException) {
            showMessage("Security check failed. This file may have been changed or damaged.")
        } catch (_: OutOfMemoryError) {
            showMessage("This file is too large to preview on this device.")
        } catch (_: Exception) {
            showMessage("This protected file could not be opened.")
        }
    }

    private fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun showBitmap(value: Bitmap, description: String) {
        bitmap = value
        root.addView(ZoomImageView(this).apply {
            setImageBitmap(value)
            adjustViewBounds = true
            contentDescription = description
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private suspend fun renderFirstPdfPageInMemoryOrTemp(input: java.io.InputStream): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val memfd = runCatching { Os.memfd_create("vaultpdf", 0) }.getOrNull()
            if (memfd != null) {
                try {
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    try {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            var off = 0
                            while (off < count) {
                                val written = Os.write(memfd, buffer, off, count - off)
                                if (written <= 0) throw java.io.IOException("Failed writing in-memory PDF preview")
                                off += written
                            }
                        }
                    } finally {
                        buffer.fill(0)
                    }
                    Os.lseek(memfd, 0L, OsConstants.SEEK_SET)
                    ParcelFileDescriptor.dup(memfd).use { pfd ->
                        return renderFirstPdfPage(pfd)
                    }
                } finally {
                    runCatching { Os.ftruncate(memfd, 0L) }
                    runCatching { Os.close(memfd) }
                }
            }
        }
        val file = tempFiles.newTempFile("vaultpdf")
        return try {
            input.copyToCancellable(file)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                renderFirstPdfPage(pfd)
            }
        } finally {
            // Erase immediately after rendering the first page so plaintext PDF does not sit on disk.
            tempFiles.wipeAll()
        }
    }

    private fun renderFirstPdfPage(descriptor: ParcelFileDescriptor): Bitmap {
        android.graphics.pdf.PdfRenderer(descriptor).use { renderer ->
            require(renderer.pageCount > 0) { "Empty PDF" }
            renderer.openPage(0).use { page ->
                val rawW = (page.width * 2).coerceAtLeast(1)
                val rawH = (page.height * 2).coerceAtLeast(1)
                val scale = minOf(1f, MAX_PDF_DIM.toFloat() / maxOf(rawW, rawH))
                val targetW = (rawW * scale).toInt().coerceAtLeast(1)
                val targetH = (rawH * scale).toInt().coerceAtLeast(1)
                val pageBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                pageBitmap.eraseColor(Color.WHITE)
                page.render(pageBitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return pageBitmap
            }
        }
    }

    private suspend fun java.io.InputStream.readBytesCancellable(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            buffer.fill(0)
        }
    }

    private suspend fun java.io.InputStream.copyToCancellable(file: File) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        try {
            FileOutputStream(file).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        } finally {
            buffer.fill(0)
        }
    }

    private fun showMessage(message: String) {
        root.removeAllViews()
        root.addView(TextView(this).apply {
            text = message
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(28, 24, 28, 24)
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun wipeTempAsync() {
        val cleaner = tempFiles
        wipeScope.launch { runCatching { cleaner.wipeAll() } }
    }

    override fun onStop() {
        if (::root.isInitialized) {
            loadJob?.cancel()
            loadJob = null
            video?.stopPlayback()
            video = null
            bitmap?.recycle()
            bitmap = null
            if (!isChangingConfigurations) {
                root.removeAllViews()
                root.addView(TextView(this).apply {
                    text = "Vault locked"
                    setTextColor(Color.WHITE)
                    textSize = 20f
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
                keyManager.lock()
            }
            wipeTempAsync()
        }
        super.onStop()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        video?.stopPlayback()
        bitmap?.recycle()
        bitmap = null
        wipeTempAsync()
        super.onDestroy()
    }

    private companion object {
        const val MAX_IMAGE_DIM = 4096
        const val MAX_PDF_DIM = 2560
        val wipeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
