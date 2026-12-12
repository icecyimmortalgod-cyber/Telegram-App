package com.example.telegramstorage.ui.main

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.upload.UploadQueue
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Feeds the smart home card: gathers what [HomeCardPolicy] needs (failed and active uploads, whether uploads
 * may run, the dust numbers, today's nudge, a fresh celebration) and exposes the one [HomeCardState] to show.
 * The card only points the way: nothing here deletes or changes a file.
 */
@HiltViewModel
class HomeCardViewModel @Inject constructor(
    application: Application,
    private val queue: UploadQueue,
    private val repository: TelegramRepository,
) : AndroidViewModel(application) {

    private val app: Application get() = getApplication()

    /** Bumped when the screen comes back: the dust time, the Wi-Fi-only setting and the date may have changed. */
    private val refreshTick = MutableStateFlow(0)

    /** The dust nudge is on screen (kept in memory so it survives rotation but is not offered twice in a day). */
    private val nudgeShowing = MutableStateFlow(false)

    private val celebration = MutableStateFlow<Celebration?>(null)
    private var celebrationJob: Job? = null

    private val canUpload = combine(NetworkPolicy.wifiFlow(app), refreshTick) { onWifi, _ ->
        !NetworkPolicy.isWifiOnly(app) || onWifi
    }

    private val uploads = combine(queue.failedCount, queue.activeCount, canUpload) { failed, active, can ->
        Triple(failed, active, can)
    }

    /** (dust months, dust numbers); re-queried when the chosen time or the calendar day changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dust = refreshTick
        .map { DustPolicy.months(app) to DustNudgePolicy.epochDay(System.currentTimeMillis()) }
        .distinctUntilChanged()
        .flatMapLatest { (months, _) ->
            repository.dustSummary(DustPolicy.cutoffMillis(System.currentTimeMillis(), months))
                .map { months to it }
        }

    val state: StateFlow<HomeCardState> = combine(uploads, dust, nudgeShowing, celebration, refreshTick) {
            (failed, active, can), (months, summary), showing, celebrating, _ ->
        val today = DustNudgePolicy.epochDay(System.currentTimeMillis())
        HomeCardPolicy.resolve(
            HomeCardInputs(
                failedCount = failed,
                activeCount = active,
                canUpload = can,
                dust = summary,
                nudgeAllowed = DustNudgePolicy.mayShow(today, DustPolicy.lastNudgeDay(app), showing),
                celebration = celebrating,
            ),
            dustMonths = months,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeCardState.Happy)

    init {
        viewModelScope.launch { HomeCardEvents.celebrations.collect { celebrate(it) } }
    }

    /**
     * Records today's dust nudge as offered once the card is actually rendered on screen,
     * so background or transient view-model construction does not silently burn the daily nudge.
     */
    fun markNudgeShown() {
        if (!nudgeShowing.value) {
            DustPolicy.setLastNudgeDay(app, DustNudgePolicy.epochDay(System.currentTimeMillis()))
            nudgeShowing.value = true
        }
    }

    private fun celebrate(reason: Celebration) {
        celebrationJob?.cancel()
        celebration.value = reason
        celebrationJob = viewModelScope.launch {
            delay(HomeCardPolicy.CELEBRATION_MS)
            celebration.value = null
        }
    }

    fun refresh() {
        refreshTick.value++
    }

    /** Worried: put every failed upload back in the queue. */
    fun retryFailed() {
        viewModelScope.launch {
            try {
                queue.retryFailed()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep state unchanged if the DB write fails transiently.
            }
        }
    }

    /** Worried: forget the failed uploads. */
    fun dismissFailed() {
        viewModelScope.launch {
            try {
                queue.dismissFailed()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep state unchanged if the DB write fails transiently.
            }
        }
    }

    /** Cluttered: hide the nudge; it is not offered again today. */
    fun dismissNudge() {
        nudgeShowing.value = false
    }

    /** Cluttered, Review: hide the nudge and say which category has the most dust (null: none, stay where you are). */
    suspend fun review(): FileCategory? {
        dismissNudge()
        val cutoff = DustPolicy.cutoffMillis(System.currentTimeMillis(), DustPolicy.months(app))
        return repository.dustiestCategory(cutoff)
    }
}
