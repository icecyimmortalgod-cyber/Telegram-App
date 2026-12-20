package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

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
 * The floating glass bar at the bottom. A glass bubble sits in a round notch cut out of its top edge; notch and
 * bubble glide to the current tab, whose icon rises into the bubble. Below Android 12 the bar has no blur.
 *
 * The view is taller than the bar it draws by [R.dimen.nav_bubble_overhang], because the bubble rises above it.
 * Each slot in bar_v2.xml has that much top padding, so the lifted icon stays inside its slot and tappable.
 */
class GlassBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val overhang = resources.getDimension(R.dimen.nav_bubble_overhang)
    private val corner = 28f * density
    private val notchR = 27f * density // bubble radius + 3dp gap
    private val bubbleR = 24f * density
    private val fillet = 9f * density // soft shoulder where the notch meets the flat top
    private val notchCy = 3f * density // notch and bubble centre, below the bar's top edge
    private val bubbleCy = overhang + notchCy
    // The icons sit this far above the slot centre so each label fits under them (see bar_v2.xml paddingBottom).
    private val iconShift = 6f * density

    // Fillet circle tangent to the bar top and to the notch circle.
    private val dx = sqrt((notchR + fillet) * (notchR + fillet) - (fillet - notchCy) * (fillet - notchCy))
    private val tx = notchR * dx / (notchR + fillet)
    private val ty = notchCy + notchR * (fillet - notchCy) / (notchR + fillet)
    private val filletDeg = Math.toDegrees(atan2((ty - fillet).toDouble(), (dx - tx).toDouble())).toFloat()
    private val joinDeg = Math.toDegrees(atan2((ty - notchCy).toDouble(), tx.toDouble())).toFloat()

    private var selected: View? = null
    private var dotX = -1f
    private var slide: ValueAnimator? = null

    private var pendingSlide: OneShotPreDrawListener? = null
    private var startSlide: Runnable? = null

    /** Marks [button] as the current tab; the bubble glides there from the tab shown before. */
    fun select(button: View) {
        cancelSlide()
        selected?.isSelected = false
        selected = button
        // The first frame already has the bubble where the last screen left it, so it never blinks or jumps.
        if (lastDotX >= 0f) dotX = lastDotX
        liftIcons()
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
            liftIcons()
            invalidate()
            return
        }
        slide = ValueAnimator.ofFloat(from, target).apply {
            duration = SLIDE_MS
            interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f) // fast start, long soft landing
            addUpdateListener {
                dotX = it.animatedValue as Float
                // The icon takes the accent colour only once the bubble is mostly under it.
                if (it.animatedFraction >= 0.25f) button.isSelected = true
                liftIcons()
                invalidate()
            }
            start()
        }
    }

    /** Raises each tab icon by how close the bubble is to it. The middle upload button never moves. */
    private fun liftIcons() {
        val rise = bubbleCy - (overhang + (height - overhang) / 2f) // negative: up into the bubble
        for (i in 0 until childCount) {
            val slot = getChildAt(i) as? ViewGroup ?: continue
            val button = slot.getChildAt(0) ?: continue
            if (button.id == R.id.navUpload || slot.width == 0) continue
            val distance = abs((centreOf(button) ?: continue) - dotX)
            val near = if (dotX < 0f) 0f else (1f - distance / slot.width).coerceAtLeast(0f)
            button.translationY = (rise + iconShift) * near
            // The label under the icon takes the same colour state as the icon.
            (slot.getChildAt(1) as? android.widget.TextView)?.isSelected = button.isSelected
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // A resized window moves the tabs; keep the bubble under the current one.
        val current = selected
        if (changed && current != null && current.isSelected && slide?.isRunning != true) {
            centreOf(current)?.let { dotX = it; lastDotX = it }
        }
        liftIcons()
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
    private val arc = RectF()
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density.coerceAtLeast(1f)
        color = context.getColor(R.color.liquid_glass_edge)
    }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24000000 }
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
        bubble.shader = LinearGradient(
            0f, bubbleCy - bubbleR, 0f, bubbleCy + bubbleR,
            context.getColor(R.color.liquid_bubble_top), context.getColor(R.color.liquid_bubble_bottom),
            Shader.TileMode.CLAMP,
        )
    }

    private fun corner(left: Float, top: Float, radius: Float, start: Float) {
        if (radius <= 0f) return
        arc.set(left, top, left + 2 * radius, top + 2 * radius)
        outline.arcTo(arc, start, 90f)
    }

    private fun circleArc(cx: Float, cy: Float, radius: Float, start: Float, sweep: Float) {
        arc.set(cx - radius, cy - radius, cx + radius, cy + radius)
        outline.arcTo(arc, start, sweep)
    }

    /** Rounded bar with the filleted notch at [cx]. A top corner shrinks when the notch is close to that end. */
    private fun buildOutline(w: Float, h: Float, cx: Float) {
        val top = overhang
        val round = min(corner, (h - top) / 2f)
        val notch = cx >= 0f
        val left = if (notch) (cx - dx).coerceIn(0f, round) else round
        val right = if (notch) (w - cx - dx).coerceIn(0f, round) else round
        outline.reset()
        outline.moveTo(0f, h - round)
        outline.lineTo(0f, top + left)
        corner(0f, top, left, 180f)
        if (notch) {
            outline.lineTo(cx - dx, top)
            circleArc(cx - dx, top + fillet, fillet, -90f, filletDeg + 90f)
            circleArc(cx, top + notchCy, notchR, 180f - joinDeg, -(180f - 2 * joinDeg))
            circleArc(cx + dx, top + fillet, fillet, -180f - filletDeg, 90f + filletDeg)
        }
        outline.lineTo(w - right, top)
        corner(w - 2 * right, top, right, 270f)
        outline.lineTo(w, h - round)
        corner(w - 2 * round, h - 2 * round, round, 0f)
        outline.lineTo(round, h)
        corner(0f, h - 2 * round, round, 90f)
        outline.close()
    }

    override fun onDraw(canvas: Canvas) {
        buildOutline(width.toFloat(), height.toFloat(), dotX)
        val behind = source
        if (Build.VERSION.SDK_INT >= 31 && behind != null && canvas.isHardwareAccelerated) drawBlur(canvas, behind)
        canvas.drawPath(outline, tint)
        canvas.drawPath(outline, edge)
        if (dotX >= 0f) {
            canvas.drawCircle(dotX, bubbleCy + 3f * density, bubbleR, bubbleShadow)
            canvas.drawCircle(dotX, bubbleCy, bubbleR, bubble)
        }
    }

    private companion object {
        /** Where the bubble was on the last screen; each tab is its own activity. */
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
