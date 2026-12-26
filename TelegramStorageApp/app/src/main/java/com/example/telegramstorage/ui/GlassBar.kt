package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.RequiresApi
import androidx.core.view.OneShotPreDrawListener
import com.example.telegramstorage.R
import kotlin.math.min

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
 * The floating glass bar at the bottom: a flat rounded panel with a tinted pill behind the current tab's icon.
 * The pill glides to the new tab on a switch. Below Android 12 the bar has no blur.
 *
 * The view is taller than the panel it draws by [R.dimen.nav_bubble_overhang]. That strip stays transparent, so
 * the upload buttons that Home and Files lay over the middle slot keep their place.
 */
class GlassBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val overhang = resources.getDimension(R.dimen.nav_bubble_overhang)
    private val corner = 28f * density
    private val pillHalfWidth = 28f * density
    private val pillHalfHeight = 16f * density
    // The icons sit this far above the slot centre so each label fits under them (see bar_v2.xml paddingBottom).
    private val iconShift = 6f * density

    private var selected: View? = null
    private var dotX = -1f
    private var slide: ValueAnimator? = null

    private var pendingSlide: OneShotPreDrawListener? = null
    private var startSlide: Runnable? = null

    /** Marks [button] as the current tab; the pill glides there from the tab shown before. */
    fun select(button: View) {
        cancelSlide()
        selected?.isSelected = false
        selected = button
        // The first frame already has the pill where the last screen left it, so it never blinks or jumps.
        if (lastDotX >= 0f) dotX = lastDotX
        syncLabels()
        invalidate()
        pendingSlide = OneShotPreDrawListener.add(this) {
            // One frame later: a new screen's first frame is heavy and would swallow the start of the slide.
            startSlide = Runnable { slideTo(button) }.also { postOnAnimation(it) }
        }
    }

    private fun centreOf(button: View): Float? {
        val slot = button.parent as? View ?: return null
        return slot.left + button.left + button.width / 2f
    }

    private fun slideTo(button: View) {
        val target = centreOf(button) ?: return
        val from = if (dotX >= 0f) dotX else target
        lastDotX = target
        if (from == target) {
            dotX = target
            button.isSelected = true
            syncLabels()
            invalidate()
            return
        }
        slide = ValueAnimator.ofFloat(from, target).apply {
            duration = SLIDE_MS
            interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f) // fast start, long soft landing
            addUpdateListener {
                dotX = it.animatedValue as Float
                // The icon takes the accent colour only once the pill is mostly under it.
                if (it.animatedFraction >= 0.25f) button.isSelected = true
                syncLabels()
                invalidate()
            }
            start()
        }
    }

    /** Gives each label the same selected state, and so the same colour, as the icon above it. */
    private fun syncLabels() {
        for (i in 0 until childCount) {
            val slot = getChildAt(i) as? ViewGroup ?: continue
            val button = slot.getChildAt(0) ?: continue
            (slot.getChildAt(1) as? android.widget.TextView)?.isSelected = button.isSelected
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // A resized window moves the tabs; keep the pill under the current one.
        val current = selected
        if (changed && current != null && current.isSelected && slide?.isRunning != true) {
            centreOf(current)?.let { dotX = it; lastDotX = it }
        }
        syncLabels()
    }

    private fun cancelSlide() {
        pendingSlide?.removeListener()
        startSlide?.let { removeCallbacks(it) }
        slide?.cancel()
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

    private val outline = Path()
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density.coerceAtLeast(1f)
        color = context.getColor(R.color.liquid_glass_edge)
    }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val indicator = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.nav_indicator) }
    private val blurred: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("glassBar") else null

    // Reused by every frame of the slide instead of being allocated in onDraw.
    private val mine = IntArray(2)
    private val theirs = IntArray(2)

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= 31) {
            blurred?.setRenderEffect(RenderEffect.createBlurEffect(18f * density, 18f * density, Shader.TileMode.CLAMP))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        tint.shader = LinearGradient(
            0f, overhang, 0f, h.toFloat(),
            context.getColor(R.color.liquid_glass_top), context.getColor(R.color.liquid_glass_bottom),
            Shader.TileMode.CLAMP,
        )
    }

    /** The rounded panel, below the transparent overhang. */
    private fun buildOutline(w: Float, h: Float) {
        val round = min(corner, (h - overhang) / 2f)
        outline.reset()
        outline.addRoundRect(0f, overhang, w, h, round, round, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        buildOutline(width.toFloat(), height.toFloat())
        val behind = source
        if (Build.VERSION.SDK_INT >= 31 && behind != null && canvas.isHardwareAccelerated) drawBlur(canvas, behind)
        canvas.drawPath(outline, tint)
        canvas.drawPath(outline, edge)
        if (dotX >= 0f) {
            val cy = overhang + (height - overhang) / 2f - iconShift
            canvas.drawRoundRect(
                dotX - pillHalfWidth, cy - pillHalfHeight, dotX + pillHalfWidth, cy + pillHalfHeight,
                pillHalfHeight, pillHalfHeight, indicator,
            )
        }
    }

    private companion object {
        /** Where the pill was on the last screen; each tab is its own activity. */
        var lastDotX = -1f
        const val SLIDE_MS = 250L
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
            // The window's gradient first: the blurred copy has to hide the sharp content under the bar.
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
        canvas.clipPath(outline)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private fun activity(): Activity? {
        var current: Context? = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        return current as? Activity
    }
}
