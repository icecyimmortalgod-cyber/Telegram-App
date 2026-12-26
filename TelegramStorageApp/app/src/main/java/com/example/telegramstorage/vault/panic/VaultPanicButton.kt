package com.example.telegramstorage.vault.panic

import android.app.Dialog
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.telegramstorage.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.example.telegramstorage.ui.showFromTap

/**
 * Reusable in-app panic button. Tapping it asks "Use panic mode?"; only the confirm button runs
 * [onPanicConfirmed]. Nothing is injected into the view: wire it from the screen:
 *
 *     binding.panicButton.bind(panicTrigger)            // panicTrigger: VaultPanicTrigger (Hilt)
 *     // or: binding.panicButton.onPanicConfirmed = { ... }
 *
 * [hard] is false by default (soft panic). Set it to true only if a hard panic is really wanted:
 * it removes the device secret and needs the Release 3 restore. Use it in XML as
 * `<com.example.telegramstorage.vault.panic.VaultPanicButton ... />`.
 */
class VaultPanicButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    /** Called after the user confirmed. Runs on the main thread. */
    var onPanicConfirmed: (() -> Unit)? = null

    /** Soft panic by default. */
    var hard: Boolean = false

    private var dialog: Dialog? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        minimumHeight = resources.getDimensionPixelSize(R.dimen.size_touch)
        val pad = resources.getDimensionPixelSize(R.dimen.space_section)
        setPadding(pad, 0, pad, 0)
        setBackgroundResource(R.drawable.vault_g_bg_button)
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.vault_g_button_description)

        val iconSize = resources.getDimensionPixelSize(R.dimen.size_icon_small)
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.vault_g_ic_panic)
            setColorFilter(ContextCompat.getColor(context, R.color.v2_error))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(icon, LayoutParams(iconSize, iconSize))

        val label = TextView(context).apply {
            text = context.getString(R.string.vault_g_button_label)
            setTextColor(ContextCompat.getColor(context, R.color.v2_error))
            textSize = 14f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            label,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = resources.getDimensionPixelSize(R.dimen.space_item)
            },
        )

        setOnClickListener { showConfirm() }
    }

    /** Convenience: confirmed taps fire [trigger] with this view's [hard] setting. */
    fun bind(trigger: VaultPanicTrigger) {
        onPanicConfirmed = { trigger.fire(hard) }
    }

    private fun showConfirm() {
        if (dialog?.isShowing == true) return
        val message = if (hard) R.string.vault_g_confirm_message_hard else R.string.vault_g_confirm_message
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.vault_g_confirm_title)
            .setMessage(message)
            .setNegativeButton(R.string.vault_g_confirm_no, null)
            .setPositiveButton(R.string.vault_g_confirm_yes) { _, _ -> onPanicConfirmed?.invoke() }
            .showFromTap()
    }

    override fun onDetachedFromWindow() {
        dialog?.dismiss()
        dialog = null
        super.onDetachedFromWindow()
    }
}
