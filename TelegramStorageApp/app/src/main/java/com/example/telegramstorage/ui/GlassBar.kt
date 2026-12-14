package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.RequiresApi
import androidx.core.view.OneShotPreDrawListener
import kotlin.math.abs
import kotlin.math.sin

/**
 * Holds the content that passes under a [GlassBar]. On Android 12+ it keeps that content in its own render node,
 * so the bar can draw it a second time, blurred. The bar must not be a child of this view.
 */
class BlurSource @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    internal val node: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("blurSource") else null

    override fun dispatchDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) drawThroughNode(canvas)
        else super.dispatchDraw(canvas)
    }

    @RequiresApi(31)
    private fun drawThroughNode(canvas: Canvas) {
        val content = node ?: return
        content.setPosition(0, 0, width, height)
        val recording = content.beginRecording()
        try {
            super.dispatchDraw(recording)
        } finally {
            content.endRecording()
        }
        canvas.drawRenderNode(content)
    }
}

/**
 * Interactive floating glass pill bar at the bottom.
 * Features continuous squircle geometry, interruptible mid-flight indicator retargeting,
 * velocity-reactive squash-and-stretch during travel, and follow-through settle.
 */
class GlassBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
    private var selected: View? = null
    private var dotX = -1f
    private var dotScaleX = 1f
    private var dotScaleY = 1f
    private var slide: ValueAnimator? = null

    private var pendingSlide: OneShotPreDrawListener? = null
    private var startSlide: Runnable? = null

    /** Marks [button] as the current tab; the white indicator slides there from the previous tab. */
    fun select(button: View) {
        cancelSlide()
        selected?.isSelected = false
        selected = button
        // The first frame already has the indicator where the last screen left it, so it never blinks or jumps.
        if (lastDotX >= 0f) dotX = lastDotX
        dotScaleX = 1f
        dotScaleY = 1f
        invalidate()
        pendingSlide = OneShotPreDrawListener.add(this) {
            // One frame later: a new screen's first frame is heavy and would swallow the start of the slide.
            startSlide = Runnable { slideTo(button) }.also { postOnAnimation(it) }
        }
    }

    private fun slideTo(button: View) {
        val slot = button.parent as? View ?: return
        val target = slot.left + button.left + button.width / 2f
        val from = if (dotX >= 0f) dotX else target
        lastDotX = target
        if (abs(from - target) < 0.5f) {
            dotX = target
            dotScaleX = 1f
            dotScaleY = 1f
            button.isSelected = true
            invalidate()
            return
        }
        val travelRatio = (abs(target - from) / width.coerceAtLeast(1).toFloat()).coerceIn(0.15f, 1f)
        val peakStretch = 1f + 0.24f * travelRatio
        slide = ValueAnimator.ofFloat(from, target).apply {
            duration = SLIDE_MS
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener {
                val f = it.animatedFraction
                dotX = it.animatedValue as Float
                // Squash & stretch mid-flight, then subtle follow-through squish on landing.
                if (f < 0.72f) {
                    val arc = sin((f / 0.72f) * Math.PI).toFloat()
                    dotScaleX = 1f + (peakStretch - 1f) * arc
                    dotScaleY = 1f - (peakStretch - 1f) * 0.52f * arc
                } else {
                    val settle = sin(((f - 0.72f) / 0.28f) * Math.PI).toFloat()
                    dotScaleX = 1f - 0.06f * settle
                    dotScaleY = 1f + 0.06f * settle
                }
                if (f >= 0.25f) button.isSelected = true
                invalidate()
            }
            start()
        }
        // Subtle follow-through pop on the selected icon after arrival.
        button.animate().cancel()
        button.scaleX = 0.90f
        button.scaleY = 0.90f
        button.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(50L)
            .setDuration(200L)
            .setInterpolator(PathInterpolator(0.22f, 1.14f, 0.36f, 1f))
            .start()
    }

    private fun cancelSlide() {
        pendingSlide?.removeListener()
        startSlide?.let { removeCallbacks(it) }
        slide?.cancel()
        dotScaleX = 1f
        dotScaleY = 1f
    }

    override fun onDetachedFromWindow() {
        cancelSlide()
        super.onDetachedFromWindow()
    }

    /** The content to blur behind the bar. */
    var source: BlurSource? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val pill = Path()
    private val bounds = RectF()
    private val dotBounds = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x52FFFFFF
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * 0.75f
        color = 0x26FFFFFF
    }
    private val blurred: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("glassBar") else null

    private val mine = IntArray(2)
    private val theirs = IntArray(2)

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= 31) {
            blurred?.setRenderEffect(RenderEffect.createBlurEffect(18f * density, 18f * density, Shader.TileMode.CLAMP))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        Squircle.continuousRoundedRect(bounds, h / 2f, pill)
    }

    override fun onDraw(canvas: Canvas) {
        val behind = source
        val blur = Build.VERSION.SDK_INT >= 31 && behind != null && canvas.isHardwareAccelerated
        if (blur && Build.VERSION.SDK_INT >= 31 && behind != null) drawBlur(canvas, behind)
        fill.color = if (blur) 0x2414241F else 0xE614241F.toInt()
        canvas.drawPath(pill, fill)
        fill.color = 0x14FFFFFF
        canvas.drawPath(pill, fill)

        bounds.inset(density / 2, density / 2)
        Squircle.continuousRoundedRect(bounds, bounds.height() / 2f, pill)
        canvas.drawPath(pill, edge)
        bounds.inset(-density / 2, -density / 2)
        Squircle.continuousRoundedRect(bounds, bounds.height() / 2f, pill)

        if (dotX >= 0f) {
            val r = 26f * density
            val rx = r * dotScaleX
            val ry = r * dotScaleY
            val cy = height / 2f
            dotBounds.set(dotX - rx, cy - ry, dotX + rx, cy + ry)
            canvas.drawRoundRect(dotBounds, ry, ry, dot)
            canvas.drawRoundRect(dotBounds, ry, ry, rim)
        }
    }

    private companion object {
        /** Where the pill was on the last screen; each tab is its own activity. */
        var lastDotX = -1f
        const val SLIDE_MS = 240L
    }

    @RequiresApi(31)
    private fun drawBlur(canvas: Canvas, behind: BlurSource) {
        val node = blurred ?: return
        val content = behind.node ?: return
        if (width == 0 || height == 0 || !content.hasDisplayList()) return
        getLocationInWindow(mine)
        behind.getLocationInWindow(theirs)
        node.setPosition(0, 0, width, height)
        val recording = node.beginRecording()
        try {
            recording.save()
            recording.translate(-mine[0].toFloat(), -mine[1].toFloat())
            activity()?.window?.decorView?.background?.draw(recording)
            recording.restore()
            recording.translate((theirs[0] - mine[0]).toFloat(), (theirs[1] - mine[1]).toFloat())
            recording.drawRenderNode(content)
        } finally {
            node.endRecording()
        }
        canvas.save()
        canvas.clipPath(pill)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private fun activity(): Activity? {
        var current: Context? = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        return current as? Activity
    }
}
