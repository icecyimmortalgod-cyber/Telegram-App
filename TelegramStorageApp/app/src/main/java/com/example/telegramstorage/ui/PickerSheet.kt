package com.example.telegramstorage.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.FileCategory
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

private const val SHEET_ENTER_MS = 260L

/** One choice in a picker sheet. */
data class PickerItem(val label: String, val hint: String? = null, val icon: Int? = null, val tint: Int = R.color.warm_white)

/** A folder row for [category]: its line icon in its own colour. */
fun Context.categoryItem(category: FileCategory, hint: String? = getString(R.string.upload_sheet_own_channel)) = PickerItem(
    label = category.label(resources),
    hint = hint,
    icon = when (category) {
        FileCategory.IMAGES -> R.drawable.ic_line_image
        FileCategory.VIDEOS -> R.drawable.ic_line_video
        FileCategory.PDFS -> R.drawable.ic_line_pdf
        FileCategory.DOCUMENTS -> R.drawable.ic_line_doc
        FileCategory.OTHER -> R.drawable.ic_line_folder
    },
    tint = when (category) {
        FileCategory.IMAGES -> R.color.tile_images_icon
        FileCategory.VIDEOS -> R.color.tile_videos_icon
        FileCategory.PDFS -> R.color.tile_pdfs_icon
        FileCategory.DOCUMENTS -> R.color.tile_docs_icon
        FileCategory.OTHER -> R.color.tile_other_icon
    },
)

/** Asks the user to pick one of [items] from a glass sheet at the bottom of the screen. */
fun Context.showPickerSheet(title: CharSequence, message: CharSequence? = null, items: List<PickerItem>, onPick: (Int) -> Unit) {
    val d = resources.displayMetrics.density
    fun px(dp: Int) = (dp * d).toInt()
    fun text(value: CharSequence, sp: Float, color: Int) = TextView(this).apply {
        this.text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(getColor(color))
    }

    val sheet = BottomSheetDialog(this)
    val baseBottom = px(24)
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(12), px(20), baseBottom)
    }
    column.addView(
        View(this).apply { setBackgroundResource(R.drawable.bg_detail_handle) },
        LinearLayout.LayoutParams(px(36), px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(16) },
    )
    column.addView(
        text(title, 20f, R.color.warm_white).apply {
            setTypeface(typeface, Typeface.BOLD)
            // Same value as LineBreaker.BREAK_STRATEGY_BALANCED, which only exists from API 29 (minSdk is 23).
            //noinspection WrongConstant
            breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        },
    )
    if (message != null) column.addView(text(message, 14f, R.color.cool_grey).apply { setPadding(0, px(6), 0, 0) })

    items.forEachIndexed { index, item ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            setPadding(px(16), px(10), px(16), px(10))
            setBackgroundResource(R.drawable.bg_detail_tile)
            isClickable = true
            isFocusable = true
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            foreground = context.getDrawable(ripple.resourceId)
            Haptics.attachPressFeedback(this, downScale = 0.97f)
            setOnClickListener {
                Haptics.select(this)
                sheet.dismiss()
                onPick(index)
            }
        }
        item.icon?.let { icon ->
            row.addView(
                ImageView(this).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(getColor(item.tint))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(14) },
            )
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text(item.label, 16f, R.color.warm_white))
        item.hint?.let { words.addView(text(it, 13f, R.color.cool_grey)) }
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(if (index == 0) 16 else 8) })
    }

    val scroll = NestedScrollView(this).apply {
        setBackgroundResource(R.drawable.bg_picker_sheet)
        addView(column, FrameLayout.LayoutParams(-1, -2))
    }
    ViewCompat.setOnApplyWindowInsetsListener(column) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
        v.updatePadding(bottom = baseBottom + bars.bottom)
        insets
    }
    sheet.setContentView(scroll)

    sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
    sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    sheet.behavior.skipCollapsed = true
    sheet.behavior.isDraggable = true
    sheet.behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
        override fun onStateChanged(bottomSheet: View, newState: Int) {
            when (newState) {
                BottomSheetBehavior.STATE_DRAGGING -> Haptics.gestureStart(bottomSheet)
                BottomSheetBehavior.STATE_HIDDEN -> Haptics.gestureEnd(bottomSheet)
            }
        }

        override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit
    })
    sheet.show()
    // Blurring the whole screen while the sheet moves drops frames, so it starts once the sheet has arrived.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        sheet.window?.let { window ->
            window.decorView.postDelayed({
                if (sheet.isShowing) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.attributes = window.attributes.also { it.blurBehindRadius = px(24) }
                }
            }, SHEET_ENTER_MS)
        }
    }
}
