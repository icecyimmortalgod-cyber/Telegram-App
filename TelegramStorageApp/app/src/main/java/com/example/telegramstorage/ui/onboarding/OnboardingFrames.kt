package com.example.telegramstorage.ui.onboarding

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.util.Locale
import kotlin.math.abs

/**
 * The 127 animation frames. Decoding all of them would take about 220 MB, so a background thread
 * keeps only a window around the current position, biased towards the direction of travel.
 */
internal class OnboardingFrames(private val assets: AssetManager) {
    private val lock = Object()
    private val cache = HashMap<Int, Bitmap>()
    private val failed = HashSet<Int>()
    private var center = 0
    private var direction = 1
    private var worker: Thread? = null

    fun start() {
        synchronized(lock) {
            if (worker != null) return
            worker = Thread(::decodeLoop, "onboarding-frames").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            worker = null
            cache.clear()
            lock.notifyAll()
        }
    }

    fun moveTo(index: Int) {
        synchronized(lock) {
            if (index == center) return
            direction = if (index > center) 1 else -1
            center = index
            lock.notifyAll()
        }
    }

    fun get(index: Int): Bitmap? = synchronized(lock) { cache[index] }

    /** The decoded frame closest to [index], so a slow phone shows a near frame instead of nothing. */
    fun nearest(index: Int): Int? = synchronized(lock) { cache.keys.minByOrNull { abs(it - index) } }

    private fun wanted(): Sequence<Int> {
        val c = center
        val d = direction
        return (sequenceOf(c, c + 1) +
            (1..AHEAD).asSequence().map { c + d * it } +
            (1..BEHIND).asSequence().map { c - d * it })
            .filter { it in 0 until OnboardingMotion.FRAME_COUNT }
    }

    private fun decodeLoop() {
        val self = Thread.currentThread()
        while (true) {
            var next = -1
            synchronized(lock) {
                while (worker === self) {
                    val missing = wanted().firstOrNull { it !in cache && it !in failed }
                    if (missing != null) {
                        next = missing
                        break
                    }
                    lock.wait()
                }
            }
            if (next < 0) return
            val bitmap = decode(next)
            synchronized(lock) {
                if (worker !== self) return
                if (bitmap == null) {
                    failed.add(next)
                } else {
                    cache[next] = bitmap
                    while (cache.size > CAPACITY) {
                        cache.remove(cache.keys.maxByOrNull { abs(it - center) })
                    }
                }
            }
        }
    }

    private fun decode(index: Int): Bitmap? = try {
        assets.open(String.format(Locale.US, "onboarding/f%03d.webp", index)).use {
            BitmapFactory.decodeStream(it)
        }
    } catch (e: Exception) {
        Log.w("Onboarding", "Frame $index failed to load (${e.javaClass.simpleName})")
        null
    }

    private companion object {
        const val AHEAD = 14
        const val BEHIND = 4
        const val CAPACITY = 24
    }
}
