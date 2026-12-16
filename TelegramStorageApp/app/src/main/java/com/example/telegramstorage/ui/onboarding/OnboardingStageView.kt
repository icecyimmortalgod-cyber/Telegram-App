package com.example.telegramstorage.ui.onboarding

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.example.telegramstorage.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The animated stage of the onboarding: colour glow, ring of words, folder frames, particles and
 * lock flash. A line-for-line port of the canvas code in the approved HTML design; all geometry is
 * in dp (the design's CSS pixels).
 */
class OnboardingStageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Called every frame with the position in pages, so the screen can fade its text. */
    var onPosition: ((Float) -> Unit)? = null

    /** Called when the lock closes on the last page. */
    var onLock: (() -> Unit)? = null

    var position = 0f
        private set

    private val density = resources.displayMetrics.density
    private val frames = OnboardingFrames(context.assets)
    private val still = Settings.Global.getFloat(
        context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
    ) == 0f

    private var animFrom = 0f
    private var animTo = 0f
    private var animStart = 0L
    private var animDuration = 0L

    private var startedAt = 0L
    private var wordsBornAt = 0L
    private var lastFrameAt = 0L
    private var lastPage = -1
    private var lockArmed = true
    private var flashAt = -10_000L

    private var tiltX = 0f
    private var tiltY = 0f
    private var shownTiltX = 0f
    private var shownTiltY = 0f
    private var downX = 0f
    private var downT = 0f
    private var dragging = false

    private val composite = Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888)
    private val compositeCanvas = Canvas(composite)
    private var compositeKey = -1L

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frameCopy = Paint(Paint.FILTER_BITMAP_FLAG)
    private val folder = Paint(Paint.FILTER_BITMAP_FLAG)
    private val additive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = ResourcesCompat.getFont(context, R.font.onboarding_anton)
    }
    private val skew = Matrix()
    private val skewValues = FloatArray(9)
    private val rect = RectF()
    private val charWidths = HashMap<Char, Float>()
    private var charWidthSize = 0f

    private val ticker = object : Runnable {
        override fun run() {
            step()
            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        // The frames have a near-black background which must disappear into the glow. LIGHTEN does
        // that, but hardware canvases only support it from Android 9; older phones subtract the
        // background colour and SCREEN the result, which looks the same.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            folder.xfermode = PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
        } else {
            folder.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            folder.colorFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        1f, 0f, 0f, 0f, -12f,
                        0f, 1f, 0f, 0f, -23f,
                        0f, 0f, 1f, 0f, -16f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
    }

    /** Animates to [page] with the design's timing. */
    fun goTo(page: Int) {
        val duration = OnboardingMotion.durationMs(position, page.toFloat())
        if (duration == 0L) {
            animDuration = 0
            position = page.toFloat()
        } else {
            animFrom = position
            animTo = page.toFloat()
            animStart = SystemClock.uptimeMillis()
            animDuration = duration
        }
    }

    /** Shows [page] at once (after the screen is recreated). */
    fun jumpTo(page: Int) {
        animDuration = 0
        position = page.toFloat()
        if (page == OnboardingMotion.PAGES - 1) lockArmed = false
    }

    /** Moves the scene by a change in the phone's tilt, in degrees. */
    fun tilt(rollDelta: Float, pitchDelta: Float) {
        if (still) return
        tiltX = clampTilt(tiltX + rollDelta * 1.2f)
        tiltY = clampTilt(tiltY + pitchDelta * 0.8f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        frames.start()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        frames.stop()
        compositeKey = -1
        super.onDetachedFromWindow()
    }

    /** The animation runs only while the window is on screen. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(ticker)
        lastFrameAt = 0
        if (visibility == VISIBLE) postOnAnimation(ticker)
    }

    /** Advances one animation frame. Runs before layout and drawing, so listeners may change views. */
    private fun step() {
        val now = SystemClock.uptimeMillis()
        if (startedAt == 0L) {
            startedAt = now
            wordsBornAt = now
        }
        // The design eases the tilt per 60 Hz frame; scale so 90/120 Hz screens move at the same speed.
        val steps = if (lastFrameAt == 0L) 1f else ((now - lastFrameAt) / (1000f / 60f)).coerceIn(0f, 4f)
        lastFrameAt = now

        if (animDuration > 0) {
            val progress = ((now - animStart).toFloat() / animDuration).coerceIn(0f, 1f)
            position = animFrom + (animTo - animFrom) * progress
            if (progress >= 1f) animDuration = 0
        }
        val page = position.roundToInt()
        if (page != lastPage) {
            if (lastPage != -1) wordsBornAt = now
            lastPage = page
        }

        val follow = 1f - 0.92f.pow(steps)
        shownTiltX += (tiltX - shownTiltX) * follow
        shownTiltY += (tiltY - shownTiltY) * follow
        val decay = 0.99f.pow(steps)
        tiltX *= decay
        tiltY *= decay

        if (position < 1.4f) lockArmed = true
        if (lockArmed && position >= 1.65f) {
            lockArmed = false
            flashAt = now
            onLock?.invoke()
        }
        onPosition?.invoke(position)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val width = width / density
        val height = height / density
        if (width <= 0f) return false
        val x = event.x / density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animDuration = 0
                dragging = true
                downX = x
                downT = position
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                tiltX = clampTilt((x - width / 2) / width * 32)
                tiltY = clampTilt((event.y / density - height / 2) / height * 32)
                position = (downT + (downX - x) / width).coerceIn(0f, (OnboardingMotion.PAGES - 1).toFloat())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                goTo(OnboardingMotion.settleTarget(downT, position, downX - x))
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val t = position

        val w = width / density
        val h = height / density
        val fw = min(w, h * 0.56f)
        val fh = fw * FRAME_H / FRAME_W
        val cy = h * 0.5f

        canvas.save()
        canvas.scale(density, density)
        canvas.drawColor(BACKGROUND)
        drawGlow(canvas, t, w, h, cy, now)
        drawRing(canvas, false, t, w, cy, now)

        drawShadow(canvas, w, cy, fw, now)
        drawParticles(canvas, t, w, cy, fw, now)
        drawFolder(canvas, t, w, cy, fw, fh, now)
        drawLockFlash(canvas, w, h, cy, fw, now)
        drawRing(canvas, true, t, w, cy, now)
        canvas.restore()

    }

    private fun drawGlow(canvas: Canvas, t: Float, w: Float, h: Float, cy: Float, now: Long) {
        val u = t.coerceIn(0f, 2f)
        val i = min(1, floor(u).toInt())
        val f = u - i
        val from = GLOW[i]
        val to = GLOW[i + 1]
        val color = Color.rgb(
            mix(Color.red(from), Color.red(to), f),
            mix(Color.green(from), Color.green(to), f),
            mix(Color.blue(from), Color.blue(to), f),
        )
        val dx = w / 2 + if (still) 0f else sin(now / 3200f) * w * 0.12f
        val dy = cy + if (still) 0f else cos(now / 2700f) * h * 0.04f
        glowSpot(canvas, dx, dy, h * 0.6f, color, 0.34f, w, h)
        glowSpot(canvas, w * 0.15f, h * 0.98f, h * 0.45f, color, 0.14f, w, h)
    }

    private fun glowSpot(
        canvas: Canvas, x: Float, y: Float, radius: Float, color: Int, alpha: Float, w: Float, h: Float,
    ) {
        if (radius <= 0f) return
        fill.color = Color.BLACK
        fill.shader = RadialGradient(
            x, y, radius,
            intArrayOf(withAlpha(color, alpha), withAlpha(color, alpha * 0.3f), withAlpha(color, 0f)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private fun drawShadow(canvas: Canvas, w: Float, cy: Float, fw: Float, now: Long) {
        if (fw <= 0f) return
        val bob = if (still) 0f else sin(now / 900f)
        canvas.save()
        canvas.translate(w / 2 + shownTiltX * 0.6f, cy + fw * 0.37f)
        canvas.scale(1 + bob * 0.03f, 0.16f)
        fill.color = Color.BLACK
        fill.shader = RadialGradient(
            0f, 0f, fw * 0.42f,
            withAlpha(Color.BLACK, 0.38f - bob * 0.05f), Color.TRANSPARENT, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(0f, 0f, fw * 0.42f, fill)
        fill.shader = null
        canvas.restore()
    }

    /** Small squares flying into the folder, only around the second page. */
    private fun drawParticles(canvas: Canvas, t: Float, w: Float, cy: Float, fw: Float, now: Long) {
        val presence = max(0f, 1 - abs(t - 1) * 2.2f)
        if (still || presence <= 0f) return
        for (i in 0 until 8) {
            val phase = (now / 2200f + i / 8f) % 1f
            val eased = phase * phase
            val angle = i * 2.4f + 0.5f
            val distance = fw * (0.55f * (1 - eased) + 0.04f)
            val size = fw * 0.11f * (1 - eased * 0.7f)
            val alpha = presence * sin(PI.toFloat() * min(1f, phase * 1.15f)) * 0.85f
            canvas.save()
            canvas.translate(
                w / 2 + shownTiltX + cos(angle) * distance * 1.05f,
                cy + shownTiltY - fw * 0.05f + sin(angle) * distance * 0.85f,
            )
            canvas.rotate(degrees(angle + phase * 3))
            fill.color = withAlpha(PARTICLES[i % 4], alpha)
            rect.set(-size / 2, -size / 2, size / 2, size / 2)
            canvas.drawRoundRect(rect, size * 0.22f, size * 0.22f, fill)
            canvas.restore()
        }
    }

    private fun drawFolder(
        canvas: Canvas, t: Float, w: Float, cy: Float, fw: Float, fh: Float, now: Long,
    ) {
        if (!updateComposite(t)) return
        canvas.save()
        canvas.translate(
            w / 2 + shownTiltX,
            cy + shownTiltY + if (still) 0f else sin(now / 900f) * 8,
        )
        if (!still) {
            val swell = sin(PI.toFloat() * (t % 1))
            val p = min(1f, (now - startedAt) / 900f)
            val sinceLock = (now - flashAt) / 700f
            val pop = 0.6f + 0.4f * (1 + 2.7f * (p - 1).pow(3) + 1.7f * (p - 1).pow(2))
            val shake = if (sinceLock >= 0f && sinceLock < 1f) {
                sin(sinceLock * 9.4f) * exp(-sinceLock * 5) * 0.06f
            } else {
                0f
            }
            val zoom = pop * (1 + swell * 0.14f) * (1 + shake)
            canvas.rotate(degrees(sin(now / 1300f) * 0.025f - swell * 0.14f))
            canvas.scale(zoom, zoom)
        }
        rect.set(-fw / 2, -fh * 0.563f, fw / 2, fh * (1 - 0.563f))
        canvas.drawBitmap(composite, null, rect, folder)
        canvas.restore()
    }

    /** Cross-fades the two frames around [t] off screen. Returns false until a frame has loaded. */
    private fun updateComposite(t: Float): Boolean {
        val position = OnboardingMotion.framePosition(t)
        val first = position.toInt()
        val second = OnboardingMotion.nextFrame(t)
        frames.moveTo(first)

        var a = frames.get(first)
        var b = frames.get(second)
        var key: Long
        var blend = ((position - first) * 255).roundToInt().coerceIn(0, 255)
        if (a != null && b != null) {
            key = first * 1_000_000L + second * 1000L + blend
        } else {
            val near = frames.nearest(first) ?: return compositeKey >= 0
            a = frames.get(near) ?: return compositeKey >= 0
            b = a
            blend = 0
            key = near * 1_000_000L + near * 1000L
        }
        if (key != compositeKey) {
            compositeKey = key
            frameCopy.alpha = 255
            compositeCanvas.drawBitmap(a, 0f, 0f, frameCopy)
            frameCopy.alpha = blend
            compositeCanvas.drawBitmap(b, 0f, 0f, frameCopy)
        }
        return true
    }

    private fun drawLockFlash(
        canvas: Canvas, w: Float, h: Float, cy: Float, fw: Float, now: Long,
    ) {
        val g = (now - flashAt) / 900f
        if (g < 0f || g >= 1f || still || fw <= 0f) return
        additive.color = Color.BLACK
        additive.shader = RadialGradient(
            w / 2 + fw * 0.09f, cy + fw * 0.08f, fw * (0.15f + 0.3f * g),
            withAlpha(LOCK_FLASH, 0.55f * sin(PI.toFloat() * g)), withAlpha(LOCK_FLASH, 0f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, additive)
        additive.shader = null
    }

    /** Words on a tilted cylinder around the folder; [front] picks the half nearer to the viewer. */
    private fun drawRing(canvas: Canvas, front: Boolean, t: Float, w: Float, cy: Float, now: Long) {
        if (w <= 0f) return
        val radius = w * 0.43f
        val tilt = w * 0.085f
        val fontSize = w * 0.13f
        // Text is measured and drawn at device-pixel size, then scaled back, to stay sharp.
        words.textSize = fontSize * density
        if (charWidthSize != words.textSize) {
            charWidths.clear()
            charWidthSize = words.textSize
        }
        val metrics = words.fontMetrics
        // Same vertical centring as the design's canvas textBaseline "middle": the middle of the em box.
        val baseline = fontSize * (-metrics.ascent / (metrics.descent - metrics.ascent) - 0.5f)

        for ((page, rows) in WORDS.withIndex()) {
            val pageAlpha = 1 - abs(t - page) * 1.7f
            if (pageAlpha <= 0f) continue
            rows.forEachIndexed { r, word ->
                val sway = if (still) 0f else (now - wordsBornAt) / 1500f + r * 0.3f
                val entry = if (still) 0f else (1 - (now - wordsBornAt - r * 140) / 1000f).coerceIn(0f, 1f)
                val spin = (t - page) * 3.6f + entry * entry * entry * 2.2f
                var total = 0f
                for (ch in word) total += charWidth(ch)
                for (half in 0..1) {
                    var u = -total / 2
                    for (ch in word) {
                        val cw = charWidth(ch)
                        val angle = (u + cw / 2) / radius + sway + spin + half * PI.toFloat()
                        val k = cos(angle)
                        u += cw
                        if ((k > 0) != front) continue
                        val alpha = pageAlpha * if (front) 0.55f + 0.45f * k else 0.22f
                        words.color = withAlpha(if (front) WORD_FRONT else WORD_BACK, alpha)
                        canvas.save()
                        canvas.translate(
                            w / 2 - shownTiltX * 0.7f + radius * sin(angle),
                            cy + (r - (rows.size - 1) / 2f) * (if (page != 0) w * 0.5f else fontSize * 1.12f) +
                                tilt * (k - 1) + tilt / 2,
                        )
                        skewValues[Matrix.MSCALE_X] = k
                        skewValues[Matrix.MSKEW_X] = 0f
                        skewValues[Matrix.MTRANS_X] = 0f
                        skewValues[Matrix.MSKEW_Y] = -sin(angle) * tilt / radius
                        skewValues[Matrix.MSCALE_Y] = 1f
                        skewValues[Matrix.MTRANS_Y] = 0f
                        skewValues[Matrix.MPERSP_0] = 0f
                        skewValues[Matrix.MPERSP_1] = 0f
                        skewValues[Matrix.MPERSP_2] = 1f
                        skew.setValues(skewValues)
                        canvas.concat(skew)
                        canvas.translate(-cw / 2, baseline)
                        canvas.scale(1 / density, 1 / density)
                        canvas.drawText(ch.toString(), 0f, 0f, words)
                        canvas.restore()
                    }
                }
            }
        }
    }

    private fun charWidth(ch: Char): Float =
        charWidths.getOrPut(ch) { words.measureText(ch.toString()) } / density

    private fun clampTilt(value: Float) = value.coerceIn(-14f, 14f)

    private fun degrees(radians: Float) = radians * 180f / PI.toFloat()

    private fun mix(from: Int, to: Int, f: Float) = (from + (to - from) * f).roundToInt()

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).roundToInt() shl 24)

    private companion object {
        const val FRAME_W = 540
        const val FRAME_H = 816
        val BACKGROUND = Color.rgb(10, 22, 16)
        val GLOW = intArrayOf(Color.rgb(253, 167, 105), Color.rgb(42, 171, 238), Color.rgb(64, 214, 160))
        val PARTICLES = intArrayOf(
            Color.rgb(0xFD, 0xA7, 0x69), Color.rgb(0x2A, 0xAB, 0xEE),
            Color.rgb(0xF6, 0xF3, 0xEC), Color.rgb(0x7B, 0xD8, 0xB0),
        )
        val WORD_FRONT = Color.rgb(0xF6, 0xF3, 0xEC)
        val WORD_BACK = Color.rgb(0xFD, 0xA7, 0x69)
        val LOCK_FLASH = Color.rgb(253, 167, 105)

        // Part of the artwork (drawn letter by letter), so not in strings.xml.
        val WORDS = listOf(
            listOf("ALL YOUR", "FILES IN", "ONE PLACE"),
            listOf("BACKED UP", "BY ITSELF"),
            listOf("SAFE AND", "LOCKED"),
        )
    }
}
