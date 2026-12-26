package com.oxide.browser

import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

enum class DownloadStatus {
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
}

/** A download can only continue over a plain HTTP GET. */
fun isResumableUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) ||
        url.startsWith("https://", ignoreCase = true)

data class DownloadEntry(
    val name: String,
    val uri: String,
    val size: Long,
    val mimeType: String,
    val downloadedAt: Long,
    val id: Long = 0L,
    val status: DownloadStatus = DownloadStatus.COMPLETED,
    val downloaded: Long = size,
    val url: String = "",
    val referrer: String = "",
) {
    val canResume: Boolean
        get() = isResumableUrl(url) &&
            (status == DownloadStatus.PAUSED || status == DownloadStatus.FAILED)
}

/**
 * Plain-text serialization for [DownloadEntry]. Private downloads are never
 * passed here, so they cannot appear in the Downloads list.
 */
object DownloadCodec {

    private const val HEADER_V1 = "oxide-downloads-1"
    private const val HEADER_V2 = "oxide-downloads-2"
    private const val HEADER_V3 = "oxide-downloads-3"
    private const val HEADER = "oxide-downloads-4"
    private const val FIELD_SEPARATOR = '|'
    private const val LINE_SEPARATOR = '\n'
    private const val FIELD_COUNT_V1 = 5
    private const val FIELD_COUNT_V2 = 8
    private const val FIELD_COUNT_V3 = 9
    private const val FIELD_COUNT = 10

