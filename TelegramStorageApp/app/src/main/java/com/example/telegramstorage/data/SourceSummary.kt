package com.example.telegramstorage.data

/** One row of the Sources screen: a tag (null = no tag), how many files and bytes it holds, and its biggest category. */
data class SourceSummary(val tag: String?, val files: Int, val bytes: Long, val topCategory: FileCategory)

/** Pure grouping of [SourceStat] rows (one per tag and category) into Sources rows. Unit tested. */
object SourceGrouping {
    /** Largest first by bytes; the untagged group always goes last. Tags that differ only by case are one group. */
    fun summarize(stats: List<SourceStat>): List<SourceSummary> {
        val groups = stats.filter { it.fileCount > 0 }.groupBy { it.tag?.lowercase() }
        return groups.values.map { rows ->
            val top = rows.maxByOrNull { it.bytes }!!
            SourceSummary(
                tag = rows.first().tag,
                files = rows.sumOf { it.fileCount },
                bytes = rows.sumOf { it.bytes },
                topCategory = top.category,
            )
        }.sortedWith(compareBy<SourceSummary>({ it.tag == null }, { -it.bytes }))
    }
}
