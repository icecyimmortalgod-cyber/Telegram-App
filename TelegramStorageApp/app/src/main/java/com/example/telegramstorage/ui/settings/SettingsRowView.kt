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

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        titleView.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        titleView.setTextColor(ContextCompat.getColor(context, R.color.v2_text))
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        subtitleView.setTextColor(ContextCompat.getColor(context, R.color.v2_muted))
        subtitleView.visibility = GONE

        // Leading icon tile, added by setIcon(); index 0 of this row.
        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        texts.addView(titleView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        texts.addView(
            subtitleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) },
        )
        addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right_v2)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(ContextCompat.getColor(context, R.color.v2_muted)))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(chevron, LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })

        val a = context.obtainStyledAttributes(attrs, R.styleable.SettingsRowView)
        try {
            title = a.getString(R.styleable.SettingsRowView_settingsRowTitle)
            text = a.getString(R.styleable.SettingsRowView_settingsRowSubtitle)
            val icon = a.getResourceId(R.styleable.SettingsRowView_settingsRowIcon, 0)
            if (icon != 0) setIcon(icon, a.getBoolean(R.styleable.SettingsRowView_settingsRowPrivate, false))
        } finally {
            a.recycle()
        }
    }

    private var iconTile: ImageView? = null

    /** True once an icon tile was added; lists use it to indent their dividers under the text. */
    val hasIcon: Boolean get() = iconTile != null

    /** A 40dp rounded tile before the title. [isPrivate] paints it lilac (Private and Vault); otherwise peach. */
    fun setIcon(@androidx.annotation.DrawableRes icon: Int, isPrivate: Boolean = false) {
        val tile = iconTile ?: ImageView(context).also {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            it.setPadding(dp(9), dp(9), dp(9), dp(9))
            iconTile = it
            addView(it, 0, LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        }
        tile.setImageResource(icon)
        tile.setBackgroundResource(if (isPrivate) R.drawable.bg_dest_icon_private else R.drawable.bg_dest_icon_normal)
        ImageViewCompat.setImageTintList(
            tile,
            ColorStateList.valueOf(ContextCompat.getColor(context, if (isPrivate) R.color.v2_private else R.color.v2_accent)),
        )
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
