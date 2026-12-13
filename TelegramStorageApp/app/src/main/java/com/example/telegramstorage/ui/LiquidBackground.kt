package com.example.telegramstorage.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.sin

/** The design's mint (or other) mesh with four slowly drifting liquid drops, used as the window background. */
class LiquidBackground(private val palette: Int, private val density: Float) : Drawable() {
    private val c = PALETTES[palette].second
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var base: Shader? = null
    private var pools = emptyList<Shader>()
    private var drops = emptyList<Shader>()
    private var last = 0L

    // Follows the system animator setting: with animations off the drops stay still.
    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            if (now - last >= 33) {
                last = now
                invalidateSelf()
                mirrors.forEach { it.invalidate() }
            }
        }
    }

    fun start() { if (!ticker.isStarted) ticker.start() }
    fun stop() = ticker.cancel()

    private fun alpha(color: Int, a: Int) = color and 0x00FFFFFF or (a shl 24)

    private fun pool(x: Float, y: Float, r: Float, color: Int, a: Int): Shader =
        RadialGradient(x, y, r, alpha(color, a), alpha(color, 0), Shader.TileMode.CLAMP)

    override fun onBoundsChange(bounds: Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0 || h <= 0) return
        val (gd, g0, g1, g2, ga) = c
        base = LinearGradient(0f, 0f, 0f, h, intArrayOf(gd, g0, gd), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)
        pools = listOf(
            pool(w, 0f, h * .52f, g1, 242), pool(0f, h * .55f, h * .5f, g0, 255),
            pool(w * .15f, h * 1.05f, h * .56f, g2, 230), pool(w, h, h * .36f, ga, 190),
        )
        // Each drop is a unit circle with a soft edge; draw() scales and moves it.
        drops = listOf(g2 to g1, ga to g2, g2 to g1, ga to g1).map { (a, b) ->
            RadialGradient(-.3f, -.3f, 1.3f, intArrayOf(alpha(a, 220), alpha(b, 150), alpha(b, 0)),
                floatArrayOf(0f, .72f, 1f), Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        paint.shader = base ?: return
        canvas.drawRect(bounds, paint)
        pools.forEach { paint.shader = it; canvas.drawRect(bounds, paint) }
        val t = SystemClock.uptimeMillis() / 1000.0
        DROPS.forEachIndexed { i, d ->
            val p = t * 6.283 / d[4] + i * 1.7
            canvas.save()
            canvas.translate(w * d[0] + (sin(p) * 44 * density).toFloat(), h * d[1] + (sin(p * .7) * 38 * density).toFloat())
            canvas.rotate((sin(p * .5) * 90).toFloat())
            val s = (1 + sin(p * 1.3) * .12).toFloat()
            canvas.scale(d[2] * density * s, d[3] * density / s)
            paint.shader = drops[i]
            canvas.drawCircle(0f, 0f, 1f, paint)
            canvas.restore()
        }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object Theme : Application.ActivityLifecycleCallbacks {
        /** Name to (base, deep, mid, light, accent), from the design. */
        private val PALETTES = listOf(
            "Mint" to intArrayOf(-0xf4e9ed, -0xe0c4cb, -0xc195a1, -0xa06475, -0x25897),
            "Forest" to intArrayOf(-0xf9ecf1, -0xf3c4d2, -0xe0a2b7, -0xa0659e, -0x25897),
            "Ember" to intArrayOf(-0xedf9fd, -0xb5ebf8, -0x65c5f4, -0x1f8fe1, -0x4c95),
            "Lilac" to intArrayOf(-0xf1f5e4, -0xd4deb0, -0xa4b56a, -0x708730, -0x25897),
            "Dusk" to intArrayOf(-0xfaf4dc, -0xf4e095, -0xe89627, -0xd06401, -0x65737),
        )
        // centre x, centre y (fractions of the screen), radius x, radius y (dp), period (s)
        private val DROPS = arrayOf(
            floatArrayOf(.08f, .2f, 125f, 115f, 24f), floatArrayOf(.96f, .42f, 95f, 110f, 20f),
            floatArrayOf(.2f, .72f, 115f, 105f, 30f), floatArrayOf(.78f, .9f, 75f, 80f, 18f),
        )
        private val live = WeakHashMap<Activity, LiquidBackground>()
        private val mirrors: MutableSet<View> = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

        /** [view] draws its own copy of this background, so it redraws whenever the drops move. */
        fun mirror(view: View) {
            mirrors.add(view)
        }

        /** The selected palette: base, deep, mid, light, accent. */
        fun colors(context: Context): IntArray = colors(selected(context))
        fun colors(index: Int): IntArray = PALETTES[index].second.copyOf()
        val names get() = PALETTES.map { it.first }.toTypedArray()
        private fun prefs(context: Context) = context.getSharedPreferences("look", Context.MODE_PRIVATE)
        fun selected(context: Context) = prefs(context).getInt("palette", 0).coerceIn(PALETTES.indices)
        fun select(activity: Activity, index: Int) {
            prefs(activity).edit().putInt("palette", index).apply()
            activity.recreate()
        }

        override fun onActivityStarted(activity: Activity) {
            if (activity.javaClass.simpleName.contains("Viewer")) return // viewers stay plain
            val index = selected(activity)
            val bg = live[activity]?.takeIf { it.palette == index }
                ?: LiquidBackground(index, activity.resources.displayMetrics.density).also {
                    live[activity]?.stop()
                    live[activity] = it
                    activity.window.setBackgroundDrawable(it)
                }
            bg.start()
        }

        override fun onActivityStopped(activity: Activity) { live[activity]?.stop() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) { live.remove(activity) }
    }
}
