package com.example.telegramstorage.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.example.telegramstorage.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * The cloud buddy of the home card, drawn in code (no image files). One face per [Mood]; each one loops a small
 * animation. With the system's animations switched off it shows a still picture instead.
 *
 * Everything is drawn in a 100 x 100 box that is scaled to the view.
 */
class CloudBuddyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mood(val periodMs: Long) {
        /** Calm, smiling. */
        HAPPY(3200),

        /** Animated, working. */
        BUSY(1400),

        /** Yawning, waiting for Wi-Fi. */
        SLEEPY(3600),

        /** Concerned face, an upload failed. */
        WORRIED(700),

        /** Messy cloud, lots of dust. */
        CLUTTERED(4000),

        /** Happy bounce. */
        CELEBRATING(800),
    }

    private var mood = Mood.HAPPY

    /** Position in the loop, 0..1. */
    private var t = STILL_PHASE

    private val bodyColorNormal = context.getColor(R.color.buddy_body)
    private val bodyColorDusty = context.getColor(R.color.buddy_body_dusty)
    private val primaryColor = context.getColor(R.color.primary)

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3f; color = context.getColor(R.color.buddy_outline)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = context.getColor(R.color.buddy_face)
    }
    private val inkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = context.getColor(R.color.buddy_face) }
    private val cheek = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = context.getColor(R.color.buddy_cheek); alpha = 150 }
    private val drop = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = context.getColor(R.color.buddy_drop) }
    private val dust = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = bodyColorDusty }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = primaryColor }
    private val sparkle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val zee = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = context.getColor(R.color.text_secondary); textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val oval = RectF()
    private val path = Path()

    private val eyeXs = floatArrayOf(40f, 60f)
    private val sparkleXs = floatArrayOf(14f, 86f, 92f, 8f, 50f)
    private val sparkleYs = floatArrayOf(30f, 24f, 58f, 62f, 6f)

    private val sparkleColors = intArrayOf(
        context.getColor(R.color.progress),
        primaryColor,
        context.getColor(R.color.accent),
        context.getColor(R.color.buddy_drop),
        context.getColor(R.color.success),
    )

    private val loop = ValueAnimator.ofFloat(0f, 1f).apply {
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    fun setMood(newMood: Mood) {
        if (newMood == mood) return
        mood = newMood
        restart()
        invalidate()
    }

    private fun animationsOn(): Boolean =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    private fun restart() {
        loop.cancel()
        t = STILL_PHASE
        if (isAttachedToWindow && isShown && windowVisibility == VISIBLE && animationsOn()) {
            loop.duration = mood.periodMs
            loop.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restart()
    }

    override fun onDetachedFromWindow() {
        loop.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown && visibility == VISIBLE) restart() else loop.cancel()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown) restart() else loop.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height) / 100f
        if (s <= 0f) return
        canvas.save()
        canvas.translate((width - 100f * s) / 2f, (height - 100f * s) / 2f)
        canvas.scale(s, s)

        val wave = sin(t * TWO_PI).toFloat()
        var dx = 0f
        var dy = 0f
        var sx = 1f
        var sy = 1f
        var rotate = 0f
        var lift = 0f // 0..1, how high off the ground (for the shadow)
        when (mood) {
            Mood.HAPPY -> { sy = 1f + 0.02f * wave; dy = -0.8f * wave }
            Mood.BUSY -> { dy = -1.5f * abs(wave) }
            Mood.SLEEPY -> { sy = 1f + 0.04f * wave; sx = 1f - 0.015f * wave }
            Mood.WORRIED -> { dx = 1.2f * sin(t * TWO_PI * 3).toFloat() }
            Mood.CLUTTERED -> { rotate = -4f + 0.8f * wave }
            Mood.CELEBRATING -> {
                val hop = abs(sin(t * PI)).toFloat() // one hop per loop
                lift = hop
                dy = -14f * hop
                sy = 1f - 0.08f * (1f - hop)
                sx = 1f + 0.06f * (1f - hop)
            }
        }

        // Shadow on the ground.
        inkFill.alpha = (34 * (1f - 0.5f * lift)).toInt()
        oval.set(50f - 27f * (1f - 0.25f * lift), 87f, 50f + 27f * (1f - 0.25f * lift), 93f)
        canvas.drawOval(oval, inkFill)
        inkFill.alpha = 255

        // Things around the cloud that do not move with it.
        when (mood) {
            Mood.BUSY -> drawWorkingDots(canvas)
            Mood.CLUTTERED -> drawSpecks(canvas, wave)
            Mood.CELEBRATING -> drawSparkles(canvas)
            Mood.SLEEPY -> drawZees(canvas)
            else -> Unit
        }

        // The cloud and its face.
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(sx, sy, 50f, 80f)
        if (rotate != 0f) canvas.rotate(rotate, 50f, 66f)
        body.color = if (mood == Mood.CLUTTERED) bodyColorDusty else bodyColorNormal
        drawCloud(canvas, outline)
        drawCloud(canvas, body)
        when (mood) {
            Mood.HAPPY -> drawHappyFace(canvas)
            Mood.BUSY -> drawBusyFace(canvas)
            Mood.SLEEPY -> drawSleepyFace(canvas)
            Mood.WORRIED -> drawWorriedFace(canvas)
            Mood.CLUTTERED -> drawMessyFace(canvas)
            Mood.CELEBRATING -> drawCelebratingFace(canvas)
        }
        canvas.restore()
        canvas.restore()
    }

    private fun drawCloud(canvas: Canvas, paint: Paint) {
        oval.set(14f, 52f, 88f, 80f)
        canvas.drawRoundRect(oval, 14f, 14f, paint)
        canvas.drawCircle(33f, 54f, 17f, paint)
        canvas.drawCircle(52f, 42f, 22f, paint)
        canvas.drawCircle(71f, 55f, 16f, paint)
    }

    // ---- faces ----

    private fun eyes(canvas: Canvas, lookX: Float = 0f, open: Float = 1f) {
        for (cx in eyeXs) {
            oval.set(cx - 3.2f + lookX, 60f - 3.4f * open, cx + 3.2f + lookX, 60f + 3.4f * open)
            canvas.drawOval(oval, inkFill)
        }
    }

    private fun cheeks(canvas: Canvas) {
        canvas.drawCircle(32f, 68f, 4f, cheek)
        canvas.drawCircle(68f, 68f, 4f, cheek)
    }

    private fun drawHappyFace(canvas: Canvas) {
        val blink = if (t in 0.92f..0.98f) 0.15f else 1f
        eyes(canvas, open = blink)
        cheeks(canvas)
        oval.set(42f, 60f, 58f, 74f)
        canvas.drawArc(oval, 20f, 140f, false, ink)
    }

    private fun drawBusyFace(canvas: Canvas) {
        eyes(canvas, lookX = 2f * sin(t * TWO_PI).toFloat()) // looking back and forth: concentrating
        canvas.drawCircle(50f, 70f, 2.2f, ink)
    }

    private fun drawSleepyFace(canvas: Canvas) {
        // Heavy lids: closed eyes curved downwards.
        for (cx in eyeXs) {
            oval.set(cx - 5f, 56f, cx + 5f, 64f)
            canvas.drawArc(oval, 20f, 140f, false, ink)
        }
        // The yawn: the mouth opens wide and closes again.
        val yawn = ((sin(t * TWO_PI - PI / 2) + 1) / 2).toFloat()
        oval.set(50f - (3.5f + 3f * yawn), 71f - (2.5f + 4.5f * yawn) / 2, 50f + (3.5f + 3f * yawn), 71f + (2.5f + 4.5f * yawn) / 2 + 2f * yawn)
        canvas.drawOval(oval, inkFill)
    }

    private fun drawWorriedFace(canvas: Canvas) {
        eyes(canvas)
        // Brows tilt up towards the middle.
        canvas.drawLine(33f, 55f, 44f, 51f, ink)
        canvas.drawLine(56f, 51f, 67f, 55f, ink)
        // Frown.
        oval.set(42f, 69f, 58f, 81f)
        canvas.drawArc(oval, 205f, 130f, false, ink)
        // A sweat drop.
        val bob = 1.5f * sin(t * TWO_PI).toFloat()
        path.reset()
        path.moveTo(75f, 41f + bob)
        path.lineTo(71.6f, 49f + bob)
        path.lineTo(78.4f, 49f + bob)
        path.close()
        canvas.drawPath(path, drop)
        canvas.drawCircle(75f, 51f + bob, 3.4f, drop)
    }

    private fun drawMessyFace(canvas: Canvas) {
        // Smudges and a few stray tufts.
        inkFill.alpha = 45
        canvas.drawCircle(30f, 67f, 5f, inkFill)
        canvas.drawCircle(70f, 50f, 4f, inkFill)
        inkFill.alpha = 255
        ink.alpha = 160
        ink.strokeWidth = 2.5f
        canvas.drawLine(44f, 22f, 40f, 13f, ink)
        canvas.drawLine(52f, 20f, 54f, 10f, ink)
        canvas.drawLine(60f, 22f, 66f, 14f, ink)
        ink.alpha = 255
        ink.strokeWidth = 3f
        // Tired eyes: the lower half of each eye only, the right one smaller.
        oval.set(36.8f, 56.6f, 43.2f, 63.4f)
        canvas.drawArc(oval, 0f, 180f, true, inkFill)
        oval.set(57.8f, 57.8f, 62.2f, 62.2f)
        canvas.drawArc(oval, 0f, 180f, true, inkFill)
        // A wobbly mouth.
        path.reset()
        path.moveTo(41f, 71f)
        path.quadTo(45.5f, 66.5f, 50f, 71f)
        path.quadTo(54.5f, 75.5f, 59f, 71f)
        canvas.drawPath(path, ink)
    }

    private fun drawCelebratingFace(canvas: Canvas) {
        // Happy eyes: upside-down U shapes.
        for (cx in eyeXs) {
            oval.set(cx - 5f, 56f, cx + 5f, 66f)
            canvas.drawArc(oval, 200f, 140f, false, ink)
        }
        cheeks(canvas)
        oval.set(41f, 61f, 59f, 79f)
        canvas.drawArc(oval, 0f, 180f, true, inkFill)
    }

    // ---- things around the cloud ----

    private fun drawWorkingDots(canvas: Canvas) {
        val active = floor(t * 3f).toInt().coerceIn(0, 2)
        dots.color = primaryColor
        for (i in 0..2) {
            dots.alpha = if (i == active) 255 else 90
            canvas.drawCircle(38f + 12f * i, 10f, if (i == active) 4f else 3f, dots)
        }
    }

    private fun drawSpecks(canvas: Canvas, wave: Float) {
        canvas.drawCircle(12f, 30f + 2f * wave, 2.6f, dust)
        canvas.drawCircle(88f, 36f - 2f * wave, 2f, dust)
        canvas.drawCircle(20f, 86f - 1.5f * wave, 2f, dust)
        canvas.drawCircle(82f, 84f + 1.5f * wave, 3f, dust)
        canvas.drawCircle(92f, 62f + wave, 1.6f, dust)
    }

    private fun drawSparkles(canvas: Canvas) {
        for (i in sparkleXs.indices) {
            val twinkle = 0.55f + 0.45f * sin((t + i * 0.2f) * TWO_PI).toFloat()
            sparkle.color = sparkleColors[i % sparkleColors.size]
            drawStar(canvas, sparkleXs[i], sparkleYs[i], 6f * twinkle, sparkle)
        }
    }

    private fun drawStar(canvas: Canvas, x: Float, y: Float, r: Float, paint: Paint) {
        path.reset()
        path.moveTo(x, y - r)
        path.quadTo(x, y, x + r, y)
        path.quadTo(x, y, x, y + r)
        path.quadTo(x, y, x - r, y)
        path.quadTo(x, y, x, y - r)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun drawZees(canvas: Canvas) {
        for (k in 0..1) {
            val f = (t + k * 0.5f) % 1f // each "z" drifts up and fades out, one half-loop apart
            zee.alpha = (255 * (1f - f)).toInt()
            zee.textSize = 11f + 4f * f
            canvas.drawText("z", 76f + 6f * f, 38f - 16f * f, zee)
        }
    }

    private companion object {
        const val TWO_PI = (2 * PI).toFloat()

        /** The pose shown when animations are off. */
        const val STILL_PHASE = 0.25f
    }
}
