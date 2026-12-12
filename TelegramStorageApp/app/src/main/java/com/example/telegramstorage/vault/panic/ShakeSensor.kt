package com.example.telegramstorage.vault.panic

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Thin Android wrapper around [ShakeDetector]: listens to the accelerometer and calls [onShake]
 * (on the main thread) when a deliberate shake is detected. All the logic is in the detector.
 *
 * Works only while registered, i.e. while the app is in the foreground. Use [attachTo] to start
 * and stop with a screen's lifecycle, or call [start]/[stop] yourself.
 */
class ShakeSensor(
    context: Context,
    private val detector: ShakeDetector = ShakeDetector(),
    private val onShake: () -> Unit,
) : SensorEventListener, DefaultLifecycleObserver {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var running = false

    /** False on phones without an accelerometer. */
    val isAvailable: Boolean get() = accelerometer != null

    fun attachTo(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(this)
    }

    fun start() {
        if (running) return
        val manager = sensorManager ?: return
        val sensor = accelerometer ?: return
        detector.reset()
        running = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (!running) return
        sensorManager?.unregisterListener(this)
        running = false
        detector.reset()
    }

    override fun onStart(owner: LifecycleOwner) = start()

    override fun onStop(owner: LifecycleOwner) = stop()

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val values = event.values
        if (values == null || values.size < 3) return
        val timestampMs = event.timestamp / 1_000_000L
        if (detector.onSample(values[0], values[1], values[2], timestampMs)) onShake()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
