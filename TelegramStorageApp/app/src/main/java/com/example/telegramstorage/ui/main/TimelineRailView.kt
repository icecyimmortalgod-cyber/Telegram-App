package com.example.telegramstorage.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.example.telegramstorage.R

/**
 * The timeline rail along the right edge of a list. It is invisible until the list scrolls or the edge is
 * touched. Dragging on the edge shows a bubble with the month ("Mar 2025 · 12 dusty") and asks the list to jump
 * there, with a small tick for every new month. Months that hold dusty files are tinted on the rail.
 * Touches anywhere else pass through, so swiping between tabs still works.
 */
class TimelineRailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Called with the month index (0 = newest) when the finger moves onto another month. */
    var onScrub: ((Int) -> Unit)? = null

    private var labels: List<String> = emptyList()
    private var dusty: IntArray = IntArray(0)
    private var maxDusty = 0
    private var handleIndex = 0f
    private var dragging = false
    private var railAlpha = 0f
    private var lastScrubIndex = -1
    private var fadeAnim: ValueAnimator? = null

    private val d = resources.displayMetrics.density
    private val zone = 36 * d
    private val trackWidth = 4 * d
    private val pad = 8 * d
    /** The theme's colour for [attr], or [fallback] on screens whose theme does not set it. */
    private fun themed(attr: Int, fallback: Int): Int {
        val value = android.util.TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) value.data else context.getColor(fallback)
    }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themed(R.attr.v2RailTrack, R.color.v2_sunken) }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themed(R.attr.v2RailTint, R.color.v2_accent) }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themed(R.attr.v2RailHandle, R.color.v2_accent) }
    private val bubbleBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themed(R.attr.v2RailBubble, R.color.v2_text) }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = themed(R.attr.v2RailBubbleText, R.color.v2_card); textSize = 14 * d
    }
    private val rect = RectF()
    private val exclusionRect = Rect()
    private val fade = Runnable { fadeTo(0f) }

    init {
        setTag(R.id.haptics_handled, true) // it vibrates for itself while you scrub; no extra click haptic
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [labels] newest month first; [dusty] = dusty files in each month. */
    fun setMonths(labels: List<String>, dusty: IntArray) {
        this.labels = labels
        this.dusty = dusty
        maxDusty = dusty.maxOrNull() ?: 0
        updateGestureExclusion()
        invalidate()
    }

    val isUsable: Boolean get() = labels.size >= 2

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateGestureExclusion()
    }

    /** Reserve a 200dp strip along the right edge from Android 10+ Back gesture when the rail is usable. */
    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!isUsable || width <= 0 || height <= 0) {
            systemGestureExclusionRects = emptyList()
            return
        }
        val maxBandPx = (200 * d).toInt()
        val bandHeight = minOf(height, maxBandPx)
        val topY = (height - bandHeight) / 2
        val leftX = (width - zone.toInt()).coerceAtLeast(0)
        exclusionRect.set(leftX, topY, width, topY + bandHeight)
        systemGestureExclusionRects = listOf(exclusionRect)
    }

    /** The list scrolled by itself: move the handle to month [index] and show the rail for a moment. */
    fun follow(index: Int) {
        if (dragging || !isUsable) return
        cancelFade()
        handleIndex = index.toFloat().coerceIn(0f, (labels.size - 1).toFloat())
        railAlpha = 1f
        invalidate()
        postDelayed(fade, 1500)
    }

    private fun cancelFade() {
        removeCallbacks(fade)
        fadeAnim?.cancel()
        fadeAnim = null
    }

    private fun fadeTo(target: Float) {
        fadeAnim?.cancel()
        val start = railAlpha
        fadeAnim = ValueAnimator.ofFloat(start, target).setDuration(250).apply {
            addUpdateListener { railAlpha = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun trackTop() = pad
    private fun trackHeight() = (height - 2 * pad).coerceAtLeast(1f)
    private fun slot() = trackHeight() / labels.size.coerceAtLeast(1)

    private fun indexAt(y: Float): Int =
        (((y - trackTop()) / slot()).toInt()).coerceIn(0, (labels.size - 1).coerceAtLeast(0))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isUsable || e.x < width - zone) return false // not on the edge: let the list/tabs have it
                parent.requestDisallowInterceptTouchEvent(true)
                dragging = true
                cancelFade()
                railAlpha = 1f
                scrubTo(indexAt(e.y), tick = false)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                scrubTo(indexAt(e.y), tick = true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                lastScrubIndex = -1
                invalidate()
                postDelayed(fade, 1500)
                return true
            }
        }
        return false
    }

    private fun scrubTo(index: Int, tick: Boolean) {
        handleIndex = index.toFloat()
        invalidate()
        if (index == lastScrubIndex) return
        lastScrubIndex = index
        if (tick) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onScrub?.invoke(index)
    }

    override fun onDraw(c: Canvas) {
        if (railAlpha <= 0.01f || !isUsable) return
        val x1 = width - 10 * d
        val x0 = x1 - trackWidth
        track.alpha = (110 * railAlpha).toInt()
        rect.set(x0, trackTop(), x1, trackTop() + trackHeight())
        c.drawRoundRect(rect, trackWidth / 2, trackWidth / 2, track)

        // Months with dusty files are tinted; darker = more dust.
        if (maxDusty > 0) {
            for (i in labels.indices) {
                if (dusty.getOrElse(i) { 0 } <= 0) continue
                tint.alpha = ((70 + 185f * dusty[i] / maxDusty) * railAlpha).toInt().coerceIn(0, 255)
                val top = trackTop() + i * slot()
                rect.set(x0, top, x1, top + slot())
                c.drawRect(rect, tint)
            }
        }

        val cy = trackTop() + (handleIndex + 0.5f) * slot()
        handle.alpha = (255 * railAlpha).toInt()
        rect.set(x0 - 4 * d, cy - 14 * d, x1 + 4 * d, cy + 14 * d)
        c.drawRoundRect(rect, 6 * d, 6 * d, handle)

        if (dragging) {
            val i = handleIndex.toInt().coerceIn(0, labels.size - 1)
            val n = dusty.getOrElse(i) { 0 }
            val text = if (n > 0) context.getString(R.string.timeline_bubble_dusty, labels[i], n) else labels[i]
            val w = bubbleText.measureText(text) + 24 * d
            val right = x0 - 14 * d
            rect.set(right - w, cy - 20 * d, right, cy + 20 * d)
            c.drawRoundRect(rect, 14 * d, 14 * d, bubbleBg)
            c.drawText(text, rect.left + 12 * d, cy + 5 * d, bubbleText)
        }
    }

    override fun onDetachedFromWindow() {
        cancelFade()
        super.onDetachedFromWindow()
    }
}
