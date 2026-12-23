package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoryStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store() = HistoryStore(File(folder.root, "history.txt"))

    @Test
    fun recordsNewestFirstAndPersists() {
        val store = store()
        store.record("https://example.com/", "Example", 1000L)
        store.record("https://mozilla.org/", "Mozilla", 2000L)

        assertEquals(
            listOf(
                HistoryEntry("https://mozilla.org/", "Mozilla", 2000L),
                HistoryEntry("https://example.com/", "Example", 1000L),
            ),
            store.all(),
        )
        assertEquals(store.all(), store().all())
    }

    @Test
    fun emptyUrlsAreIgnored() {
        val store = store()
        store.record("", "Nothing", 1000L)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun updateTitleUpdatesNewestMatchingEntry() {
        val store = store()
        store.record("https://example.com/", "", 1000L)
        store.record("https://example.com/", "Old", 2000L)
        store.updateTitle("https://example.com/", "Example")

        val entries = store.all()
        assertEquals("Example", entries[0].title)
        assertEquals("", entries[1].title)
        assertEquals("Example", store().all()[0].title)
    }

    @Test
    fun removeDeletesOnlyThatEntry() {
        val store = store()
        store.record("https://example.com/", "Example", 1000L)
        store.record("https://example.com/", "Example", 2000L)
        store.remove(store.all().first())

        assertEquals(1, store.all().size)
        assertEquals(1000L, store.all().single().visitedAt)
        assertEquals(1, store().all().size)
    }

    @Test
    fun clearRemovesEverything() {
        val store = store()
        store.record("https://example.com/", "Example", 1000L)
        store.clear()
        assertTrue(store.all().isEmpty())
        assertTrue(store().all().isEmpty())
    }

    @Test
    fun visitedMarksKnownUrls() {
        val store = store()
        store.record("https://example.com/", "Example", 1000L)
        assertTrue(store.contains("https://example.com/"))
        assertFalse(store.contains("https://other.test/"))

        val result = store.visited(
            arrayOf("https://example.com/", "https://other.test/"),
        )
        assertEquals(listOf(true, false), result.toList())
    }

    @Test
    fun historyIsCappedAtMaxEntries() {
        val store = store()
        for (index in 1..HistoryStore.MAX_ENTRIES + 5) {
            store.record("https://example.com/$index", "Page $index", index.toLong())
        }
        assertEquals(HistoryStore.MAX_ENTRIES, store.all().size)
        assertEquals("https://example.com/${HistoryStore.MAX_ENTRIES + 5}", store.all().first().url)
        assertEquals("https://example.com/6", store.all().last().url)
    }

    @Test
    fun codecEscapesSeparatorsAndNewlines() {
        val entries = listOf(
            HistoryEntry(
                url = "https://example.com/?a=1&b=x|y",
                title = "line one\nline two | pipe % percent",
                visitedAt = 123L,
            ),
        )
        val encoded = HistoryCodec.encode(entries)
        assertEquals(2, encoded.split('\n').size)
        assertEquals(entries, HistoryCodec.decode(encoded))
    }

    @Test
    fun codecRejectsMalformedData() {
        assertEquals(emptyList<HistoryEntry>(), HistoryCodec.decode(null))
        assertEquals(emptyList<HistoryEntry>(), HistoryCodec.decode(""))
        assertEquals(emptyList<HistoryEntry>(), HistoryCodec.decode("something else"))

        val raw = "oxide-history-1\n" +
            "bad line\n" +
            "abc|url|title\n" +
            "42||title\n" +
            "99|https://example.com/|Good\n" +
            "100|https://bad.test/\n"
        val decoded = HistoryCodec.decode(raw)
        assertEquals(listOf(HistoryEntry("https://example.com/", "Good", 99L)), decoded)
    }
}
