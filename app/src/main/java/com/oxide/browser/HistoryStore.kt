package com.oxide.browser

import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

data class HistoryEntry(
    val url: String,
    val title: String,
    val visitedAt: Long,
)

/**
 * Plain-text serialization for [HistoryEntry]. Keeping it free of Android types
 * lets the format be unit tested on the JVM.
 */
object HistoryCodec {

    private const val HEADER = "oxide-history-1"
    private const val FIELD_SEPARATOR = '|'
    private const val LINE_SEPARATOR = '\n'
    private const val FIELD_COUNT = 3

    fun encode(entries: List<HistoryEntry>): String {
        val out = StringBuilder(HEADER)
        for (entry in entries) {
            out.append(LINE_SEPARATOR)
            out.append(entry.visitedAt)
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.url))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.title))
        }
        return out.toString()
    }

    fun decode(raw: String?): List<HistoryEntry> {
        if (raw.isNullOrEmpty()) {
            return emptyList()
        }
        val lines = raw.split(LINE_SEPARATOR)
        if (lines.firstOrNull() != HEADER) {
            return emptyList()
        }
        val entries = ArrayList<HistoryEntry>(lines.size - 1)
        for (line in lines.drop(1)) {
            decodeLine(line)?.let(entries::add)
        }
        return entries
    }

    private fun decodeLine(line: String): HistoryEntry? {
        val fields = line.split(FIELD_SEPARATOR)
        if (fields.size != FIELD_COUNT) {
            return null
        }
        val visitedAt = fields[0].toLongOrNull() ?: return null
        val url = decodeField(fields[1])
        if (url.isEmpty()) {
            return null
        }
        return HistoryEntry(
            url = url,
            title = decodeField(fields[2]),
            visitedAt = visitedAt,
        )
    }

    private fun encodeField(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun decodeField(value: String): String = try {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    } catch (_: IllegalArgumentException) {
        value
    }
}

/**
 * Local browsing history, newest first. Entries are written to a small text
 * file so they survive restarts; private tabs are never passed here.
 */
class HistoryStore(private val file: File) {

    private val lock = Any()
    private val entries = ArrayList<HistoryEntry>()

    init {
        val saved = runCatching { readFile() }.getOrDefault("")
        entries.addAll(HistoryCodec.decode(saved))
    }

    fun all(): List<HistoryEntry> = synchronized(lock) { entries.toList() }

    fun record(url: String, title: String, visitedAt: Long = System.currentTimeMillis()) {
        if (url.isEmpty()) {
            return
        }
        synchronized(lock) {
            entries.add(0, HistoryEntry(url, title, visitedAt))
            while (entries.size > MAX_ENTRIES) {
                entries.removeAt(entries.lastIndex)
            }
            persistLocked()
        }
    }

    fun updateTitle(url: String, title: String) {
        if (url.isEmpty() || title.isEmpty()) {
            return
        }
        synchronized(lock) {
            val index = entries.indexOfFirst { it.url == url }
            if (index < 0 || entries[index].title == title) {
                return
            }
            entries[index] = entries[index].copy(title = title)
            persistLocked()
        }
    }

    fun remove(entry: HistoryEntry) {
        synchronized(lock) {
            if (entries.remove(entry)) {
                persistLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (entries.isEmpty()) {
                return
            }
            entries.clear()
            persistLocked()
        }
    }

    fun contains(url: String): Boolean = synchronized(lock) {
        entries.any { it.url == url }
    }

    fun visited(urls: Array<String>): BooleanArray = synchronized(lock) {
        val known = entries.mapTo(HashSet()) { it.url }
        BooleanArray(urls.size) { known.contains(urls[it]) }
    }

    private fun readFile(): String {
        if (!file.isFile) {
            return ""
        }
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: IOException) {
            ""
        } catch (_: SecurityException) {
            ""
        }
    }

    private fun persistLocked() {
        val text = HistoryCodec.encode(entries)
        writeAtomically(file, text)
    }

    companion object {
        const val MAX_ENTRIES = 1000
    }
}
