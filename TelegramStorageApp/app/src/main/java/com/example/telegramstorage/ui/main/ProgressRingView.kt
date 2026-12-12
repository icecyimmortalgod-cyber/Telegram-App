package com.example.telegramstorage.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import com.example.telegramstorage.R

/** The ring around the upload button: a quiet track (always drawn, reads as a notch), and an arc that fills with the upload progress. */
class ProgressRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val stroke = 4f * resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; color = themed(R.attr.v2RingTrack, R.color.sky_ring)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        color = themed(R.attr.v2RingProgress, R.color.ring_progress)
    }
    private val box = RectF()
    private var percent = 0
    private var indeterminate = false
    private var active = false
    private var spin = 0f
    private val spinner = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { spin = it.animatedValue as Float; invalidate() }
    }

    /** The theme's colour for [attr], or [fallback] on screens whose theme does not set it. */
    private fun themed(attr: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) value.data else context.getColor(fallback)
    }

    /** [percent] 0..100, or -1 for "working, size unknown"; [waiting] shows the spinner; [active] false hides it. */
    fun setState(percent: Int, waiting: Boolean, active: Boolean) {
        this.active = active
        this.percent = percent.coerceIn(0, 100)
        indeterminate = active && (percent < 0 || waiting)
        arc.color = themed(R.attr.v2RingProgress, R.color.ring_progress)
        if (indeterminate && isAttachedToWindow) { if (!spinner.isRunning) spinner.start() } else spinner.cancel()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        spinner.cancel()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (indeterminate) spinner.start()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = stroke / 2
        box.set(pad, pad, width - pad, height - pad)
        canvas.drawArc(box, 0f, 360f, false, track) // the notch ring is always there, also when idle
        if (!active) return
        if (indeterminate) canvas.drawArc(box, spin, 90f, false, arc)
        else canvas.drawArc(box, -90f, 360f * percent / 100f, false, arc)
    }
}
