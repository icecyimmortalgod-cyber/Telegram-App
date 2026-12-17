package com.example.telegramstorage.ui.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.TelegramStream
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ActivityViewerBinding
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.ui.displayText
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen viewer for a photo (pinch/double-tap zoom) or a video.
 * Photos are downloaded into TDLib's cache (not to Downloads) first. Videos stream: playback
 * starts after the first part arrives and the rest keeps loading while it plays; seeking jumps
 * straight to that part. Leaving the screen stops any download that is still running.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class ViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityViewerBinding
    private var player: ExoPlayer? = null
    private var stream: TelegramStream? = null

    /** True once the full-quality photo is on screen, so a late preview never replaces it. */
    private var fullImageShown = false

    /** Photo whose downloaded copy is deleted 60 s after this screen closes (local copy only). */
    private var viewedPhotoId: Long? = null
    @Inject lateinit var repository: TelegramRepository
    @Inject lateinit var thumbnailLoader: ThumbnailLoader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        binding.viewerToolbar.setNavigationOnClickListener { finish() }

        val id = intent.getLongExtra("file_id", -1L)
        lifecycleScope.launch {
            val file = repository.findByIdOrTrashed(id)
            if (file == null) {
                finish()
                return@launch
            }
            binding.viewerToolbar.title = file.fileName
            binding.viewerImage.contentDescription = file.fileName
            if (file.category != FileCategory.VIDEOS) {
                viewedPhotoId = file.id
                repository.markViewed(file.id) // cancels a pending delete if it was just opened again
            }
            show(file)
        }
    }

    private fun showError(message: String, actionLabel: Int, action: () -> Unit) {
        binding.viewerErrorText.text = message
        binding.viewerErrorAction.setText(actionLabel)
        binding.viewerErrorAction.setOnClickListener { action() }
        binding.viewerError.visibility = View.VISIBLE
        // Nothing underneath should compete with the message.
        binding.viewerImage.visibility = View.GONE
        binding.viewerVideo.visibility = View.GONE
    }

    private suspend fun show(file: TelegramFile) {
        val isVideo = file.category == FileCategory.VIDEOS
        fullImageShown = false
        if (!isVideo) {
            // Show the best thing we already have right away: the grid's sharp preview if it is in memory,
            // otherwise the tiny inline one. The ~40 px inline preview is what looked blurred.
            (thumbnailLoader.cached(file) ?: thumbnailLoader.mini(file))?.let { binding.viewerImage.setImageBitmap(it) }
            // While the original downloads, swap in the sharper preview as soon as it is ready.
            lifecycleScope.launch {
                val sharper = try {
                    thumbnailLoader.load(file, PLACEHOLDER_SIDE)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (sharper != null && !fullImageShown) binding.viewerImage.setImageBitmap(sharper)
            }
        }
        binding.viewerError.visibility = View.GONE
        binding.viewerImage.visibility = View.VISIBLE
        binding.viewerProgress.visibility = View.VISIBLE
        try {
            val location = repository.fetchForViewing(file) { percent ->
                // Called from a background thread.
                binding.viewerProgress.post {
                    binding.viewerProgress.isIndeterminate = false
                    binding.viewerProgress.setProgressCompat(percent, true)
                }
            }
            binding.viewerProgress.visibility = View.GONE
            if (isVideo) startVideo(file) else showImage(location)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            binding.viewerProgress.visibility = View.GONE
            showError(getString(R.string.viewer_failed, e.displayText().resolve(this)), R.string.viewer_try_again) {
                lifecycleScope.launch { show(file) }
            }
        }
    }

    private suspend fun showImage(location: String) {
        val metrics = resources.displayMetrics
        // Twice the screen, so a pinch-zoom still has real detail (capped to keep memory in check).
        val target = (maxOf(metrics.widthPixels, metrics.heightPixels) * 2).coerceAtMost(MAX_DECODE_SIDE)
        val bitmap = withContext(Dispatchers.IO) { decode(location, target) }
        if (bitmap != null) {
            fullImageShown = true
            binding.viewerImage.setImageBitmap(bitmap)
        } else showError(getString(R.string.viewer_cannot_show), R.string.cd_back) { finish() }
    }

    /** Decodes [location] no larger than about [targetSide] px on its longest side, upright. */
    private fun decode(location: String, targetSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(location)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = open(location)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val degrees = exifDegrees(location)
        if (degrees == 0) return bmp
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

    /** EXIF rotation, read from a stream so it also works for a saved copy (content:// in Downloads) on API 23. */
    private fun exifDegrees(location: String): Int {
        return try {
            val orientation = open(location)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: return 0
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (e: Exception) {
            0
        }
    }

    private fun open(location: String) = repository.openLocal(location)

    /** Plays a video: from the phone if it is already complete there, otherwise streamed from Telegram. */
    private suspend fun startVideo(file: TelegramFile) {
        binding.viewerImage.visibility = View.GONE
        binding.viewerVideo.visibility = View.VISIBLE

        val dataSourceFactory = DefaultDataSource.Factory(this)
        val mediaSourceFactory = ProgressiveMediaSource.Factory(dataSourceFactory)

        val exoPlayer = ExoPlayer.Builder(this).build().also { exoPlayer ->
            binding.viewerVideo.player = exoPlayer
            exoPlayer.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    showError(getString(R.string.viewer_cannot_play), R.string.cd_back) { finish() }
                }
            })
        }
        player = exoPlayer

        val location = repository.fetchForViewing(file)
        val uri = if (location.startsWith("content://") || location.startsWith("http://") || location.startsWith("https://")) {
            Uri.parse(location)
        } else {
            Uri.fromFile(File(location))
        }
        exoPlayer.setMediaSource(mediaSourceFactory.createMediaSource(MediaItem.fromUri(uri)))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    /** Stops the background download first (it may be holding the player's loader), then frees the player. */
    private fun releaseVideo() {
        stream?.let { s -> Thread({ s.close() }, "video-stream-close").start() }
        stream = null
        binding.viewerVideo.player = null
        player?.release()
        player = null
    }

    override fun onPause() {
        player?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        viewedPhotoId?.let { repository.scheduleViewedCopyDiscard(it) }
        releaseVideo()
        super.onDestroy()
    }

    private companion object {
        /** Longest side of the preview shown while the original is still downloading. */
        const val PLACEHOLDER_SIDE = 1024

        /** Upper limit for the decoded photo (about 28 MB as a bitmap at 4:3). */
        const val MAX_DECODE_SIDE = 3072
    }
}