    fun encode(entries: List<DownloadEntry>): String {
        val out = StringBuilder(HEADER)
        for (entry in entries) {
            out.append(LINE_SEPARATOR)
            out.append(entry.id)
            out.append(FIELD_SEPARATOR)
            out.append(entry.downloadedAt)
            out.append(FIELD_SEPARATOR)
            out.append(entry.size)
            out.append(FIELD_SEPARATOR)
            out.append(entry.downloaded)
            out.append(FIELD_SEPARATOR)
            out.append(entry.status.name)
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.name))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.uri))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.mimeType))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.url))
            out.append(FIELD_SEPARATOR)
            out.append(encodeField(entry.referrer))
        }
        return out.toString()
    }

    fun decode(raw: String?): List<DownloadEntry> {
        if (raw.isNullOrEmpty()) {
            return emptyList()
        }
        val lines = raw.split(LINE_SEPARATOR)
        val entries = ArrayList<DownloadEntry>(lines.size - 1)
        when (lines.firstOrNull()) {
            HEADER -> for (line in lines.drop(1)) {
                decodeLine(line, FIELD_COUNT)?.let(entries::add)
            }
            HEADER_V3 -> for (line in lines.drop(1)) {
                decodeLine(line, FIELD_COUNT_V3)?.let(entries::add)
            }
            HEADER_V2 -> for (line in lines.drop(1)) {
                decodeLine(line, FIELD_COUNT_V2)?.let(entries::add)
            }
            HEADER_V1 -> for (line in lines.drop(1)) {
                decodeLegacyLine(line)?.let(entries::add)
            }
            else -> return emptyList()
        }
        return entries
    }

    private fun decodeLine(line: String, fieldCount: Int): DownloadEntry? {
        val fields = line.split(FIELD_SEPARATOR)
        if (fields.size != fieldCount) {
            return null
        }
        val id = fields[0].toLongOrNull() ?: return null
        val downloadedAt = fields[1].toLongOrNull() ?: return null
        val size = fields[2].toLongOrNull() ?: return null
        val downloaded = fields[3].toLongOrNull() ?: return null
        val status = runCatching { DownloadStatus.valueOf(fields[4]) }.getOrNull() ?: return null
        val name = decodeField(fields[5])
        val uri = decodeField(fields[6])
        if (name.isEmpty()) {
            return null
        }
        return DownloadEntry(
            name = name,
            uri = uri,
            size = size,
            mimeType = decodeField(fields[7]),
            downloadedAt = downloadedAt,
            id = id,
            status = status,
            downloaded = downloaded,
            url = if (fieldCount > FIELD_COUNT_V2) decodeField(fields[8]) else "",
            referrer = if (fieldCount > FIELD_COUNT_V3) decodeField(fields[9]) else "",
        )
    }

    private fun decodeLegacyLine(line: String): DownloadEntry? {
        val fields = line.split(FIELD_SEPARATOR)
        if (fields.size != FIELD_COUNT_V1) {
            return null
        }
        val downloadedAt = fields[0].toLongOrNull() ?: return null
        val size = fields[1].toLongOrNull() ?: return null
        val name = decodeField(fields[2])
        val uri = decodeField(fields[3])
        if (name.isEmpty() || uri.isEmpty()) {
            return null
        }
        return DownloadEntry(
            name = name,
            uri = uri,
            size = size,
            mimeType = decodeField(fields[4]),
            downloadedAt = downloadedAt,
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
 * Downloads from normal tabs, newest first, including active ones while they
 * run. Private downloads are deliberately not recorded. An entry interrupted
 * by process death loads as [DownloadStatus.PAUSED] (or failed when its URL
 * cannot be resumed), and its partial file is kept so it can continue.
 */
class DownloadStore(private val file: File) {

    private val lock = Any()
    private val entries = ArrayList<DownloadEntry>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val interruptedIds = ArrayList<Long>()
    private var nextId = 0L
    private var lastProgressNotify = 0L

    init {
        val saved = runCatching { readFile() }.getOrDefault("")
        var interrupted = false
        for (entry in DownloadCodec.decode(saved)) {
            if (entry.status == DownloadStatus.RUNNING) {
                val resumable = isResumableUrl(entry.url)
                entries.add(
                    entry.copy(
                        status = if (resumable) {
                            DownloadStatus.PAUSED
                        } else {
                            DownloadStatus.FAILED
                        },
                    ),
                )
                if (resumable) {
                    interruptedIds.add(entry.id)
                }
                interrupted = true
            } else {
                entries.add(entry)
            }
        }
        nextId = maxOf(System.currentTimeMillis(), entries.maxOfOrNull { it.id } ?: 0L)
        if (interrupted) {
            persistLocked()
        }
    }

    fun all(): List<DownloadEntry> = synchronized(lock) { entries.toList() }

    /** Empties the list; the downloaded files themselves stay on disk. */
    fun clear() {
        synchronized(lock) {
            entries.clear()
            persistLocked()
        }
        notifyChanged()
    }

    /** Ids left running by a dead process, cleared after the controller resumes them. */
    fun consumeInterruptedIds(): List<Long> = synchronized(lock) {
        val result = interruptedIds.toList()
        interruptedIds.clear()
        result
    }

    fun find(id: Long): DownloadEntry? = synchronized(lock) {
        entries.firstOrNull { it.id == id }
    }

    fun newId(): Long = synchronized(lock) {
        nextId = maxOf(nextId + 1, System.currentTimeMillis())
        nextId
    }

    fun add(entry: DownloadEntry) {
        synchronized(lock) {
            entries.add(0, entry)
            while (entries.size > MAX_ENTRIES) {
                val removableIndex = entries.indexOfLast {
                    it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED
                }
                if (removableIndex < 0) break
                entries.removeAt(removableIndex)
            }
            persistLocked()
        }
        notifyChanged()
    }

    fun updateProgress(id: Long, downloaded: Long) {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id && it.status == DownloadStatus.RUNNING }
            if (index < 0 || entries[index].downloaded == downloaded) {
                false
            } else {
                entries[index] = entries[index].copy(downloaded = downloaded)
                val now = System.currentTimeMillis()
                if (now - lastProgressNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
                    lastProgressNotify = now
                    true
                } else {
                    false
                }
            }
        }
        if (changed) {
            notifyChanged()
        }
    }

    /** Restores progress from the partial file after a restart. */
    fun restoreProgress(id: Long, downloaded: Long) {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            if (index < 0 ||
                entries[index].status == DownloadStatus.COMPLETED ||
                entries[index].downloaded == downloaded
            ) {
                false
            } else {
                entries[index] = entries[index].copy(downloaded = downloaded)
                persistLocked()
                true
            }
        }
        if (changed) {
            notifyChanged()
        }
    }

    fun pause(id: Long) {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id && it.status == DownloadStatus.RUNNING }
            if (index < 0) {
                false
            } else {
                entries[index] = entries[index].copy(status = DownloadStatus.PAUSED)
                persistLocked()
                true
            }
        }
        if (changed) {
            notifyChanged()
        }
    }

    fun markRunning(id: Long): Boolean {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            val entry = entries.getOrNull(index)
            if (entry == null ||
                (entry.status != DownloadStatus.PAUSED && entry.status != DownloadStatus.FAILED)
            ) {
                false
            } else {
                entries[index] = entry.copy(status = DownloadStatus.RUNNING)
                persistLocked()
                true
            }
        }
        if (changed) {
            notifyChanged()
        }
        return changed
    }

    /** Returns false when the entry was already removed, e.g. by the user. */
    fun complete(id: Long, name: String, uri: String, size: Long): Boolean {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            if (index < 0) {
                false
            } else {
                entries[index] = entries[index].copy(
                    name = name,
                    uri = uri,
                    size = size,
                    downloaded = size,
                    status = DownloadStatus.COMPLETED,
                    downloadedAt = System.currentTimeMillis(),
                )
                persistLocked()
                true
            }
        }
        if (changed) {
            notifyChanged()
        }
        return changed
    }

    fun fail(id: Long) {
        val changed = synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            if (index < 0 || entries[index].status != DownloadStatus.RUNNING) {
                false
            } else {
                entries[index] = entries[index].copy(status = DownloadStatus.FAILED)
                persistLocked()
                true
            }
        }
        if (changed) {
            notifyChanged()
        }
    }

    fun remove(entry: DownloadEntry): DownloadEntry? {
        val removed = synchronized(lock) {
            val removedEntry = if (entry.id != 0L) {
                val index = entries.indexOfFirst { it.id == entry.id }
                if (index < 0) null else entries.removeAt(index)
            } else {
                if (entries.remove(entry)) entry else null
            }
            if (removedEntry != null) {
                persistLocked()
            }
            removedEntry
        }
        if (removed != null) {
            notifyChanged()
        }
        return removed
    }

    fun addListener(listener: () -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    private fun notifyChanged() {
        val snapshot = synchronized(lock) { listeners.toList() }
        for (listener in snapshot) {
            runCatching { listener() }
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
        writeAtomically(file, DownloadCodec.encode(entries))
    }

    companion object {
        const val MAX_ENTRIES = 500
        private const val PROGRESS_NOTIFY_INTERVAL_MS = 300L
    }
}
