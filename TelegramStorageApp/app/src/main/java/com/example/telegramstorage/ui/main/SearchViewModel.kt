package com.example.telegramstorage.ui.main

import androidx.lifecycle.ViewModel
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.ListSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * What the category lists are filtered by, shared by MainActivity and every category page:
 * the toolbar search text, the "Dusty" chip, "Biggest first", and how many months count as dust.
 */
class SearchViewModel : ViewModel() {
    val query = MutableStateFlow("")
    val dusty = MutableStateFlow(false)
    val biggestFirst = MutableStateFlow(false)
    val dustMonths = MutableStateFlow(DustPolicy.DEFAULT_MONTHS)

    /** The list definition for [category]; emits again whenever a filter changes. */
    fun specs(category: FileCategory): Flow<ListSpec> =
        combine(query, dusty, biggestFirst, dustMonths) { q, d, b, months ->
            ListSpec(
                category = category,
                query = q.trim(),
                dustyOnly = d,
                dustCutoff = DustPolicy.cutoffMillis(System.currentTimeMillis(), months),
                biggestFirst = b,
            )
        }
}
