package com.example.telegramstorage.ui.main

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.search.PrivateHit
import com.example.telegramstorage.search.PrivateSearchRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Feeds the Home screen: storage totals, dust numbers, per-category counts and the newest files. */
@HiltViewModel
class HomeViewModel @Inject constructor(
    application: Application,
    private val repository: TelegramRepository,
    private val privateSearch: PrivateSearchRepository,
) : AndroidViewModel(application) {

    private val app: Application get() = getApplication()

    /** Bumped by [refresh]: the dust time (Settings) or the calendar may have changed, so the cutoff is rebuilt. */
    private val refreshTick = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dust = refreshTick.flatMapLatest {
        repository.dustSummary(DustPolicy.cutoffMillis(System.currentTimeMillis(), DustPolicy.months(app)))
    }

    /** Null until Room emits the first snapshot, so Home does not flash 0 B / empty state on cold start. */
    val state: StateFlow<HomeState?> = combine(
        dust,
        repository.usageByCategoryFlow(),
        repository.recentFiles(RECENT_LIMIT),
    ) { summary, usage, recent -> HomeState.from(summary, usage, recent) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val query = MutableStateFlow("")

    /** The Home search text (from the search box); blank means "not searching". */
    fun setQuery(text: String) {
        query.value = text.trim()
    }

    /** Files of every category whose name contains the query, page by page; empty while the query is blank. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val searchResults: Flow<PagingData<TelegramFile>> = query
        .debounce(150)
        .distinctUntilChanged()
        .flatMapLatest { q -> if (q.isEmpty()) flowOf(PagingData.empty()) else repository.pagedSearchAll(q) }
        .cachedIn(viewModelScope)

    private val privateKind = MutableStateFlow(com.example.telegramstorage.search.PrivateKind.ANY)
    private val privateRange = MutableStateFlow(com.example.telegramstorage.search.PrivateDateRange.ANY)

    /** The type and date chips shown above the private results. */
    val privateFilterChoice: Flow<Pair<com.example.telegramstorage.search.PrivateKind, com.example.telegramstorage.search.PrivateDateRange>> =
        combine(privateKind, privateRange) { kind, range -> kind to range }

    fun setPrivateFilter(kind: com.example.telegramstorage.search.PrivateKind, range: com.example.telegramstorage.search.PrivateDateRange) {
        privateKind.value = kind
        privateRange.value = range
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val privateHits: Flow<List<PrivateHit>> = combine(
        query.debounce(150).distinctUntilChanged(), privateKind, privateRange,
    ) { q, kind, range -> Triple(q, kind, range) }
        .flatMapLatest { (q, kind, range) ->
            flow {
                emit(
                    if (q.isEmpty()) emptyList()
                    else runCatching { privateSearch.search(q, range.filter(kind, System.currentTimeMillis())) }.getOrDefault(emptyList()),
                )
            }
        }

    fun privateDeepLink(hit: PrivateHit) = privateSearch.deepLink(hit)

    /** Call from onResume. */
    fun refresh() {
        refreshTick.value++
    }

    companion object {
        const val RECENT_LIMIT = 8
    }
}
