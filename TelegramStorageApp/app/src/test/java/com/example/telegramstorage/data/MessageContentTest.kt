package com.example.telegramstorage.data

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MessageContentTest {
    private fun file(id: Int) = TdApi.File().also { it.id = id }

    private fun size(w: Int, h: Int, f: TdApi.File) =
        TdApi.PhotoSize().also { it.width = w; it.height = h; it.photo = f }

    private fun photo(vararg sizes: TdApi.PhotoSize) = TdApi.MessagePhoto().also { m ->
        m.photo = TdApi.Photo().also { it.sizes = arrayOf(*sizes) }
    }

    @Test
    fun aDocumentsMainFileIsTheDocumentItself() {
        val f = file(1)
        val content = TdApi.MessageDocument().also { m ->
            m.document = TdApi.Document().also { it.document = f }
        }
        assertSame(f, mainFileOf(content))
    }

    @Test
    fun aVideosMainFileIsTheVideoNotItsThumbnail() {
        val video = file(2)
        val content = TdApi.MessageVideo().also { m ->
            m.video = TdApi.Video().also {
                it.video = video
                it.thumbnail = TdApi.Thumbnail().also { t -> t.file = file(3) }
            }
        }
        assertSame(video, mainFileOf(content))
    }

    @Test
    fun aPhotosMainFileIsItsLargestSize() {
        val large = file(12)
        val content = photo(size(1280, 720, large), size(90, 51, file(10)), size(320, 180, file(11)))
        assertSame(large, mainFileOf(content))
    }

    @Test
    fun photoSizesAreSortedSmallestToLargest() {
        val content = photo(size(1280, 720, file(3)), size(90, 51, file(1)), size(320, 180, file(2)))
        assertEquals(listOf(1, 2, 3), photoSizes(content).map { it.photo.id })
    }

    @Test
    fun missingPartsAndOtherContentGiveNull() {
        assertNull(mainFileOf(null))
        assertNull(mainFileOf(TdApi.MessageText()))
        assertNull(mainFileOf(TdApi.MessageDocument())) // no Document object at all
        assertNull(mainFileOf(TdApi.MessagePhoto()))     // no Photo object at all
        assertEquals(emptyList<TdApi.PhotoSize>(), photoSizes(TdApi.MessagePhoto()))
    }
}
