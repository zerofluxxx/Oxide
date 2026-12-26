package com.oxide.browser

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class BookmarkEntry(
    val url: String,
    val title: String,
    val createdAt: Long,
)

/** Plain-text serialization for [BookmarkEntry], testable without Android. */
object BookmarkCodec {

    private const val HEADER = "oxide-bookmarks-1"
    private const val FIELD_SEPARATOR = '|'
    private const val LINE_SEPARATOR = '\n'
    private const val FIELD_COUNT = 3

    fun encode(bookmarks: List<BookmarkEntry>): String {
        val out = StringBuilder(HEADER)
        for (bookmark in bookmarks) {
            out.append(LINE_SEPARATOR)
            out.append(bookmark.createdAt)
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(bookmark.url))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(bookmark.title))
        }
        return out.toString()
    }

    fun decode(raw: String?): List<BookmarkEntry> {
        if (raw.isNullOrEmpty()) {
            return emptyList()
        }
        val lines = raw.split(LINE_SEPARATOR)
        if (lines.firstOrNull() != HEADER) {
            return emptyList()
        }
        val bookmarks = ArrayList<BookmarkEntry>(lines.size - 1)
        for (line in lines.drop(1)) {
            decodeLine(line)?.let(bookmarks::add)
        }
        return bookmarks
    }

    private fun decodeLine(line: String): BookmarkEntry? {
        val fields = line.split(FIELD_SEPARATOR)
        if (fields.size != FIELD_COUNT) {
            return null
        }
        val createdAt = fields[0].toLongOrNull() ?: return null
        val url = decodeField(fields[1])
        if (url.isEmpty()) {
            return null
        }
        return BookmarkEntry(
            url = url,
            title = decodeField(fields[2]),
            createdAt = createdAt,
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
 * Local bookmarks, newest first. There is one bookmark per URL; toggling an
 * already-bookmarked page removes it.
 */
class BookmarkStore(private val file: File) {

    private val lock = Any()
    private val entries = ArrayList<BookmarkEntry>()

    init {
        val saved = runCatching { readFile() }.getOrDefault("")
        entries.addAll(BookmarkCodec.decode(saved))
    }

    fun all(): List<BookmarkEntry> = synchronized(lock) { entries.toList() }

    fun contains(url: String): Boolean = synchronized(lock) {
        entries.any { it.url == url }
    }

    /** Returns true when the page was added, false when it was removed. */
    fun toggle(url: String, title: String, createdAt: Long = System.currentTimeMillis()): Boolean {
        if (url.isEmpty()) {
            return false
        }
        synchronized(lock) {
            val index = entries.indexOfFirst { it.url == url }
            if (index >= 0) {
                entries.removeAt(index)
                persistLocked()
                return false
            }
            entries.add(0, BookmarkEntry(url, title.ifBlank { url }, createdAt))
            persistLocked()
            return true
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

    fun remove(bookmark: BookmarkEntry) {
        synchronized(lock) {
            if (entries.remove(bookmark)) {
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
        val text = BookmarkCodec.encode(entries)
        writeAtomically(file, text)
    }
}

/**
 * Writes [text] through a temporary file so an interrupted write cannot leave
 * a half-written store behind.
 */
internal fun writeAtomically(file: File, text: String) {
    val parent = file.parentFile
    if (parent != null && !parent.exists()) {
        check(parent.mkdirs() || parent.isDirectory) { "Could not create bookmark store directory" }
    }
    val tmp = File(file.parentFile, file.name + ".tmp")
    FileOutputStream(tmp).use { output ->
        output.write(text.toByteArray(Charsets.UTF_8))
        output.fd.sync()
    }
    try {
        Files.move(
            tmp.toPath(),
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
