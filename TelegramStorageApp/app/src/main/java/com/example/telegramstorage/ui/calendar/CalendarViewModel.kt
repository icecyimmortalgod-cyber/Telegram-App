package com.example.telegramstorage.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Everything the Calendar screen shows, in one value. */
data class CalendarUiState(
    val month: YearMonth,
    val today: LocalDate,
    val weeks: List<List<CalendarCell>>,
    /** Files per day of [month]; days that are not in the map have none. */
    val counts: Map<LocalDate, Int>,
    /** Different file types per day of [month]; drives the day's ring. */
    val types: Map<LocalDate, Int>,
    val selected: LocalDate?,
    /** The chips of the selected day: "All" plus the categories that have files. */
    val filters: List<DayFilterOption>,
    /** The active chip's category; null = All. */
    val filter: FileCategory?,
    /** The selected day's files after the filter, arranged for the list. */
    val files: List<TelegramFile>,
    /** All files of the selected day (before the filter). */
    val dayTotal: Int,
    /** False for the moment between choosing another day and its files arriving (so "no files" does not flash). */
    val loaded: Boolean,
) {
    companion object {
        fun initial(month: YearMonth, today: LocalDate) = CalendarUiState(
            month = month, today = today, weeks = CalendarLogic.weeks(month), counts = emptyMap(), types = emptyMap(), selected = null,
            filters = listOf(DayFilterOption(null, 0)), filter = null, files = emptyList(), dayTotal = 0, loaded = false,
        )
    }
}

/** What the Folders view of the Files screen shows. */
data class FilesLibrary(
    val folders: Map<FileCategory, Int>,
    /** Newest month first; newest file first inside a month. */
    val months: List<Pair<YearMonth, List<TelegramFile>>>,
)

/** Feeds the Calendar: the files per day of one month, and the files of the selected day with their type filter. */
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val repository: TelegramRepository,
) : ViewModel() {

    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val month = MutableStateFlow(YearMonth.now(zone))

    /** The day the user tapped; null = automatic (see [CalendarLogic.defaultDay]). */
    private val picked = MutableStateFlow<LocalDate?>(null)
    private val filter = MutableStateFlow<FileCategory?>(null)

    /** Files and file types per day of the shown month. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val monthDays: Flow<Pair<Map<LocalDate, Int>, Map<LocalDate, Int>>> = month.flatMapLatest { m ->
        repository.filesBetween(
            CalendarLogic.startMillis(m.atDay(1), zone),
            CalendarLogic.startMillis(m.plusMonths(1).atDay(1), zone),
        ).map { files ->
            CalendarLogic.countByDay(files.map { it.displayDate.time }, zone) to CalendarLogic.typesByDay(files, zone)
        }
    }

    private val selected: Flow<LocalDate?> = combine(month, picked, monthDays) { m, tapped, (counts, _) ->
        tapped?.takeIf { YearMonth.from(it) == m } ?: CalendarLogic.defaultDay(m, LocalDate.now(zone), counts.keys)
    }.distinctUntilChanged()

    /** The selected day together with its files, so a stale list is never shown under the new date. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dayFiles: Flow<Pair<LocalDate?, List<TelegramFile>>> = selected.flatMapLatest { day ->
        if (day == null) flowOf(day to emptyList())
        else repository.filesBetween(
            CalendarLogic.startMillis(day, zone),
            CalendarLogic.startMillis(day.plusDays(1), zone),
        ).map { day to it }
    }

    val state: StateFlow<CalendarUiState> = combine(month, monthDays, selected, dayFiles, filter) { m, (counts, types), day, loadedDay, chip ->
        val loaded = loadedDay.first == day
        val all = if (loaded) loadedDay.second else emptyList()
        val options = CalendarLogic.filterOptions(all)
        val active = chip?.takeIf { c -> options.any { it.category == c } } // a chip the new day does not have falls back to All
        CalendarUiState(
            month = m,
            today = LocalDate.now(zone),
            weeks = CalendarLogic.weeks(m),
            counts = counts,
            types = types,
            selected = day,
            filters = options,
            filter = active,
            files = CalendarLogic.arrange(CalendarLogic.applyFilter(all, active)),
            dayTotal = all.size,
            loaded = loaded,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState.initial(month.value, LocalDate.now(zone)))

    /** The Folders view: files per type, and the photos and videos of this month and the one before. */
    val library: StateFlow<FilesLibrary> = repository
        .filesBetween(CalendarLogic.startMillis(YearMonth.now(zone).minusMonths(1).atDay(1), zone), Long.MAX_VALUE)
        .map { files ->
            FilesLibrary(
                folders = repository.usageByCategory().associate { it.category to it.fileCount },
                months = files.filter { it.isMedia }
                    .groupBy { YearMonth.from(Instant.ofEpochMilli(it.displayDate.time).atZone(zone)) }
                    .toList(),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FilesLibrary(emptyMap(), emptyList()))

    /** A tap on a day of the shown month. */
    fun selectDay(date: LocalDate) {
        picked.value = date
        filter.value = null
    }

    /** From the month picker. */
    fun setMonth(target: YearMonth) {
        if (target == month.value) return
        month.value = target
        picked.value = null
        filter.value = null
    }

    /** A filter chip; null = All. */
    fun setFilter(category: FileCategory?) {
        filter.value = category
    }
}
