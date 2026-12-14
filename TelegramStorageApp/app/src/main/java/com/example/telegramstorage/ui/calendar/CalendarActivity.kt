package com.example.telegramstorage.ui.calendar

import android.text.format.Formatter
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.ui.main.CategoryActivity
import com.example.telegramstorage.ui.main.Tab
import com.example.telegramstorage.ui.main.selectTab
import com.example.telegramstorage.ui.main.openUploadOnHome
import com.example.telegramstorage.ui.main.setupBottomNav
import com.example.telegramstorage.ui.main.Glass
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
import com.example.telegramstorage.ui.Haptics
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.ui.main.MainActivity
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
    private lateinit var filesAdapter: FilesAdapter
    private var byDay = false

    private fun dp(value: Float) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCalendarBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Glass.apply(binding.monthCard, 24f)

        applyInsets()
        setupHeader()
        setupWeekdays()
        setupList()
        byDay = savedInstanceState?.getBoolean(STATE_BY_DAY) ?: false
        setupFiles()
        setupBottomBar()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.library.collect { renderLibrary(it) } }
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
            val pill = resources.getDimensionPixelSize(R.dimen.nav_pill_margin)
            val height = resources.getDimensionPixelSize(R.dimen.height_nav_pill)
            binding.bottomBar.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = pill + bars.left
                rightMargin = pill + bars.right
                bottomMargin = pill + bars.bottom
            }
            binding.uploadHost.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = resources.getDimensionPixelSize(R.dimen.fab_host_bottom_margin) + bars.bottom
            }
            // The list runs under the glass bar; its end can still be scrolled above the upload button.
            binding.dayList.updatePadding(bottom = height + pill + bars.bottom + dp(16f))
            binding.dayEmpty.updatePadding(bottom = height + pill + bars.bottom)
            binding.filesGrid.updatePadding(bottom = height + pill + bars.bottom + dp(16f))
            insets
        }
    }

    private fun setupHeader() {
        binding.monthButton.setOnClickListener { shown?.let { pickMonth(it.month) } }
        binding.prevMonth.setOnClickListener { shown?.let { Haptics.tick(binding.prevMonth); viewModel.setMonth(it.month.minusMonths(1)) } }
        binding.nextMonth.setOnClickListener { shown?.let { Haptics.tick(binding.nextMonth); viewModel.setMonth(it.month.plusMonths(1)) } }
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

    /** Same bar as Home; the upload button goes to Home with the upload fan open. */
    private fun setupBottomBar() {
        binding.bottomBar.root.source = binding.blurSource
        setupBottomNav(binding.bottomBar, Tab.FILES) {
            if (byDay) binding.dayList.scrollToPosition(0) else binding.filesGrid.smoothScrollToPosition(0)
        }
        binding.uploadRing.setState(-1, false, false) // just the ring; uploads show their progress on Home
        binding.uploadFab.setOnClickListener { openUploadOnHome() }
    }

    override fun onResume() {
        super.onResume()
        selectTab(binding.bottomBar, Tab.FILES)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_BY_DAY, byDay)
    }

    /** The "Folders / By day" switch and the Folders view behind it. */
    private fun setupFiles() {
        filesAdapter = FilesAdapter(
            loader = thumbnailLoader,
            scope = lifecycleScope,
            thumbPx = dp(128f),
            onFolder = { startActivity(CategoryActivity.intent(this, it)) },
            onTap = { openFile(it) },
        )
        val layoutManager = GridLayoutManager(this, FilesAdapter.SPANS)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = filesAdapter.spanSize(position)
        }
        binding.filesGrid.layoutManager = layoutManager
        binding.filesGrid.adapter = filesAdapter
        Glass.apply(binding.modeSwitch, 24f)
        binding.modeFolders.setOnClickListener { showMode(false) }
        binding.modeByDay.setOnClickListener { showMode(true) }
        showMode(byDay)
    }

    private fun showMode(days: Boolean) {
        byDay = days
        binding.monthCard.visibility = if (days) View.VISIBLE else View.GONE
        binding.dayCard.visibility = if (days) View.VISIBLE else View.GONE
        binding.filesGrid.visibility = if (days) View.GONE else View.VISIBLE
        for ((view, on) in listOf(binding.modeFolders to !days, binding.modeByDay to days)) {
            view.isSelected = on
            view.background = if (on) GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(getColor(R.color.warm_white))
            } else null
            view.setTextColor(getColor(if (on) R.color.pal_ink else R.color.v2_text))
        }
    }

    private fun renderLibrary(library: FilesLibrary) {
        val items = ArrayList<FilesItem>()
        FileCategory.values().forEach { items += FilesItem.Folder(it, library.folders[it] ?: 0) }
        val monthName = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault())
        library.months.forEach { (month, files) ->
            val meta = getString(
                R.string.files_month_meta,
                resources.getQuantityString(R.plurals.storage_files, files.size, files.size),
                Formatter.formatShortFileSize(this, files.sumOf { it.fileSize }),
            )
            items += FilesItem.Month(month.format(monthName), meta)
            files.forEach { items += FilesItem.Photo(it) }
        }
        filesAdapter.submit(items)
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

        if (previous == null || previous.month != state.month || previous.counts != state.counts || previous.types != state.types ||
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
                    setTextColor(getColor(R.color.pal_ink))
                    background = circle(getColor(R.color.warm_white), null)
                }
                else -> {
                    setTextColor(getColor(R.color.v2_text))
                    background = DayRingDrawable(
                        fraction = CalendarLogic.ringFraction(state.types[cell.date] ?: 0),
                        track = 0x2BFFFFFF,
                        arc = getColor(R.color.pal_peach),
                        stroke = dp(2.5f).toFloat(),
                    )
                    if (isToday) setTypeface(typeface, android.graphics.Typeface.BOLD)
                    if (isToday) setTextColor(getColor(R.color.pal_peach))
                }
            }
        }

        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addView(label)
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
        const val STATE_BY_DAY = "by_day"
    }
}
