package com.example.telegramstorage.ui.main

import android.app.Activity
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.showFromTap
import com.example.telegramstorage.ui.haptics.Haptics
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The command menu (Ctrl+K on a keyboard): type to filter, Enter runs the first match, tap runs any row.
 * Each row shows its keyboard shortcut as a hint.
 */
class CommandMenu(private val activity: Activity, private val commands: List<Command>) {

    /** [keyCode] is the key pressed together with Ctrl (or Meta); [hint] is what the row shows, e.g. "Ctrl+F". */
    class Command(val title: String, val hint: String?, val keyCode: Int?, val run: () -> Unit)

    fun show() {
        val d = activity.resources.displayMetrics.density
        val pad = (20 * d).toInt()
        var shown = commands

        val input = EditText(activity).apply {
            hint = activity.getString(R.string.command_menu_hint)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val list = ListView(activity).apply { divider = null }
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val c = shown[position]
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = (52 * d).toInt()
                    setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
                    // Rows are tappable cards: ripple, rounded corners.
                    val ripple = android.util.TypedValue()
                    activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                    setBackgroundResource(ripple.resourceId)
                }
                row.addView(
                    TextView(activity).apply {
                        text = c.title
                        textSize = 15f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (c.hint != null) {
                    // The keyboard shortcut sits in a small rounded chip instead of loose faded text.
                    row.addView(
                        TextView(activity).apply {
                            text = c.hint
                            textSize = 12f
                            setTextColor(activity.getColor(R.color.v2_secondary))
                            setBackgroundResource(R.drawable.bg_dest_icon_normal)
                            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
                        },
                    )
                }
                return row
            }
        }
        list.adapter = adapter

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, 0)
            addView(input)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (320 * d).toInt()))
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.command_menu_title).setView(box).create()

        fun run(c: Command) {
            Haptics.tap(box)
            dialog.dismiss()
            c.run()
        }
        list.setOnItemClickListener { _, _, position, _ -> run(shown[position]) }
        input.doAfterTextChanged { text ->
            val q = text?.toString().orEmpty().trim()
            shown = if (q.isEmpty()) commands else commands.filter { it.title.contains(q, ignoreCase = true) }
            adapter.notifyDataSetChanged()
        }
        input.setOnEditorActionListener { _, _, _ ->
            shown.firstOrNull()?.let { run(it) }
            true
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.showFromTap()
        Haptics.tap(box)
        input.requestFocus()
    }
}
