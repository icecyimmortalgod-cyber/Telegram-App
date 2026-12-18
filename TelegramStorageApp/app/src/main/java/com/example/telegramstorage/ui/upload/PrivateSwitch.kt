package com.example.telegramstorage.ui.upload

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.BundleCompat
import com.example.telegramstorage.R
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * "Private" switch of the upload screen. When on, the selected files go to the Private channel and
 * are never recorded in the app (see PrivateUploader / TelegramRepository.uploadPrivate). The state
 * lives only in this view (and its saved instance state): nothing about it is stored on disk.
 */
class PrivateSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val label = TextView(context).apply {
        setText(R.string.private_switch_label)
        setTextColor(context.getColor(R.color.warm_white))
        textSize = 15f
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }
    private val toggle = SwitchMaterial(context).apply {
        isChecked = false
        contentDescription = context.getString(R.string.private_switch_description)
    }

    var isPrivateChecked: Boolean
        get() = toggle.isChecked
        set(value) { toggle.isChecked = value }

    fun setOnPrivateChangedListener(listener: ((Boolean) -> Unit)?) {
        toggle.setOnCheckedChangeListener { _, checked -> listener?.invoke(checked) }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label)
        addView(toggle)
        val padH = (16 * resources.displayMetrics.density).toInt()
        val padV = (8 * resources.displayMetrics.density).toInt()
        setPadding(padH, padV, padH, padV)
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable(STATE_SUPER, super.onSaveInstanceState())
        putBoolean(STATE_CHECKED, toggle.isChecked)
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state is Bundle) {
            super.onRestoreInstanceState(BundleCompat.getParcelable(state, STATE_SUPER, Parcelable::class.java))
            toggle.isChecked = state.getBoolean(STATE_CHECKED, false)
        } else {
            super.onRestoreInstanceState(state)
        }
    }

    private companion object {
        const val STATE_SUPER = "super"
        const val STATE_CHECKED = "checked"
    }
}
