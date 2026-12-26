package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookmarkStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store() = BookmarkStore(File(folder.root, "bookmarks.txt"))

    @Test
    fun toggleAddsThenRemovesAndPersists() {
        val store = store()
        assertTrue(store.toggle("https://example.com/", "Example", 1000L))
        assertTrue(store.contains("https://example.com/"))
        assertEquals(
            listOf(BookmarkEntry("https://example.com/", "Example", 1000L)),
            store().all(),
        )

        assertFalse(store.toggle("https://example.com/", "Example", 2000L))
        assertFalse(store.contains("https://example.com/"))
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun blankTitleFallsBackToUrl() {
        val store = store()
        store.toggle("https://example.com/", "")
        assertEquals("https://example.com/", store.all().single().title)
    }

    @Test
    fun updateTitleUpdatesBookmark() {
        val store = store()
        store.toggle("https://example.com/", "Example")
        store.updateTitle("https://example.com/", "Example Site")
        assertEquals("Example Site", store.all().single().title)
        assertEquals("Example Site", store().all().single().title)
    }

    @Test
    fun removeDeletesOnlyMatchingBookmark() {
        val store = store()
        store.toggle("https://example.com/", "Example", 1000L)
        store.toggle("https://mozilla.org/", "Mozilla", 2000L)
        store.remove(store.all().first())

        assertEquals(1, store.all().size)
        assertEquals("https://example.com/", store.all().single().url)
        assertEquals(1, store().all().size)
    }

    @Test
    fun clearRemovesAllBookmarks() {
        val store = store()
        store.toggle("https://example.com/", "Example")
        store.clear()
        assertTrue(store.all().isEmpty())
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun codecRoundTripWithTrickyFields() {
        val bookmarks = listOf(
            BookmarkEntry(
                url = "https://example.com/?a=1&b=x|y",
                title = "line one\nline two | pipe % percent",
                createdAt = 77L,
            ),
        )
        val encoded = BookmarkCodec.encode(bookmarks)
        assertEquals(2, encoded.split('\n').size)
        assertEquals(bookmarks, BookmarkCodec.decode(encoded))
    }

    @Test
    fun codecRejectsMalformedLines() {
        assertEquals(emptyList<BookmarkEntry>(), BookmarkCodec.decode(null))
        assertEquals(emptyList<BookmarkEntry>(), BookmarkCodec.decode("wrong"))

        val raw = "oxide-bookmarks-1\n" +
            "bad\n" +
            "x|url|title\n" +
            "10||title\n" +
            "20|https://example.com/|Good\n"
        assertEquals(
            listOf(BookmarkEntry("https://example.com/", "Good", 20L)),
            BookmarkCodec.decode(raw),
        )
    }

    @Test
    fun atomicWriteReplacesOldContent() {
        val target = File(folder.root, "atomic.txt")
        target.writeText("old")
        writeAtomically(target, "new")
        assertEquals("new", target.readText())
        assertFalse(File(folder.root, "atomic.txt.tmp").exists())
    }
}
