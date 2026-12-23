package com.oxide.browser

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * One tab as it is written to disk.
 *
 * [state] is a serialized GeckoSession.SessionState, which restores the page
 * history and scroll position. Only normal tabs ever end up here; private tabs
 * are deliberately never persisted.
 */
data class SavedTab(
    val id: Long,
    val url: String,
    val title: String,
    val state: String?,
    val openerId: Long?,
    val openedFromLink: Boolean,
    /** Wall-clock time the tab was last selected; 0 for files from older versions. */
    val lastUsed: Long = 0L,
)

/**
 * Serializes the tab list for SharedPreferences and works out which tab to
 * show after closing one.
 *
 * The format is deliberately plain text so it can be unit tested without
 * Android or Gecko on the classpath: a header line followed by one line per
 * tab, with the free-form fields URL-encoded so they cannot contain the
 * separators.
 */
object TabStorage {

    private const val HEADER = "oxide-tabs-1"
    private const val FIELD_SEPARATOR = '|'
    private const val LINE_SEPARATOR = '\n'
    private const val LEGACY_FIELD_COUNT = 6
    private const val FIELD_COUNT = 7

    fun encode(tabs: List<SavedTab>): String {
        val out = StringBuilder(HEADER)
        for (tab in tabs) {
            out.append(LINE_SEPARATOR)
            out.append(tab.id)
            out.append(FIELD_SEPARATOR)
            out.append(tab.openerId?.toString().orEmpty())
            out.append(FIELD_SEPARATOR)
            out.append(if (tab.openedFromLink) "1" else "0")
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(tab.url))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(tab.title))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(tab.state.orEmpty()))
            out.append(FIELD_SEPARATOR)
            out.append(tab.lastUsed)
        }
        return out.toString()
    }

    /** Returns an empty list for missing, empty or unrecognised input. */
    fun decode(raw: String?): List<SavedTab> {
        if (raw.isNullOrEmpty()) {
            return emptyList()
        }
        val lines = raw.split(LINE_SEPARATOR)
        if (lines.firstOrNull() != HEADER) {
            return emptyList()
        }

        val tabs = ArrayList<SavedTab>(lines.size - 1)
        for (line in lines.drop(1)) {
            val tab = decodeLine(line) ?: continue
            tabs.add(tab)
        }
        return tabs
    }

    private fun decodeLine(line: String): SavedTab? {
        val fields = line.split(FIELD_SEPARATOR)
        if (fields.size != LEGACY_FIELD_COUNT && fields.size != FIELD_COUNT) {
            return null
        }
        val id = fields[0].toLongOrNull() ?: return null
        val openerId = fields[1].toLongOrNull()
        val state = decodeField(fields[5])
        return SavedTab(
            id = id,
            url = decodeField(fields[3]),
            title = decodeField(fields[4]),
            state = state.ifEmpty { null },
            openerId = openerId,
            openedFromLink = fields[2] == "1",
            lastUsed = if (fields.size == FIELD_COUNT) fields[6].toLongOrNull() ?: 0L else 0L,
        )
    }

    /**
     * The tab to select after the tab at [closedIndex] is removed: the tab it
     * was opened from when that one is still around, otherwise its neighbour,
     * otherwise the last remaining tab. Null when nothing is left.
     */
    fun selectionAfterClose(tabIds: List<Long>, closedIndex: Int, openerId: Long?): Long? {
        if (tabIds.isEmpty() || closedIndex !in tabIds.indices) {
            return tabIds.firstOrNull()
        }
        val remaining = tabIds.filterIndexed { index, _ -> index != closedIndex }
        if (remaining.isEmpty()) {
            return null
        }
        if (openerId != null && remaining.contains(openerId)) {
            return openerId
        }
        return remaining[closedIndex.coerceAtMost(remaining.lastIndex)]
    }

    private fun encodeField(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun decodeField(value: String): String = try {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    } catch (e: IllegalArgumentException) {
        value
    }
}
