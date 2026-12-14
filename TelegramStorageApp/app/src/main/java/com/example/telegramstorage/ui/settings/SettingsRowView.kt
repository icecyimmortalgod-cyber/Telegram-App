package com.example.telegramstorage.ui.settings

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import android.content.res.ColorStateList
import com.example.telegramstorage.R

/**
 * A settings row as in the design: title, a smaller line under it, and a chevron.
 * [text] is the line under the title (it can show the current value, e.g. "Untouched for: 12 months")
 * and is hidden when empty, so code that used to set a button's text keeps working.
 */
class SettingsRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val titleView = TextView(context)
    private val subtitleView = TextView(context)

    var title: CharSequence?
        get() = titleView.text
        set(value) { titleView.text = value }

    var text: CharSequence?
        get() = subtitleView.text
        set(value) {
            subtitleView.text = value
            subtitleView.visibility = if (value.isNullOrEmpty()) GONE else VISIBLE
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(18), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        foreground = ContextCompat.getDrawable(context, ripple.resourceId)

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        titleView.setTextColor(ContextCompat.getColor(context, R.color.ink))
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        subtitleView.setTextColor(ContextCompat.getColor(context, R.color.mute))
        subtitleView.visibility = GONE

        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        texts.addView(titleView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        texts.addView(
            subtitleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) },
        )
        addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right_v2)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(ContextCompat.getColor(context, R.color.mute)))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(chevron, LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })

        val a = context.obtainStyledAttributes(attrs, R.styleable.SettingsRowView)
        try {
            title = a.getString(R.styleable.SettingsRowView_settingsRowTitle)
            text = a.getString(R.styleable.SettingsRowView_settingsRowSubtitle)
        } finally {
            a.recycle()
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
