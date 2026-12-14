package com.example.telegramstorage.ui.auth

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.Haptics

/**
 * The login code as separate digit boxes (the design's `.otp`).
 *
 * Declare one [EditText] child in XML. This view moves it on top of the boxes, invisible, so the
 * keyboard, paste and SMS autofill keep working on a normal field. It also offers [error], like
 * the TextInputLayout it replaces, so LoginActivity does not change.
 */
class CodeBoxesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val boxRow = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val boxes = mutableListOf<TextView>()
    private val errorText = TextView(context)
    private var input: EditText? = null
    private var hasError = false

    private var lastTypedCount = 0

    /** Error text under the boxes; null clears it. */
    var error: CharSequence?
        get() = errorText.text.takeIf { hasError }
        set(value) {
            hasError = !value.isNullOrEmpty()
            errorText.text = value
            errorText.visibility = if (hasError) VISIBLE else GONE
            if (hasError) Haptics.reject(this)
            refresh()
        }

    override fun onFinishInflate() {
        super.onFinishInflate()
        orientation = VERTICAL
        val field = (0 until childCount).map { getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()
            ?: return
        removeView(field)
        input = field

        field.alpha = 0f
        field.setOnFocusChangeListener { _, _ -> refresh() }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = refresh()
        })

        val frame = FrameLayout(context)
        frame.addView(
            boxRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(BOX_HEIGHT_DP)),
        )
        frame.addView(
            field,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(BOX_HEIGHT_DP)),
        )
        addView(frame, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        errorText.apply {
            setTextColor(ContextCompat.getColor(context, R.color.error_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            visibility = GONE
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addView(
            errorText,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        ensureBoxes(DEFAULT_BOXES)
        refresh()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        input?.isEnabled = enabled
        boxRow.alpha = if (enabled) 1f else 0.5f
    }

    private fun ensureBoxes(count: Int) {
        while (boxes.size < count) {
            val box = TextView(context).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(ContextCompat.getColor(context, R.color.ink))
                background = ContextCompat.getDrawable(context, R.drawable.bg_code_box)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            if (boxes.isNotEmpty()) lp.marginStart = dp(GAP_DP)
            boxRow.addView(box, lp)
            boxes += box
        }
    }

    /** Draws the typed digits as dots and marks the box that takes the next digit. */
    private fun refresh() {
        val field = input ?: return
        val typed = field.text?.length ?: 0
        if (typed > lastTypedCount) {
            if (typed >= DEFAULT_BOXES) Haptics.confirm(this) else Haptics.tick(this)
        }
        lastTypedCount = typed
        // Telegram codes are normally 5 digits; a longer code grows the row instead of being cut.
        ensureBoxes(maxOf(DEFAULT_BOXES, typed))
        val current = minOf(typed, boxes.size - 1)
        boxes.forEachIndexed { i, box ->
            box.text = if (i < typed) "\u2022" else ""
            box.isSelected = field.hasFocus() && i == current
            box.isActivated = hasError
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val DEFAULT_BOXES = 5
        const val BOX_HEIGHT_DP = 64
        const val GAP_DP = 12
    }
}
