package com.example.telegramstorage.ui.vault.browser

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.BundleCompat
import com.google.android.material.switchmaterial.SwitchMaterial

/** Reusable upload-row control. The host decides when to call VaultFileService.protect. */
class VaultProtectSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val label = TextView(context).apply {
        text = "Protect in Vault"
        setTextColor(context.getColor(com.example.telegramstorage.R.color.warm_white))
        textSize = 15f
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }
    private val toggle = SwitchMaterial(context).apply {
        isChecked = false
        contentDescription = "Protect this upload in Vault"
    }
    var onProtectChanged: ((Boolean) -> Unit)? = null
    var isProtectChecked: Boolean
        get() = toggle.isChecked
        set(value) { toggle.isChecked = value }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label)
        addView(toggle)
        toggle.setOnCheckedChangeListener { _, checked -> onProtectChanged?.invoke(checked) }
        val padH = (16 * resources.displayMetrics.density).toInt()
        val padV = (8 * resources.displayMetrics.density).toInt()
        setPadding(padH, padV, padH, padV)
    }

    fun setOnProtectChangedListener(listener: ((Boolean) -> Unit)?) { onProtectChanged = listener }

    override fun onSaveInstanceState(): Parcelable {
        return Bundle().apply {
            putParcelable(STATE_SUPER, super.onSaveInstanceState())
            putBoolean(STATE_CHECKED, toggle.isChecked)
        }
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state is Bundle) {
            val superState = BundleCompat.getParcelable(state, STATE_SUPER, Parcelable::class.java)
            super.onRestoreInstanceState(superState)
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
