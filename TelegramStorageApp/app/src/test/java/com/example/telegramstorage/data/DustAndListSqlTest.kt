package com.example.telegramstorage.data

import java.util.Calendar
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DustAndListSqlTest {

    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 26, 12, 0, 0) }.timeInMillis

    private fun file(uploaded: Long, opened: Long? = null, keep: Boolean = false) = TelegramFile(
        fileName = "a", fileSize = 1, mimeType = "x", category = FileCategory.IMAGES, channelId = 1, messageId = 1,
        uploadedAt = Date(uploaded), lastOpenedAt = opened?.let { Date(it) }, keepForever = keep,
    )

    @Test
    fun cutoffIsTheChosenNumberOfMonthsBack() {
        val cutoff = DustPolicy.cutoffMillis(now, 12)
        val c = Calendar.getInstance().apply { timeInMillis = cutoff }
        assertEquals(2025, c.get(Calendar.YEAR))
        assertEquals(Calendar.NOVEMBER, c.get(Calendar.MONTH))
    }

    @Test
    fun aFileIsDustyOnlyWhenOldUnopenedAndNotKept() {
        val cutoff = DustPolicy.cutoffMillis(now, 12)
        val old = cutoff - 1000
        assertTrue(DustPolicy.isDusty(file(old), cutoff))
        assertFalse("opened recently", DustPolicy.isDusty(file(old, opened = now), cutoff))
        assertFalse("kept forever", DustPolicy.isDusty(file(old, keep = true), cutoff))
        assertFalse("recent upload", DustPolicy.isDusty(file(now), cutoff))
    }

    @Test
    fun ageChipAndFade() {
        assertNull(DustPolicy.ageChip(11))
        assertEquals("1y", DustPolicy.ageChip(12))
        assertEquals("2y", DustPolicy.ageChip(24))
        assertEquals("3y+", DustPolicy.ageChip(60))
        assertEquals(1f, DustPolicy.fadeAlpha(2, false), 0f)
        assertEquals(0.55f, DustPolicy.fadeAlpha(40, false), 0f)
        assertEquals(1f, DustPolicy.fadeAlpha(40, true), 0f)
    }

    @Test
    fun listSqlFiltersAndSorts() {
        val plain = ListSql.list(ListSpec(FileCategory.IMAGES))
        assertTrue(plain.first.endsWith("ORDER BY COALESCE(taken_at, uploaded_at) DESC, id DESC"))
        assertEquals(listOf<Any>("IMAGES"), plain.second.toList())

        val full = ListSql.list(ListSpec(FileCategory.PDFS, query = "50%", dustyOnly = true, dustCutoff = 99L, biggestFirst = true))
        assertTrue(full.first.contains("file_name LIKE"))
        assertTrue(full.first.contains("ocr_text LIKE"))
        assertTrue(full.first.contains("keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < ?"))
        assertTrue(full.first.endsWith("ORDER BY file_size DESC, id DESC"))
        assertEquals(listOf<Any>("PDFS", "50\\%", "50\\%", "50\\%", 99L), full.second.toList())
    }

    @Test
    fun listSqlFiltersBySourceTag() {
        val tagged = ListSql.list(ListSpec(FileCategory.IMAGES, sourceTag = "Snapchat"))
        assertTrue(tagged.first.contains("source_tag = ? COLLATE NOCASE"))
        assertEquals(listOf<Any>("IMAGES", "Snapchat"), tagged.second.toList())
        val none = ListSql.list(ListSpec(FileCategory.IMAGES, sourceTag = SourceTag.UNTAGGED))
        assertTrue(none.first.contains("source_tag IS NULL"))
        assertEquals(listOf<Any>("IMAGES"), none.second.toList())
    }

    @Test
    fun monthSqlPutsTheDustCutoffFirst() {
        val (sql, args) = ListSql.months(ListSpec(FileCategory.IMAGES, dustCutoff = 7L))
        assertTrue(sql.contains("GROUP BY ym ORDER BY ym DESC"))
        assertEquals(listOf<Any>(7L, "IMAGES"), args.toList())
    }
}
