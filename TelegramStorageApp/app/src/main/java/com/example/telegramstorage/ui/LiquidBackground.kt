package com.example.telegramstorage.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.LruCache
import java.util.WeakHashMap

/**
 * The design's mesh with four liquid drops, used as the window background. It is painted once into a small bitmap
 * and then only copied: repainting full-screen gradients on every frame made scrolling and tab changes lag.
 */
class LiquidBackground(private val palette: Int, private val density: Float) : Drawable() {
    private val copy = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawBitmap(render(palette, bounds.width(), bounds.height(), density), null, bounds, copy)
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
            "Lilac" to intArrayOf(-0xf1f5e4, -0xd4deb0, -0xa4b56a, -0x708730, -0x25897),
        )
        // centre x, centre y (fractions of the screen), radius x, radius y (dp)
        private val DROPS = arrayOf(
            floatArrayOf(.08f, .2f, 125f, 115f), floatArrayOf(.96f, .42f, 95f, 110f),
            floatArrayOf(.2f, .72f, 115f, 105f), floatArrayOf(.78f, .9f, 75f, 80f),
        )
        /** The picture is soft gradients, so a quarter of the size in each direction looks the same. */
        private const val SCALE = 4
        private val cache = LruCache<String, Bitmap>(4)

        private fun alpha(color: Int, a: Int) = color and 0x00FFFFFF or (a shl 24)

        private fun render(palette: Int, width: Int, height: Int, density: Float): Bitmap {
            val key = "$palette:$width:$height"
            cache.get(key)?.let { return it }
            val bitmap = Bitmap.createBitmap(
                (width / SCALE).coerceAtLeast(1), (height / SCALE).coerceAtLeast(1), Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(bitmap)
            canvas.scale(1f / SCALE, 1f / SCALE)
            val w = width.toFloat()
            val h = height.toFloat()
            val (gd, g0, g1, g2, ga) = PALETTES[palette].second
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
            fun fill(shader: Shader) {
                paint.shader = shader
                canvas.drawRect(0f, 0f, w, h, paint)
            }
            fun pool(x: Float, y: Float, r: Float, color: Int, a: Int) =
                RadialGradient(x, y, r, alpha(color, a), alpha(color, 0), Shader.TileMode.CLAMP)
            fill(LinearGradient(0f, 0f, 0f, h, intArrayOf(gd, g0, gd), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP))
            fill(pool(w, 0f, h * .52f, g1, 242))
            fill(pool(0f, h * .55f, h * .5f, g0, 255))
            fill(pool(w * .15f, h * 1.05f, h * .56f, g2, 230))
            fill(pool(w, h, h * .36f, ga, 190))
            // Each drop is a unit circle with a soft edge, scaled into place.
            listOf(g2 to g1, ga to g2, g2 to g1, ga to g1).forEachIndexed { i, (inner, outer) ->
                val d = DROPS[i]
                canvas.save()
                canvas.translate(w * d[0], h * d[1])
                canvas.scale(d[2] * density, d[3] * density)
                paint.shader = RadialGradient(
                    -.3f, -.3f, 1.3f, intArrayOf(alpha(inner, 190), alpha(outer, 110), alpha(outer, 0)),
                    floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP, // soft falloff: no hard edge on the drops
                )
                canvas.drawCircle(0f, 0f, 1f, paint)
                canvas.restore()
            }
            cache.put(key, bitmap)
            return bitmap
        }

        private val live = WeakHashMap<Activity, LiquidBackground>()

        /** The selected palette: base, deep, mid, light, accent. */
        fun colors(context: Context): IntArray = colors(selected(context))
        fun colors(index: Int): IntArray = PALETTES[index].second.copyOf()
        val names get() = PALETTES.map { it.first }.toTypedArray()
        private fun prefs(context: Context) = context.getSharedPreferences("look", Context.MODE_PRIVATE)

        /** Saved by name. A removed look (Ember, Dusk, or their old number) falls back to the first one. */
        fun selected(context: Context): Int {
            val prefs = prefs(context)
            val name = prefs.getString("palette_name", null)
                ?: listOf("Mint", "Forest", "Ember", "Lilac", "Dusk").getOrNull(prefs.getInt("palette", 0))
            return PALETTES.indexOfFirst { it.first == name }.coerceAtLeast(0)
        }

        fun select(activity: Activity, index: Int) {
            prefs(activity).edit().putString("palette_name", PALETTES[index].first).remove("palette").apply()
            activity.recreate()
        }

        override fun onActivityStarted(activity: Activity) = apply(activity)

        // Also set on creation, before the first frame, so the theme background is never swapped in view.
        private fun apply(activity: Activity) {
            if (activity.javaClass.simpleName.contains("Viewer")) return // viewers stay plain
            val index = selected(activity)
            if (live[activity]?.palette == index) return
            val bg = LiquidBackground(index, activity.resources.displayMetrics.density)
            live[activity] = bg
            activity.window.setBackgroundDrawable(bg)
        }

        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivityCreated(activity: Activity, state: Bundle?) = apply(activity)
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) { live.remove(activity) }
    }
}
