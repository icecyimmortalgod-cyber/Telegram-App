package com.example.telegramstorage.ui.main

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.ui.Haptics
import com.google.android.material.button.MaterialButton
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The thumb arc: tap or long-press and drag from the plus button to fan circular file-type options
 * plus a Private Vault option. Features origin-aware arc trajectories, proximity magnification,
 * interruptible open/close animations, predictive back gesture scaling, and semantic haptics.
 */
class UploadArc(
    private val activity: AppCompatActivity,
    private val overlay: FrameLayout,
    private val host: View,
    private val categories: List<FileCategory>,
    private val onPick: (FileCategory) -> Unit,
    private val onJump: (FileCategory) -> Unit,
    private val onPickPrivate: () -> Unit = {},
) {
    var isOpen = false
        private set

    private sealed class ArcTarget {
        data class Category(val category: FileCategory) : ArcTarget()
        object PrivateVault : ArcTarget()
    }

    private data class ArcButtonEntry(
        val target: ArcTarget,
        val label: String,
        val button: MaterialButton,
        val centerX: Float,
        val centerY: Float,
    )

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (!isOpen) return
            val p = backEvent.progress.coerceIn(0f, 1f)
            overlay.alpha = (1f - p * 0.45f).coerceIn(0.2f, 1f)
            val s = 1f - p * 0.18f
            entries.forEach { entry ->
                entry.button.scaleX = s
                entry.button.scaleY = s
            }
            captionView?.alpha = (1f - p * 0.6f).coerceIn(0f, 1f)
        }

        override fun handleOnBackCancelled() {
            if (!isOpen) return
            overlay.animate().alpha(1f).setDuration(140L).setInterpolator(fastOut).start()
            captionView?.animate()?.alpha(1f)?.setDuration(140L)?.start()
            entries.forEach { entry ->
                entry.button.animate().scaleX(1f).scaleY(1f).setDuration(160L).setInterpolator(springSettle).start()
            }
        }

        override fun handleOnBackPressed() = close()
    }
    private val entries = ArrayList<ArcButtonEntry>()
    private var captionView: TextView? = null
    private var activeIndex: Int = -1
    private var openGeneration = 0
    private val fastOut = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val springSettle = PathInterpolator(0.22f, 1.12f, 0.36f, 1f)

    init {
        activity.onBackPressedDispatcher.addCallback(activity, backCallback)
        overlay.setOnClickListener { close() }
    }

    private fun dp(v: Float) = v * activity.resources.displayMetrics.density

    /** Angles (degrees, 0 = right, 90 = up) for 6 circular options (5 file types + Private Vault). */
    private fun angles(hand: UploadHand, count: Int): List<Double> {
        val (start, end) = when (hand) {
            UploadHand.RIGHT -> 76.0 to 184.0
            UploadHand.LEFT -> 104.0 to -4.0
            UploadHand.CENTER -> 162.0 to 18.0
        }
        if (count <= 1) return listOf(90.0)
        return List(count) { i -> start + (end - start) * i / (count - 1) }
    }

    private fun colorOf(c: FileCategory) = activity.getColor(
        when (c) {
            FileCategory.IMAGES -> R.color.category_images
            FileCategory.VIDEOS -> R.color.category_videos
            FileCategory.PDFS -> R.color.category_pdfs
            FileCategory.DOCUMENTS -> R.color.category_documents
            FileCategory.OTHER -> R.color.category_other
        },
    )

    fun open(hand: UploadHand, fromDrag: Boolean = false) {
        if (isOpen) return
        isOpen = true
        openGeneration++
        activeIndex = -1
        backCallback.isEnabled = true
        if (fromDrag) Haptics.longPress(host) else Haptics.tap(host)

        overlay.animate().cancel()
        overlay.removeAllViews()
        entries.clear()
        overlay.setBackgroundColor(Color.parseColor("#B8151E2F"))
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(140L).setInterpolator(fastOut).start()

        val h = IntArray(2); val o = IntArray(2)
        host.getLocationInWindow(h); overlay.getLocationInWindow(o)
        val cx = h[0] - o[0] + host.width / 2f
        val cy = h[1] - o[1] + host.height / 2f
        val size = dp(54f).toInt()
        val radius = dp(134f)

        val targets = categories.map<FileCategory, ArcTarget> { ArcTarget.Category(it) } + ArcTarget.PrivateVault
        val presets = angles(hand, targets.size)

        val caption = TextView(activity).apply {
            text = if (fromDrag) "Slide thumb to a file type" else "Choose a file type or Private Vault"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(activity.getColor(R.color.warm_white))
            gravity = Gravity.CENTER
            setPadding(dp(14f).toInt(), dp(6f).toInt(), dp(14f).toInt(), dp(6f).toInt())
            alpha = 0f
        }
        overlay.addView(
            caption,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        caption.measure(
            View.MeasureSpec.makeMeasureSpec(overlay.width.coerceAtLeast(1), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        caption.x = (cx - caption.measuredWidth / 2f).coerceIn(dp(12f), (overlay.width - caption.measuredWidth - dp(12f)).coerceAtLeast(dp(12f)))
        caption.y = (cy - radius - size - dp(26f)).coerceAtLeast(dp(40f))
        caption.animate().alpha(1f).setDuration(150L).setInterpolator(fastOut).start()
        captionView = caption

        targets.forEachIndexed { i, target ->
            val deg = presets[i]
            val a = Math.toRadians(deg)
            val isPrivate = target is ArcTarget.PrivateVault
            val labelText = when (target) {
                is ArcTarget.Category -> target.category.label(activity.resources)
                ArcTarget.PrivateVault -> "Private"
            }
            val bgColor = when (target) {
                is ArcTarget.Category -> colorOf(target.category)
                ArcTarget.PrivateVault -> activity.getColor(R.color.pal_wine)
            }
            val fgColor = when (target) {
                is ArcTarget.Category -> activity.getColor(R.color.pal_ink)
                ArcTarget.PrivateVault -> activity.getColor(R.color.pal_peach)
            }

            val b = MaterialButton(activity).apply {
                text = labelText
                textSize = 10.5f
                isAllCaps = false
                insetTop = 0; insetBottom = 0
                setPadding(0, 0, 0, 0)
                minWidth = 0; minHeight = 0
                cornerRadius = size / 2
                backgroundTintList = ColorStateList.valueOf(bgColor)
                setTextColor(fgColor)
                if (isPrivate) {
                    strokeColor = ColorStateList.valueOf(activity.getColor(R.color.pal_peach))
                    strokeWidth = dp(1.75f).toInt()
                }
                contentDescription = if (isPrivate) "Add private file to Vault" else labelText
                setOnClickListener {
                    Haptics.select(this)
                    close()
                    when (target) {
                        is ArcTarget.Category -> onPick(target.category)
                        ArcTarget.PrivateVault -> onPickPrivate()
                    }
                }
                setOnLongClickListener {
                    when (target) {
                        is ArcTarget.Category -> {
                            Haptics.longPress(this)
                            close()
                            onJump(target.category)
                            true
                        }
                        ArcTarget.PrivateVault -> {
                            Haptics.longPress(this)
                            close()
                            onPickPrivate()
                            true
                        }
                    }
                }
            }
            val lp = FrameLayout.LayoutParams(size, size)
            overlay.addView(b, lp)

            val tx = (cx + radius * cos(a) - size / 2f).toFloat()
            val ty = (cy - radius * sin(a) - size / 2f).toFloat()
            b.x = cx - size / 2f; b.y = cy - size / 2f
            b.scaleX = 0.2f; b.scaleY = 0.2f; b.alpha = 0f
            b.animate()
                .x(tx).y(ty).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(i * 20L)
                .setDuration(180L)
                .setInterpolator(springSettle)
                .start()

            entries += ArcButtonEntry(
                target = target,
                label = labelText,
                button = b,
                centerX = tx + size / 2f,
                centerY = ty + size / 2f,
            )
        }
    }

    /**
     * Updates every circular button's scale in real time based on the user's thumb coordinates
     * during a long-press drag gesture from the + button.
     */
    fun updateDrag(rawX: Float, rawY: Float) {
        if (!isOpen || entries.isEmpty()) return
        val o = IntArray(2)
        overlay.getLocationOnScreen(o)
        val lx = rawX - o[0]
        val ly = rawY - o[1]

        val influenceRadius = dp(144f)
        val snapRadius = dp(60f)

        var closestIdx = -1
        var closestDist = Float.MAX_VALUE
        val distances = FloatArray(entries.size)
        entries.forEachIndexed { idx, entry ->
            val d = hypot(lx - entry.centerX, ly - entry.centerY)
            distances[idx] = d
            if (d < closestDist) {
                closestDist = d
                closestIdx = idx
            }
        }

        val snappedIdx = if (closestDist <= snapRadius) closestIdx else -1

        if (snappedIdx != activeIndex) {
            activeIndex = snappedIdx
            if (snappedIdx >= 0) {
                Haptics.tick(entries[snappedIdx].button)
            }
            updateCaption(snappedIdx)
        }

        entries.forEachIndexed { idx, entry ->
            val isSnapped = idx == snappedIdx
            val proximity = (1f - (distances[idx] / influenceRadius)).coerceIn(0f, 1f)
            val targetScale = if (isSnapped) 1.48f else 0.92f + proximity * 0.42f
            val liftZ = if (isSnapped) dp(12f) else dp(2f)
            entry.button.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .translationZ(liftZ)
                .setDuration(65L)
                .start()
        }
    }

    /** Completes a thumb-drag selection on finger release. Returns true if an option was triggered. */
    fun finishDrag(): Boolean {
        if (!isOpen) return false
        val idx = activeIndex
        if (idx in entries.indices) {
            val picked = entries[idx]
            Haptics.confirm(picked.button)
            close()
            when (picked.target) {
                is ArcTarget.Category -> onPick(picked.target.category)
                ArcTarget.PrivateVault -> onPickPrivate()
            }
            return true
        }
        close()
        return false
    }

    private fun updateCaption(snappedIdx: Int) {
        val caption = captionView ?: return
        if (snappedIdx in entries.indices) {
            val entry = entries[snappedIdx]
            caption.text = when (entry.target) {
                is ArcTarget.Category -> "Release to upload ${entry.label}"
                ArcTarget.PrivateVault -> "Release to add Private file to Vault"
            }
            caption.setTextColor(
                activity.getColor(
                    if (entry.target is ArcTarget.PrivateVault) R.color.pal_peach else R.color.warm_white,
                ),
            )
        } else {
            caption.text = "Slide thumb to a file type"
            caption.setTextColor(activity.getColor(R.color.cool_grey))
        }
        caption.measure(
            View.MeasureSpec.makeMeasureSpec(overlay.width.coerceAtLeast(1), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val h = IntArray(2); val o = IntArray(2)
        host.getLocationInWindow(h); overlay.getLocationInWindow(o)
        val cx = h[0] - o[0] + host.width / 2f
        caption.x = (cx - caption.measuredWidth / 2f).coerceIn(
            dp(12f),
            (overlay.width - caption.measuredWidth - dp(12f)).coerceAtLeast(dp(12f)),
        )
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        val gen = openGeneration
        activeIndex = -1
        captionView = null
        backCallback.isEnabled = false
        overlay.animate().cancel()
        entries.forEach { it.button.animate().cancel() }
        overlay.animate().alpha(0f).setDuration(120L).setInterpolator(fastOut).withEndAction {
            if (!isOpen && gen == openGeneration) {
                overlay.visibility = View.GONE
                overlay.removeAllViews()
                entries.clear()
            }
        }.start()
    }
}
