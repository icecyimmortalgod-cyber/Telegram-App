package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.CountDownTimer
import android.util.AttributeSet
import android.view.animation.PathInterpolator
import androidx.appcompat.widget.AppCompatTextView

/**
 * Tabular numeric display with interruptible vertical rolling digit transitions (< 220ms),
 * inspired by SwiftUI numericText / @ashutoshswamy/smoui NumericText(countdown).
 */
class NumericTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var previousText: String = ""
    private var currentText: String = ""
    private var progress = 1f
    private var rollAnimator: ValueAnimator? = null
    private var countdown: CountDownTimer? = null
    private val interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    init {
        fontFeatureSettings = "tnum"
    }

    /** Updates text with a crisp vertical digit roll when numeric characters change. */
    fun setNumericText(next: CharSequence, animate: Boolean = true) {
        val nextStr = next.toString()
        if (nextStr == currentText) return
        if (!animate || currentText.isEmpty()) {
            rollAnimator?.cancel()
            previousText = nextStr
            currentText = nextStr
            progress = 1f
            text = nextStr
            return
        }
        previousText = currentText
        currentText = nextStr
        text = nextStr
        rollAnimator?.cancel()
        progress = 0f
        rollAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ROLL_MS
            interpolator = this@NumericTextView.interpolator
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Starts an interruptible per-second countdown rendered via [formatter]. */
    fun startCountdown(
        seconds: Int,
        formatter: (Int) -> String = { "${it}s" },
        onFinish: () -> Unit = {},
    ) {
        countdown?.cancel()
        setNumericText(formatter(seconds.coerceAtLeast(0)), animate = false)
        if (seconds <= 0) {
            onFinish()
            return
        }
        countdown = object : CountDownTimer(seconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val left = ((millisUntilFinished + 999L) / 1000L).toInt().coerceAtLeast(1)
                setNumericText(formatter(left), animate = true)
            }

            override fun onFinish() {
                setNumericText(formatter(0), animate = true)
                onFinish()
            }
        }.start()
    }

    fun cancelCountdown() {
        countdown?.cancel()
        countdown = null
    }

    override fun onDraw(canvas: Canvas) {
        if (progress >= 1f || previousText.isEmpty()) {
            super.onDraw(canvas)
            return
        }
        val paint = paint
        paint.color = currentTextColor
        val slide = textSize * 0.48f
        val baseline = baseline.toFloat()
        val startX = compoundPaddingLeft.toFloat()

        // Draw unchanged prefix/suffix once; roll only digits that changed.
        val count = maxOf(previousText.length, currentText.length)
        var x = startX
        for (i in 0 until count) {
            val prevCh = previousText.getOrNull(i)?.toString().orEmpty()
            val currCh = currentText.getOrNull(i)?.toString().orEmpty()
            val advance = paint.measureText(if (currCh.isNotEmpty()) currCh else prevCh)

            if (prevCh == currCh) {
                if (currCh.isNotEmpty()) {
                    paint.alpha = 255
                    canvas.drawText(currCh, x, baseline, paint)
                }
            } else {
                if (prevCh.isNotEmpty()) {
                    paint.alpha = ((1f - progress) * 255f).toInt().coerceIn(0, 255)
                    canvas.drawText(prevCh, x, baseline - slide * progress, paint)
                }
                if (currCh.isNotEmpty()) {
                    paint.alpha = (progress * 255f).toInt().coerceIn(0, 255)
                    canvas.drawText(currCh, x, baseline + slide * (1f - progress), paint)
                }
            }
            x += advance
        }
        paint.alpha = 255
    }

    override fun onDetachedFromWindow() {
        rollAnimator?.cancel()
        countdown?.cancel()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val ROLL_MS = 190L
    }
}
