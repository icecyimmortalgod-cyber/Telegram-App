package com.example.telegramstorage.ui.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import com.example.telegramstorage.R

/**
 * A drop-in [TextView] whose changing digits roll vertically instead of snapping, like SwiftUI's
 * `contentTransition(.numericText())`. Digits that did not change stay still.
 *
 * - Falling numbers roll down (a countdown), rising numbers roll up. Set `app:rollCountdown="true"` to always roll down.
 * - Only digit changes roll. If any other character changes ("1 min" -> "59 s", or a different label) the text just switches.
 * - Single line only; a multi-line layout switches instantly.
 * - Reuse in a RecyclerView: set [rollKey] to the item's id BEFORE setting the text, so a recycled row switches
 *   instantly instead of rolling from another item's number. [setTextInstant] skips the roll for one call.
 * - Digits use tabular figures (`tnum`), so the number does not jitter sideways while it changes.
 * - The animation follows the system "Animator duration scale", so it is off when animations are off.
 */
class RollingNumberTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    /** Always roll downward, whatever the numbers do. */
    var countdown: Boolean = false

    /** Length of one roll in milliseconds. */
    var rollDurationMs: Long = 300L

    /** Changing this between two setText calls makes the second one switch instantly. */
    var rollKey: Any? = null

    // The TextView constructor calls setText before these fields exist, so `ready` guards the override.
    private var ready = false
    private var shown = ""
    private var appliedKey: Any? = null
    private var animator: ValueAnimator? = null
    private var rolling: List<RollingDiff.Change> = emptyList()
    private var travel = RollingDiff.Travel.UP
    private var progress = 1f
    private var hiders: List<ForegroundColorSpan> = emptyList()

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.RollingNumberTextView)
        countdown = a.getBoolean(R.styleable.RollingNumberTextView_rollCountdown, false)
        rollDurationMs = a.getInt(R.styleable.RollingNumberTextView_rollDuration, 300).toLong()
        a.recycle()
        fontFeatureSettings = "tnum"
        shown = text?.toString().orEmpty()
        ready = true
    }

    /** Sets the text with no roll. */
    fun setTextInstant(value: CharSequence?) {
        endRoll()
        shown = value?.toString().orEmpty()
        appliedKey = rollKey
        super.setText(value, TextView.BufferType.NORMAL)
    }

    override fun setText(text: CharSequence?, type: TextView.BufferType?) {
        if (!ready) {
            super.setText(text, type)
            return
        }
        endRoll()
        val next = text?.toString().orEmpty()
        val sameKey = rollKey == appliedKey
        appliedKey = rollKey
        val diff = if (sameKey && canRoll()) RollingDiff.diff(shown, next, countdown) else null
        shown = next
        if (diff == null) {
            super.setText(text, type)
            return
        }
        // The changed digits are hidden in the text itself and drawn by onDraw while they roll.
        val spannable = SpannableString(text ?: next)
        val hide = diff.changes.map { ForegroundColorSpan(Color.TRANSPARENT) }
        diff.changes.forEachIndexed { i, c ->
            spannable.setSpan(hide[i], c.index, c.index + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        super.setText(spannable, TextView.BufferType.SPANNABLE)
        startRoll(diff, hide)
    }

    private fun canRoll(): Boolean = !isInEditMode && isAttachedToWindow && isShown && width > 0

    private fun startRoll(diff: RollingDiff.Result, hide: List<ForegroundColorSpan>) {
        rolling = diff.changes
        travel = diff.travel
        hiders = hide
        progress = 0f
        val va = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = rollDurationMs
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    endRoll()
                    invalidate()
                }
            })
        }
        animator = va
        va.start()
    }

    /** Stops any roll and shows the final text as it is. */
    private fun endRoll() {
        animator?.let {
            it.removeAllListeners()
            it.removeAllUpdateListeners()
            it.cancel()
        }
        animator = null
        rolling = emptyList()
        val s = text as? Spannable
        if (s != null) hiders.forEach { s.removeSpan(it) }
        hiders = emptyList()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rolling.isEmpty()) return
        val l = layout
        if (l == null || l.lineCount != 1) {
            endRoll()
            invalidate()
            return
        }
        val p = paint
        val boxHeight = height - extendedPaddingTop - extendedPaddingBottom
        val vOffset = when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.BOTTOM -> boxHeight - l.height
            Gravity.CENTER_VERTICAL -> (boxHeight - l.height) / 2
            else -> 0
        }
        val baseline = l.getLineBaseline(0).toFloat()
        val shift = textSize * 0.5f
        val dir = if (travel == RollingDiff.Travel.DOWN) 1f else -1f
        val color = currentTextColor
        val alpha = Color.alpha(color)

        canvas.save()
        canvas.translate((compoundPaddingLeft + scrollX).toFloat(), (extendedPaddingTop + vOffset).toFloat())
        p.color = color
        for (c in rolling) {
            val x = l.getPrimaryHorizontal(c.index)
            val from = c.from
            if (from != null) {
                p.alpha = (alpha * (1f - progress)).toInt()
                canvas.drawText(from.toString(), x, baseline + dir * shift * progress, p)
            }
            p.alpha = (alpha * progress).toInt()
            canvas.drawText(c.to.toString(), x, baseline - dir * shift * (1f - progress), p)
        }
        p.color = color
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        endRoll()
        super.onDetachedFromWindow()
    }
}
