package com.example.telegramstorage.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.ColorUtils
import com.example.telegramstorage.R
import kotlin.math.PI
import kotlin.math.sin

/**
 * An upload progress pill in the app's glass look: a dark translucent track with a light edge, filled from the
 * left by a liquid whose leading edge ripples.
 *
 * - The fill chases the reported percent like a settling spring (about 270 ms), so 120 ms updates glide.
 * - The ripple is a linear loop (the one allowed loop); it only runs while something is uploading and the view is
 *   on screen, and it is off when the system animator scale is 0 (then the edge is flat and the fill jumps).
 * - [onMilestone] fires once as a single file passes 25, 50 and 75%.
 * - Finishing gives a short squash and settle (2 x 120 ms).
 *
 * Put it behind the content of a row (match_parent) or use it alone as a bar. Call [bind] on every update; [key]
 * identifies the item so a recycled view snaps to the new item's state instead of animating from the old one.
 */
class LiquidPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    enum class Mode { EMPTY, PROGRESS, INDETERMINATE, DONE, FAILED }

    /** Called with 25, 50 or 75 when upload progress passes it. */
    var onMilestone: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val accent = context.getColor(R.color.v2_accent)
    private val error = context.getColor(R.color.v2_error)
    private val track = context.getColor(R.color.v2_sunken)
    private val edgeColor = context.getColor(R.color.glass_edge)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColorUtils.setAlphaComponent(track, 0x99) }
    private val sheenTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ridgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density.coerceAtLeast(1f)
        color = edgeColor
    }

    private val pill = Path()
    private val liquid = Path()
    private val ridge = Path()
    private val bounds = RectF()
    private var accentShader: Shader? = null
    private var errorShader: Shader? = null

    private var key: Long = Long.MIN_VALUE
    private var mode = Mode.EMPTY
    private var lastPercent = -1
    private var target = 0f
    private var shown = 0f
    private var phase = 0f
    private var lastFrameNs = 0L
    private var animOn = true

    private val loop = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = LOOP_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { onFrame(it.animatedFraction) }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Shows [mode] for the item identified by [key]. [percent] (0..100, -1 unknown) matters for [Mode.PROGRESS]
     * and [Mode.FAILED] (where the fill stops at the last known point).
     */
    fun bind(key: Long, mode: Mode, percent: Int) {
        animOn = animationsOn()
        val sameItem = key == this.key
        val previousMode = this.mode
        val previousPercent = this.lastPercent
        this.key = key
        this.mode = mode
        this.lastPercent = if (mode == Mode.PROGRESS) percent else -1
        target = when (mode) {
            Mode.EMPTY -> 0f
            Mode.INDETERMINATE -> INDETERMINATE_FILL
            Mode.PROGRESS -> (percent.coerceIn(0, 100)) / 100f
            Mode.DONE -> 1f
            Mode.FAILED -> if (percent < 0) 1f else percent.coerceIn(0, 100) / 100f
        }
        if (!sameItem || !animOn) {
            shown = target
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
        } else {
            if (mode == Mode.PROGRESS) {
                LiquidPillMath.milestoneCrossed(previousPercent, percent)?.let { onMilestone?.invoke(it) }
            }
            if (mode == Mode.DONE && previousMode == Mode.PROGRESS) pop()
        }
        syncLoop()
        invalidate()
    }

    private fun pop() {
        animate().cancel()
        animate().scaleX(1.015f).scaleY(1.07f).setDuration(POP_HALF_MS)
            .setInterpolator(OvershootInterpolator(1.4f))
            .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(POP_HALF_MS).start() }
            .start()
    }

    private fun animationsOn(): Boolean =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    private fun needsLoop(): Boolean =
        isAttachedToWindow && isShown && animationsOn() &&
            (mode == Mode.PROGRESS || mode == Mode.INDETERMINATE || shown != target)

    private fun syncLoop() {
        if (needsLoop()) {
            if (!loop.isRunning) {
                lastFrameNs = 0L
                loop.start()
            }
        } else if (loop.isRunning) {
            loop.cancel()
        }
    }

    private fun onFrame(fraction: Float) {
        phase = fraction * (2f * PI).toFloat()
        val now = System.nanoTime()
        val dtMs = if (lastFrameNs == 0L) FRAME_MS else ((now - lastFrameNs) / 1_000_000f).coerceIn(1f, 64f)
        lastFrameNs = now
        shown = LiquidPillMath.chase(shown, target, dtMs)
        invalidate()
        if (!needsLoop()) loop.cancel()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animOn = animationsOn()
        syncLoop()
    }

    override fun onDetachedFromWindow() {
        loop.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncLoop()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = rimPaint.strokeWidth / 2f
        bounds.set(inset, inset, w - inset, h - inset)
        pill.reset()
        pill.addRoundRect(bounds, h / 2f, h / 2f, Path.Direction.CW)
        val light = ColorUtils.blendARGB(accent, 0xFFFFFFFF.toInt(), 0.28f)
        val lightError = ColorUtils.blendARGB(error, 0xFFFFFFFF.toInt(), 0.28f)
        accentShader = LinearGradient(0f, 0f, w.toFloat(), 0f, light, accent, Shader.TileMode.CLAMP)
        errorShader = LinearGradient(0f, 0f, w.toFloat(), 0f, lightError, error, Shader.TileMode.CLAMP)
        sheenPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x59FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        sheenTrackPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x1FFFFFFF, 0x05FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawPath(pill, trackPaint)
        canvas.drawPath(pill, sheenTrackPaint)

        if (shown > 0.002f) {
            val failed = mode == Mode.FAILED
            fillPaint.shader = if (failed) errorShader else accentShader
            fillPaint.alpha = when (mode) {
                Mode.DONE -> 0x4D
                Mode.FAILED -> 0x4D
                else -> 0x99
            }
            val x = (w * shown).coerceAtMost(w)
            val amp = if (animOn && !failed) LiquidPillMath.waveAmplitude(shown, WAVE_DP * density) else 0f
            buildLiquid(x, h, amp)
            val save = canvas.save()
            canvas.clipPath(pill)
            canvas.drawPath(liquid, fillPaint)
            canvas.drawPath(liquid, sheenPaint)
            if (amp > 0f && (mode == Mode.PROGRESS || mode == Mode.INDETERMINATE)) {
                ridgePaint.color = ColorUtils.setAlphaComponent(accent, 0xE6)
                canvas.drawPath(ridge, ridgePaint)
            } else if (failed) {
                ridgePaint.color = ColorUtils.setAlphaComponent(error, 0xB3)
                buildRidge(x, h, 0f)
                canvas.drawPath(ridge, ridgePaint)
            }
            canvas.restoreToCount(save)
        }

        canvas.drawPath(pill, rimPaint)
    }

    /** Fill from the left edge to [x], with a sine ripple of [amp] pixels on the right-hand edge. */
    private fun buildLiquid(x: Float, h: Float, amp: Float) {
        buildRidge(x, h, amp)
        liquid.reset()
        liquid.moveTo(0f, 0f)
        liquid.lineTo(edgeX(x, 0f, h, amp), 0f)
        for (i in 1..STEPS) {
            val y = h * i / STEPS
            liquid.lineTo(edgeX(x, y, h, amp), y)
        }
        liquid.lineTo(0f, h)
        liquid.close()
    }

    private fun buildRidge(x: Float, h: Float, amp: Float) {
        ridge.reset()
        ridge.moveTo(edgeX(x, 0f, h, amp), 0f)
        for (i in 1..STEPS) {
            val y = h * i / STEPS
            ridge.lineTo(edgeX(x, y, h, amp), y)
        }
    }

    private fun edgeX(x: Float, y: Float, h: Float, amp: Float): Float =
        x + amp * sin(WAVES * 2f * PI.toFloat() * (y / h) + phase)

    private companion object {
        const val LOOP_MS = 1400L
        const val POP_HALF_MS = 120L
        const val FRAME_MS = 16f
        const val WAVE_DP = 3f
        const val WAVES = 1.15f
        const val STEPS = 14
        const val INDETERMINATE_FILL = 0.22f
    }
}
