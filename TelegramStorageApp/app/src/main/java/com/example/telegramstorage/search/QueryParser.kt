package com.example.telegramstorage.search

import com.example.telegramstorage.scan.LabelTaxonomy

object QueryParser {
    fun parse(q: String): List<List<String>> {
        val byGroup = LinkedHashMap<String, MutableList<String>>()
        for (token in q.trim().split(Regex("\\s+"))) {
            if (token.isEmpty()) continue
            for (label in LabelTaxonomy.resolve(token)) {
                val codes = byGroup.getOrPut(label.group) { mutableListOf() }
                if (label.code !in codes) codes += label.code
            }
        }
        return byGroup.values.map { it.toList() }
    }
}
