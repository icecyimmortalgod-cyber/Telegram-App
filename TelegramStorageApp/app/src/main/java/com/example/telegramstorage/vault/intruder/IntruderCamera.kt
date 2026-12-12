package com.example.telegramstorage.vault.intruder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Takes one picture with the front camera, without showing a preview. Must be used from a visible
 * activity (Android only lets the foreground app use the camera). Returns JPEG bytes, or null when
 * there is no front camera, the permission is missing, or anything goes wrong.
 */
class IntruderCamera(private val activity: AppCompatActivity) {

    suspend fun capture(): ByteArray? = withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
        val provider = awaitProvider() ?: return@withTimeoutOrNull null
        val imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        try {
            if (!provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) return@withTimeoutOrNull null
            provider.bindToLifecycle(activity, CameraSelector.DEFAULT_FRONT_CAMERA, imageCapture)
            delay(SETTLE_MS) // lets auto-exposure settle so the picture is not black
            takeJpeg(imageCapture)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            runCatching { provider.unbind(imageCapture) }
        }
    }

    private suspend fun awaitProvider(): ProcessCameraProvider? = suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener(
            { cont.resume(runCatching { future.get() }.getOrNull()) },
            ContextCompat.getMainExecutor(activity),
        )
    }

    private suspend fun takeJpeg(imageCapture: ImageCapture): ByteArray? = suspendCancellableCoroutine { cont ->
        imageCapture.takePicture(
            ContextCompat.getMainExecutor(activity),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bytes = try {
                        toJpeg(image)
                    } catch (_: Exception) {
                        null
                    } finally {
                        image.close()
                    }
                    if (cont.isActive) cont.resume(bytes)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (cont.isActive) cont.resume(null)
                }
            },
        )
    }

    /** Turns the captured frame upright and shrinks it so a photo is a few hundred KB at most. */
    private fun toJpeg(image: ImageProxy): ByteArray? {
        val buffer = image.planes[0].buffer
        val raw = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= IntruderPolicy.MAX_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val rotation = image.imageInfo.rotationDegrees
        val upright = if (rotation == 0) {
            decoded
        } else {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
                .also { if (it !== decoded) decoded.recycle() }
        }
        return try {
            ByteArrayOutputStream().use { out ->
                upright.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            }
        } finally {
            upright.recycle()
        }
    }

    private companion object {
        const val SETTLE_MS = 600L
        const val TOTAL_TIMEOUT_MS = 8_000L
    }
}
