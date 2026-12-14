package com.example.telegramstorage.ui.main

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import com.example.telegramstorage.data.FileCategory

/**
 * A glass folder, as in design/index.html: a tinted back plate, three sheets peeking out and a frosted,
 * notched front with the name and one line under it. Drawn in a 164x132 grid and scaled to the width.
 * The frost is a small copy of the back and sheets stretched back up, so it works on every API level.
 */
class GlassFolderView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var category: FileCategory = FileCategory.OTHER
        set(value) {
            field = value
            frost = null
            invalidate()
        }
    var title: String = ""
        set(value) {
            field = value
            describe()
        }
    var subtitle: String = ""
        set(value) {
            field = value
            describe()
        }

    /** The Private Vault folder in the Upload to sheet: warm tint, name and line as usual, a lock instead of the arrow. */
    var vault = false
        set(value) {
            field = value
            frost = null
            invalidate()
        }

    /** Plain art, as on the welcome screen: the folder alone, with no name, line or arrow. */
    var art = false
        set(value) {
            field = value
            invalidate()
        }

    /** The vault screens' art: a lock on the front, no name and no arrow. */
    var locked = false
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WHITE
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(4f, 0f, 1f, 0x80000000.toInt())
    }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD9FFFFFF.toInt()
        textSize = 12.5f
    }
    private val rect = RectF()
    private val back = RectF(0f, 8f, 164f, 132f)
    private val bounds = RectF(0f, 0f, 164f, 132f)
    private val scene = Path()
    private val front = Path().apply {
        moveTo(0f, 62f)
        quadTo(0f, 44f, 18f, 44f)
        lineTo(68f, 44f)
        cubicTo(80f, 44f, 82f, 59f, 95f, 59f)
        lineTo(146f, 59f)
        quadTo(164f, 59f, 164f, 77f)
        lineTo(164f, 114f)
        quadTo(164f, 132f, 146f, 132f)
        lineTo(18f, 132f)
        quadTo(0f, 132f, 0f, 114f)
        close()
    }
    private var frost: Bitmap? = null

    private val tint: Int
        get() = if (vault) 0xFFFDA769.toInt() else when (category) {
            FileCategory.IMAGES -> 0xFFF2B16B.toInt()
            FileCategory.VIDEOS -> 0xFFB7A3E3.toInt()
            FileCategory.PDFS -> 0xFF86B88F.toInt()
            FileCategory.DOCUMENTS -> 0xFF8FD0C2.toInt()
            FileCategory.OTHER -> 0xFFAAB3AD.toInt()
        }

    private val backShader by lazy {
        LinearGradient(
            0f, 8f, 90f, 132f,
            ColorUtils.blendARGB(DEEP, tint, 0.78f), ColorUtils.blendARGB(DEEP, tint, 0.22f), Shader.TileMode.CLAMP,
        )
    }
    private val frontShader = LinearGradient(
        0f, 44f, 0f, 132f,
        intArrayOf(0x3DFFFFFF, 0x14FFFFFF, ColorUtils.setAlphaComponent(DEEP, 158)),
        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
    )

    init {
        isClickable = true
        isFocusable = true
    }

    private fun describe() {
        contentDescription = "$title, $subtitle"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fallback = (141 * resources.displayMetrics.density).toInt()
        val width = resolveSize(fallback, widthMeasureSpec)
        setMeasuredDimension(width, width * 132 / 164)
    }

    private val pressCurve = PathInterpolator(0.22f, 1.12f, 0.36f, 1f)

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val scale = if (isPressed) 0.96f else 1f
        animate().cancel()
        animate().scaleX(scale).scaleY(scale).setDuration(if (isPressed) 85L else 160L).setInterpolator(pressCurve).start()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        val blurred = frost ?: renderFrost().also { frost = it }
        canvas.save()
        canvas.scale(width / 164f, width / 164f)
        drawBehind(canvas)

        canvas.save()
        canvas.clipPath(front)
        canvas.drawBitmap(blurred, null, bounds, bitmapPaint)
        fill.color = ColorUtils.setAlphaComponent(tint, 66)
        canvas.drawPath(front, fill)
        fill.color = WHITE
        fill.shader = frontShader
        canvas.drawPath(front, fill)
        fill.shader = null
        canvas.restore()

        line.strokeWidth = if (isFocused) 3f else 1.5f
        line.color = if (isFocused) WHITE else 0x70FFFFFF
        canvas.drawPath(front, line)

        if (locked) {
            drawLock(canvas)
        } else if (!art) {
            drawLabel(canvas, title, titlePaint, 107f)
            drawLabel(canvas, subtitle, subPaint, 122f)
            if (vault) drawLockBadge(canvas) else drawArrow(canvas)
        }
        canvas.restore()
    }

    private fun renderFrost(): Bitmap {
        val small = Bitmap.createBitmap(21, 17, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(small)
        canvas.scale(21f / 164f, 17f / 132f)
        drawBehind(canvas)
        return small
    }

    private fun drawBehind(canvas: Canvas) {
        fill.color = WHITE
        fill.shader = backShader
        canvas.drawRoundRect(back, 18f, 18f, fill)
        fill.shader = null
        drawSheet(canvas, 18f, 18f, -9f, 0)
        drawSheet(canvas, 44f, 14f, -1f, 1)
        drawSheet(canvas, 62f, 22f, 8f, 2)
    }

    /** Images and videos peek out as little scenes; the other folders as written pages. */
    private fun drawSheet(canvas: Canvas, x: Float, y: Float, degrees: Float, index: Int) {
        val picture = category == FileCategory.IMAGES || category == FileCategory.VIDEOS
        canvas.save()
        canvas.rotate(degrees, x + 46f, y + 42f)
        rect.set(x, y, x + 92f, y + 84f)
        fill.color = if (picture) SCENES[(index + category.ordinal) % SCENES.size] else PAPER
        canvas.drawRoundRect(rect, 10f, 10f, fill)
        if (picture) {
            fill.color = SUN
            canvas.drawCircle(x + 24f + index * 18f, y + 24f, 10f, fill)
            scene.reset()
            scene.moveTo(x, y + 58f)
            scene.quadTo(x + 46f, y + 38f, x + 92f, y + 64f)
            scene.lineTo(x + 92f, y + 84f)
            scene.lineTo(x, y + 84f)
            scene.close()
            fill.color = 0x66000000
            canvas.drawPath(scene, fill)
        } else {
            line.strokeWidth = 5f
            line.color = 0x2E0B1613
            for (row in 0..3) {
                val top = y + 16f + row * 13f
                canvas.drawLine(x + 14f, top, x + 70f, top, line)
            }
        }
        canvas.restore()
    }

    private fun drawLabel(canvas: Canvas, text: String, paint: TextPaint, baseline: Float) {
        val shown = TextUtils.ellipsize(text, paint, 102f, TextUtils.TruncateAt.END)
        canvas.drawText(shown, 0, shown.length, 14f, baseline, paint)
    }

    private fun drawLock(canvas: Canvas) {
        line.strokeWidth = 3f
        line.color = WHITE
        rect.set(73f, 80f, 91f, 100f)
        canvas.drawArc(rect, 180f, 180f, false, line)
        canvas.drawLine(73f, 90f, 73f, 96f, line)
        canvas.drawLine(91f, 90f, 91f, 96f, line)
        fill.color = WHITE
        rect.set(68f, 95f, 96f, 115f)
        canvas.drawRoundRect(rect, 5f, 5f, fill)
    }

    /** Same white disc as the arrow, with a small lock in it. */
    private fun drawLockBadge(canvas: Canvas) {
        fill.color = WHITE
        canvas.drawCircle(139f, 105f, 15f, fill)
        line.strokeWidth = 1.8f
        line.color = DEEP
        rect.set(134.5f, 95.5f, 143.5f, 105f)
        canvas.drawArc(rect, 180f, 180f, false, line)
        canvas.drawLine(134.5f, 100f, 134.5f, 104f, line)
        canvas.drawLine(143.5f, 100f, 143.5f, 104f, line)
        fill.color = DEEP
        rect.set(132f, 103f, 146f, 114f)
        canvas.drawRoundRect(rect, 3f, 3f, fill)
    }

    private fun drawArrow(canvas: Canvas) {
        fill.color = WHITE
        canvas.drawCircle(139f, 105f, 15f, fill)
        line.strokeWidth = 1.8f
        line.color = DEEP
        canvas.drawLine(137f, 100f, 142f, 105f, line)
        canvas.drawLine(142f, 105f, 137f, 110f, line)
    }

    private companion object {
        const val WHITE = -1
        const val DEEP = 0xFF0B1613.toInt()
        const val PAPER = 0xFFEEF2F0.toInt()
        const val SUN = 0xFFF6C9A8.toInt()
        val SCENES = intArrayOf(0xFF0C3B2E.toInt(), 0xFF2A4D5E.toInt(), 0xFF6D9773.toInt(), 0xFF6B5A8C.toInt())
    }
}
