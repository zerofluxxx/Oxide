package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabStorageTest {

    private val sample = listOf(
        SavedTab(
            id = 1L,
            url = "https://example.com/",
            title = "Example",
            state = """{"history":{"entries":[{"url":"https://example.com/"}]}}""",
            openerId = null,
            openedFromLink = false,
        ),
        SavedTab(
            id = 2L,
            url = "https://mozilla.org/en-US/",
            title = "Mozilla",
            state = null,
            openerId = 1L,
            openedFromLink = true,
        ),
    )

    @Test
    fun roundTripKeepsEveryField() {
        val decoded = TabStorage.decode(TabStorage.encode(sample))
        assertEquals(sample, decoded)
    }

    @Test
    fun roundTripKeepsLastUsedTimestamp() {
        val withTimestamp = sample.mapIndexed { index, tab ->
            tab.copy(lastUsed = 1_700_000_000_000L + index)
        }
        assertEquals(withTimestamp, TabStorage.decode(TabStorage.encode(withTimestamp)))
    }

    @Test
    fun decodeAcceptsLegacySixFieldLines() {
        val raw = "oxide-tabs-1\n5||0|https://example.com/|Example|"
        val decoded = TabStorage.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("https://example.com/", decoded.first().url)
        assertEquals(0L, decoded.first().lastUsed)
    }

    @Test
    fun roundTripKeepsHomeTab() {
        val home = listOf(
            SavedTab(
                id = 3L,
                url = "",
                title = "",
                state = null,
                openerId = null,
                openedFromLink = false,
            ),
        )
        assertEquals(home, TabStorage.decode(TabStorage.encode(home)))
    }

    @Test
    fun encodeDecodeEmptyList() {
        assertEquals(emptyList<SavedTab>(), TabStorage.decode(TabStorage.encode(emptyList())))
    }

    @Test
    fun decodeRejectsMissingOrUnknownFormat() {
        assertEquals(emptyList<SavedTab>(), TabStorage.decode(null))
        assertEquals(emptyList<SavedTab>(), TabStorage.decode(""))
        assertEquals(emptyList<SavedTab>(), TabStorage.decode("something else"))
    }

    @Test
    fun encodeEscapesSeparatorsAndNewlines() {
        val tricky = listOf(
            SavedTab(
                id = 7L,
                url = "https://example.com/?a=1&b=x|y",
                title = "line one\nline two | pipe % percent",
                state = """{"x":"a|b\nc"}""",
                openerId = 3L,
                openedFromLink = true,
            ),
        )
        val encoded = TabStorage.encode(tricky)
        assertEquals(2, encoded.split('\n').size)
        assertEquals(tricky, TabStorage.decode(encoded))
    }

    @Test
    fun decodeSkipsMalformedLinesAndKeepsGoodOnes() {
        val good = TabStorage.encode(sample.take(1)).substringAfter('\n')
        val raw = "oxide-tabs-1\n" +
            "not a tab\n" +
            "abc|3|0|url|title|\n" +
            "$good\n" +
            "9|1|0|only|three\n"
        val decoded = TabStorage.decode(raw)
        assertEquals(sample.take(1), decoded)
    }

    @Test
    fun decodeToleratesBrokenEscapes() {
        val raw = "oxide-tabs-1\n5||0|https://example.com/?q=%ZZ|bad%title|"
        val decoded = TabStorage.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("https://example.com/?q=%ZZ", decoded.first().url)
    }

    @Test
    fun selectionAfterClosePrefersOpener() {
        val ids = listOf(10L, 11L, 12L)
        // Closing 12, which was opened from 10, goes back to 10 even though it
        // is not the neighbour.
        assertEquals(10L, TabStorage.selectionAfterClose(ids, closedIndex = 2, openerId = 10L))
    }

    @Test
    fun selectionAfterCloseFallsBackToNeighbour() {
        val ids = listOf(10L, 11L, 12L)
        // Closed tab in the middle, no opener around: the tab that shifts into
        // its place (index 1) is selected.
        assertEquals(12L, TabStorage.selectionAfterClose(ids, closedIndex = 1, openerId = null))
        // Opener is gone (e.g. it was a private tab): same fallback.
        assertEquals(12L, TabStorage.selectionAfterClose(ids, closedIndex = 1, openerId = 99L))
    }

    @Test
    fun selectionAfterCloseClampsToLastRemainingTab() {
        val ids = listOf(10L, 11L, 12L)
        assertEquals(11L, TabStorage.selectionAfterClose(ids, closedIndex = 2, openerId = null))
    }

    @Test
    fun selectionAfterCloseOfLastTabIsNull() {
        assertNull(TabStorage.selectionAfterClose(listOf(10L), closedIndex = 0, openerId = null))
    }

    @Test
    fun selectionAfterCloseWithBadIndexReturnsFirst() {
        assertEquals(10L, TabStorage.selectionAfterClose(listOf(10L, 11L), closedIndex = 5, openerId = null))
    }
}
