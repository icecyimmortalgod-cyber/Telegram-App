package com.example.telegramstorage.ui.calendar

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.example.telegramstorage.R
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ActivityCalendarBinding
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.ui.main.MainActivity
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.ui.storage.StorageActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.text.DateFormatSymbols
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Calendar: a month grid where days with files are marked; tap a day to see that day's files below,
 * with a chip per file type to narrow them. Uses the ui-v2 tokens, in light and dark.
 */
@AndroidEntryPoint
class CalendarActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCalendarBinding
    private val viewModel: CalendarViewModel by viewModels()

    @Inject lateinit var thumbnailLoader: ThumbnailLoader

    private lateinit var adapter: DayFilesAdapter
    private var shown: CalendarUiState? = null

    private fun dp(value: Float) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCalendarBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyInsets()
        setupHeader()
        setupWeekdays()
        setupList()
        setupBottomBar()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    /** Edge to edge: the screen runs behind the system bars; the column stops above the bottom bar. */
    private fun applyInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.contentColumn.updatePadding(left = dp(16f) + bars.left, top = bars.top, right = dp(16f) + bars.right)
            binding.bottomBar.root.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            insets
        }
        // The bar grows with the font size, so the list and the upload button follow its measured height.
        binding.bottomBar.root.addOnLayoutChangeListener { bar, _, _, _, _, _, _, _, _ ->
            bar.post {
                if (binding.contentColumn.paddingBottom != bar.height + dp(8f)) {
                    binding.contentColumn.updatePadding(bottom = bar.height + dp(8f))
                }
                val margin = bar.height - binding.uploadHost.height / 2
                val current = (binding.uploadHost.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
                if (current != margin) {
                    binding.uploadHost.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = margin }
                }
            }
        }
    }

    private fun setupHeader() {
        binding.monthButton.setOnClickListener { shown?.let { pickMonth(it.month) } }
        binding.prevMonth.setOnClickListener { shown?.let { viewModel.setMonth(it.month.minusMonths(1)) } }
        binding.nextMonth.setOnClickListener { shown?.let { viewModel.setMonth(it.month.plusMonths(1)) } }
    }

    /** Mon..Sun, in the phone's language (the grid starts on Monday). */
    private fun setupWeekdays() {
        val names = DateFormatSymbols.getInstance(Locale.getDefault()).shortWeekdays // index = java.util.Calendar day (Sunday = 1)
        val order = listOf(
            java.util.Calendar.MONDAY, java.util.Calendar.TUESDAY, java.util.Calendar.WEDNESDAY, java.util.Calendar.THURSDAY,
            java.util.Calendar.FRIDAY, java.util.Calendar.SATURDAY, java.util.Calendar.SUNDAY,
        )
        for (day in order) {
            binding.weekdayRow.addView(
                TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextAppearance(R.style.V2_Text_Meta)
                    text = names[day]
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
            )
        }
    }

    private fun setupList() {
        adapter = DayFilesAdapter(
            loader = thumbnailLoader,
            scope = lifecycleScope,
            thumbPx = dp(96f),
            onTap = { openFile(it) },
        )
        val layoutManager = GridLayoutManager(this, DayFilesAdapter.SPAN_COUNT)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = adapter.spanSize(position)
        }
        binding.dayList.layoutManager = layoutManager
        binding.dayList.adapter = adapter
        binding.dayList.itemAnimator = null
    }

    /** Same bar as Home. Home and the upload button go to Home (the upload one with the fan open). */
    private fun setupBottomBar() {
        binding.bottomBar.navCalendar.isSelected = true
        binding.bottomBar.navHome.setOnClickListener { startActivity(MainActivity.intent(this)) }
        binding.bottomBar.navStorage.setOnClickListener { startActivity(Intent(this, StorageActivity::class.java)) }
        binding.bottomBar.navCalendar.setOnClickListener { if (adapter.itemCount > 0) binding.dayList.smoothScrollToPosition(0) }
        binding.bottomBar.navAccount.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.uploadRing.setState(-1, false, false) // just the ring; uploads show their progress on Home
        binding.uploadFab.setOnClickListener { startActivity(MainActivity.intent(this, openUpload = true)) }
    }

    private fun openFile(file: TelegramFile) {
        startActivity(Intent(this, FileDetailActivity::class.java).putExtra("file_id", file.id))
    }

    // ---- Rendering ----

    private fun render(state: CalendarUiState) {
        val previous = shown
        shown = state

        binding.monthLabel.text = monthLabel(state.month, state.today)
        // Same range as the month picker.
        setArrowEnabled(binding.prevMonth, state.month > YearMonth.of(FIRST_YEAR, 1))
        setArrowEnabled(binding.nextMonth, state.month < YearMonth.of(maxOf(state.today.year, state.month.year), 12))
        binding.monthButton.contentDescription = getString(R.string.cd_calendar_month, monthLabel(state.month, state.today))

        if (previous == null || previous.month != state.month || previous.counts != state.counts ||
            previous.selected != state.selected || previous.today != state.today
        ) {
            renderGrid(state)
        }
        renderCard(state, previous)
    }

    private fun setArrowEnabled(arrow: View, enabled: Boolean) {
        arrow.isEnabled = enabled
        arrow.alpha = if (enabled) 1f else 0.38f
    }

    /** "November", with the year when it is not this year. */
    private fun monthLabel(month: YearMonth, today: LocalDate): String {
        val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())
        return if (month.year == today.year) name else "$name ${month.year}"
    }

    private fun renderGrid(state: CalendarUiState) {
        binding.monthGrid.removeAllViews()
        for (week in state.weeks) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, resources.getDimensionPixelSize(R.dimen.calendar_row_height),
                )
            }
            for (cell in week) row.addView(dayCell(cell, state))
            binding.monthGrid.addView(row)
        }
    }

    private fun dayCell(cell: CalendarCell, state: CalendarUiState): View {
        val count = state.counts[cell.date] ?: 0
        val isSelected = cell.date == state.selected
        val isToday = cell.date == state.today
        val size = resources.getDimensionPixelSize(R.dimen.calendar_day_size)

        val label = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            gravity = Gravity.CENTER
            setTextAppearance(R.style.V2_Text)
            textSize = 14f
            text = cell.date.dayOfMonth.toString()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            when {
                !cell.inMonth -> { setTextColor(getColor(R.color.v2_muted)); alpha = 0.45f }
                isSelected -> {
                    setTextColor(getColor(R.color.v2_on_accent))
                    background = circle(getColor(R.color.v2_accent), null)
                }
                else -> {
                    setTextColor(getColor(R.color.v2_text))
                    if (isToday) background = circle(null, getColor(R.color.v2_accent))
                }
            }
        }

        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addView(label)
            if (cell.inMonth && count > 0) {
                // A dot marks days with files; the cell's description says how many.
                addView(
                    View(this@CalendarActivity).apply {
                        background = circle(getColor(R.color.v2_accent), null)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    FrameLayout.LayoutParams(dp(4f), dp(4f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = dp(1f)
                    },
                )
            }
            if (cell.inMonth) {
                val date = cell.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
                contentDescription = if (count > 0) {
                    getString(R.string.calendar_day_description, date, resources.getQuantityString(R.plurals.calendar_files, count, count))
                } else date
                isClickable = true
                isFocusable = true
                foreground = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless)).let { a ->
                    a.getDrawable(0).also { a.recycle() }
                }
                setOnClickListener { viewModel.selectDay(cell.date) }
            } else {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
    }

    private fun circle(fill: Int?, stroke: Int?) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (fill != null) setColor(fill)
        if (stroke != null) setStroke(dp(1.5f), stroke)
    }

    private fun renderCard(state: CalendarUiState, previous: CalendarUiState?) {
        val day = state.selected
        if (day == null) {
            binding.dayTitle.text = ""
            binding.dayCount.text = ""
            binding.filterScroll.visibility = View.GONE
            adapter.submitList(emptyList())
            showEmpty(getString(R.string.calendar_pick_day))
            return
        }

        val pattern = if (day.year == state.today.year) "d MMM" else "d MMM yyyy"
        binding.dayTitle.text = day.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
        binding.dayCount.text = resources.getQuantityString(R.plurals.calendar_files, state.dayTotal, state.dayTotal)

        // Chips only when there is something to choose between.
        val showChips = state.filters.size > 2
        binding.filterScroll.visibility = if (showChips) View.VISIBLE else View.GONE
        if (showChips && (previous == null || previous.filters != state.filters || previous.filter != state.filter)) {
            renderChips(state)
        }

        adapter.submitList(state.files)
        when {
            !state.loaded -> showEmpty(null)
            state.dayTotal == 0 -> showEmpty(getString(R.string.calendar_no_files_day))
            state.files.isEmpty() -> showEmpty(getString(R.string.calendar_no_files_filter))
            else -> showEmpty(null)
        }
    }

    private fun showEmpty(text: String?) {
        binding.dayEmpty.text = text.orEmpty()
        binding.dayEmpty.visibility = if (text != null) View.VISIBLE else View.GONE
    }

    private fun renderChips(state: CalendarUiState) {
        binding.filterRow.removeAllViews()
        for (option in state.filters) {
            val active = option.category == state.filter
            val name = option.category?.label(resources) ?: getString(R.string.calendar_filter_all)
            val chip = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, resources.getDimensionPixelSize(R.dimen.calendar_chip_height),
                ).apply { marginEnd = dp(8f) }
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(14f), 0, dp(14f), 0)
                setTextAppearance(R.style.V2_Text)
                textSize = 13f
                text = getString(R.string.calendar_filter_chip, name, option.count)
                isClickable = true
                isFocusable = true
                // Drawn 32dp tall inside the 48dp touch area.
                val shape = GradientDrawable().apply {
                    cornerRadius = dp(16f).toFloat()
                    if (active) setColor(getColor(R.color.v2_accent)) else setStroke(dp(1f), getColor(R.color.v2_outline))
                }
                background = InsetDrawable(shape, 0, dp(8f), 0, dp(8f))
                setPadding(dp(14f), 0, dp(14f), 0) // the inset drawable resets padding
                setTextColor(getColor(if (active) R.color.v2_on_accent else R.color.v2_text))
                isSelected = active
                setOnClickListener { viewModel.setFilter(option.category) }
            }
            binding.filterRow.addView(chip)
        }
    }

    // ---- Month picker ----

    private fun pickMonth(current: YearMonth) {
        val months = Month.values().map { it.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()) }.toTypedArray()
        val monthPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 11
            displayedValues = months
            value = current.monthValue - 1
            wrapSelectorWheel = true
        }
        val lastYear = maxOf(YearMonth.now().year, current.year)
        val yearPicker = NumberPicker(this).apply {
            minValue = FIRST_YEAR
            maxValue = lastYear
            value = current.year
            wrapSelectorWheel = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24f), dp(16f), dp(24f), 0)
            addView(monthPicker, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(yearPicker, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.calendar_pick_month)
            .setView(body)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewModel.setMonth(YearMonth.of(yearPicker.value, monthPicker.value + 1))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private companion object {
        /** Photos are never dated before 1990 (see CaptureDate). */
        const val FIRST_YEAR = 1990
    }
}
