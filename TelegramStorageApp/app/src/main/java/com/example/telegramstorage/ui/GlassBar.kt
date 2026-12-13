package com.example.telegramstorage.ui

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
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.RequiresApi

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

/** The floating glass pill at the bottom. Below Android 12 it is a tinted pill without blur. */
class GlassBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    /** The content to blur behind the bar. */
    var source: BlurSource? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val pill = Path()
    private val bounds = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x52FFFFFF
    }
    private val blurred: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("glassBar") else null

    init {
        setWillNotDraw(false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LiquidBackground.mirror(this)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        pill.reset()
        pill.addRoundRect(bounds, h / 2f, h / 2f, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val behind = source
        val blur = Build.VERSION.SDK_INT >= 31 && behind != null && canvas.isHardwareAccelerated
        if (blur && Build.VERSION.SDK_INT >= 31 && behind != null) drawBlur(canvas, behind)
        // Without blur the tint is stronger, so text passing under the bar does not fight the icons.
        fill.color = if (blur) 0x2414241F else 0xE614241F.toInt()
        canvas.drawPath(pill, fill)
        fill.color = 0x14FFFFFF
        canvas.drawPath(pill, fill)
        bounds.inset(density / 2, density / 2)
        canvas.drawRoundRect(bounds, bounds.height() / 2, bounds.height() / 2, edge)
        bounds.inset(-density / 2, -density / 2)
    }

    @RequiresApi(31)
    private fun drawBlur(canvas: Canvas, behind: BlurSource) {
        val node = blurred ?: return
        val content = behind.node ?: return
        if (width == 0 || height == 0 || !content.hasDisplayList()) return
        val mine = IntArray(2).also { getLocationInWindow(it) }
        val theirs = IntArray(2).also { behind.getLocationInWindow(it) }
        node.setPosition(0, 0, width, height)
        node.setRenderEffect(RenderEffect.createBlurEffect(18f * density, 18f * density, Shader.TileMode.CLAMP))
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
