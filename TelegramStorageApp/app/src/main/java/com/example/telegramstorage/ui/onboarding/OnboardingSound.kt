package com.example.telegramstorage.ui.onboarding

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.pow
import kotlin.math.sin

/** The two-tone lock click, synthesised: no audio file, and it follows the phone's silent mode. */
internal class OnboardingSound {
    private var track: AudioTrack? = null

    fun lockClick() {
        try {
            val t = track ?: build().also { track = it }
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        } catch (e: Exception) {
            Log.w("Onboarding", "Lock click unavailable (${e.javaClass.simpleName})")
        }
    }

    fun release() {
        track?.release()
        track = null
    }

    private fun build(): AudioTrack {
        val samples = samples()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val created = AudioTrack(
            attributes, format, samples.size * 2, AudioTrack.MODE_STATIC,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        created.write(samples, 0, samples.size)
        return created
    }

    /** 2200 Hz at 0 ms and 1100 Hz at 70 ms, triangle waves decaying from 0.12 to 0.001 in 50 ms. */
    private fun samples(): ShortArray {
        val out = ShortArray((RATE * 0.13).toInt())
        for ((at, hz) in listOf(0.0 to 2200.0, 0.07 to 1100.0)) {
            val first = (at * RATE).toInt()
            for (i in 0 until (RATE * 0.06).toInt()) {
                val seconds = i.toDouble() / RATE
                val gain = 0.12 * (0.001 / 0.12).pow((seconds / 0.05).coerceAtMost(1.0))
                val wave = 2 / PI * asin(sin(2 * PI * hz * seconds))
                out[first + i] = (wave * gain * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out
    }

    private companion object {
        const val RATE = 44100
    }
}
