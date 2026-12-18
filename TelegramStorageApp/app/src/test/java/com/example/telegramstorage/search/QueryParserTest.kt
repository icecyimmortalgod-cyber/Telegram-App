package com.example.telegramstorage.search

import com.example.telegramstorage.data.PrivateIndexEntry
import com.example.telegramstorage.scan.LabelTaxonomy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryParserTest {

    @Test
    fun distinctGroupsAreAnded() {
        assertEquals(listOf(listOf("size:large"), listOf("anatomy:tits")), QueryParser.parse("big boobs"))
    }

    @Test
    fun sameGroupIsOred() {
        assertEquals(listOf(listOf("anatomy:tits", "anatomy:ass")), QueryParser.parse("boobs ass"))
    }

    @Test
    fun unknownOnlyIsEmpty() {
        assertTrue(QueryParser.parse("zzz qqq").isEmpty())
        assertTrue(QueryParser.parse("   ").isEmpty())
    }

    @Test
    fun resolveOrderAndCase() {
        assertEquals("size:large", LabelTaxonomy.resolve("  SIZE:Large ").single().code)
        assertEquals("anatomy:ass", LabelTaxonomy.resolve("Ass").single().code)
        assertEquals("anatomy:tits", LabelTaxonomy.resolve("BOOBS").single().code)
    }

    @Test
    fun captionRoundTrip() {
        val labels = LabelTaxonomy.fromCaption(LabelTaxonomy.captionFor(LabelTaxonomy.resolve("big") + LabelTaxonomy.resolve("ass")))
        assertEquals("size:large anatomy:ass", LabelTaxonomy.codesFor(labels))
    }

    private fun row(id: Long, labels: String, score: Float, at: Long) =
        PrivateIndexEntry(id, id, 1L, labels, score, 0L, at, null)

    @Test
    fun rankKeepsOneCodePerGroupAndOrdersByScoreThenDate() {
        val rows = listOf(
            row(1, "size:large", 0.9f, 10),
            row(2, "size:large anatomy:tits", 0.5f, 20),
            row(3, "size:large anatomy:ass", 0.5f, 30),
            row(4, "anatomy:tits", 0.99f, 40),
        )
        val hits = PrivateSearchRepository.rank(rows, listOf(listOf("size:large"), listOf("anatomy:tits", "anatomy:ass")))
        assertEquals(listOf(3L, 2L), hits.map { it.messageId })
    }

    @Test
    fun deepLinkText() {
        val hit = PrivateHit(7L, -1001L, emptyList(), 0f, null, 0L)
        assertEquals("tg://openmessage?chat_id=-1001&message_id=7", PrivateSearchRepository.deepLinkText(hit))
    }
}
