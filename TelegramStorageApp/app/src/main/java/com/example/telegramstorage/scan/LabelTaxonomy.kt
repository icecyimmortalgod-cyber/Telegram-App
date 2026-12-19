package com.example.telegramstorage.scan

data class Label(
    val group: String,
    val code: String,
    val text: String,
    val synonyms: List<String> = emptyList(),
)

object LabelTaxonomy {
    private val SEED = listOf(
        Label("size", "size:large", "large", listOf("big")),
        Label("anatomy", "anatomy:tits", "tits", listOf("boobs")),
        Label("anatomy", "anatomy:ass", "ass"),
    )

    @Volatile
    var labels: List<Label> = SEED
        private set

    fun install(list: List<Label>) {
        labels = list
    }

    fun byCode(code: String): Label? = labels.firstOrNull { it.code == code }

    fun resolve(term: String): List<Label> {
        val t = term.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val all = labels
        return all.filter { it.code.lowercase() == t }.ifEmpty {
            all.filter { it.text.trim().lowercase() == t }
        }.ifEmpty {
            all.filter { l -> l.synonyms.any { it.trim().lowercase() == t } }
        }
    }

    fun codesFor(labels: List<Label>): String = labels.map { it.code }.distinct().joinToString(" ")

    fun captionFor(labels: List<Label>): String = labels.map { it.text }.distinct().joinToString(", ")

    fun fromCaption(caption: String): List<Label> =
        caption.split(',', ';', '\n').flatMap { resolve(it) }.distinctBy { it.code }
}
