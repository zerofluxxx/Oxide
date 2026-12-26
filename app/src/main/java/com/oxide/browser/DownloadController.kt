package com.oxide.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class DownloadInfo(
    val fileName: String,
    val mimeType: String,
    val size: Long?,
    val url: String = "",
    val referrer: String = "",
)

private const val MAX_DATA_URL_BYTES = 16 * 1024 * 1024
private const val MAX_DATA_URL_CHARS = MAX_DATA_URL_BYTES * 2

/** Builds the ACTION_VIEW intent with read access to the published download URI. */
fun downloadOpenIntent(uri: Uri, fileName: String, mimeType: String): Intent =
    Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType.ifBlank { "*/*" })
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

/** Always shows the system "Open with" chooser instead of silently picking a default app. */
fun downloadChooserIntent(uri: Uri, fileName: String, mimeType: String, title: String): Intent {
    val target = downloadOpenIntent(uri, fileName, mimeType)
    return Intent.createChooser(target, title).apply {
        clipData = target.clipData
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

fun isApkDownload(fileName: String, mimeType: String): Boolean =
    fileName.substringAfterLast('.', "").equals("apk", ignoreCase = true) ||
        mimeType.substringBefore(';').trim().equals(APK_MIME_TYPE, ignoreCase = true)

/** Extracts the filename, MIME type and size from a GeckoView download response. */
fun downloadInfoFrom(
    response: WebResponse,
    referrer: String = "",
    fallbackName: String = "download",
): DownloadInfo {
    // data: and blob: URIs have no usable path, so they keep the generic name.
    val uriName = response.uri
        .takeIf { it.startsWith("http", ignoreCase = true) }
        ?.let { runCatching { Uri.parse(it).lastPathSegment }.getOrNull() }
    val fallback = appendMimeExtension(fallbackName, response.headers["content-type"])
    val rawName = filenameFromContentDisposition(response.headers["content-disposition"])
        ?: uriName?.takeIf { it.isNotEmpty() }
        ?: fallback
    val fileName = sanitizeFileName(rawName)
    return DownloadInfo(
        fileName = fileName,
        mimeType = resolveMimeType(response.headers["content-type"], fileName),
        size = response.headers["content-length"]?.trim()?.toLongOrNull(),
        url = response.uri,
        referrer = referrer,
    )
}

data class DecodedDataUrl(val mimeType: String, val bytes: ByteArray)

data class DownloadSource(val info: DownloadInfo, val body: InputStream)

/** blob:, streaming and HLS/DASH manifests cannot be saved as a single file. */
fun isSavableContextUrl(url: String?): Boolean {
    val value = url?.trim().orEmpty()
    if (value.isEmpty()) return false
    val lower = value.lowercase()
    if (lower.startsWith("blob:") ||
        lower.startsWith("mediastream:") ||
        lower.startsWith("streaming:")
    ) {
        return false
    }
    if (lower.startsWith("data:")) return value.contains(',')
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    val path = lower.substringBefore('#').substringBefore('?')
    return !path.endsWith(".m3u8") && !path.endsWith(".mpd")
}

/** Decodes a data: URL without touching the network. */
fun decodeDataUrl(url: String): DecodedDataUrl? {
    if (!url.startsWith("data:", ignoreCase = true)) return null
    val comma = url.indexOf(',')
    if (comma < 0) return null
    val meta = url.substring(5, comma)
    val payload = url.substring(comma + 1)
    if (payload.length > MAX_DATA_URL_CHARS) return null
    val parts = meta.split(';')
    val mimeType = parts.firstOrNull()
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.contains('/') }
        ?: "text/plain"
    val base64 = parts.drop(1).any { it.trim().equals("base64", ignoreCase = true) }
    val bytes = try {
        if (base64) {
            Base64.getDecoder().decode(payload.filterNot { it.isWhitespace() })
        } else {
            percentDecode(payload)
        }
    } catch (_: IllegalArgumentException) {
        return null
    }
    val decoded = bytes ?: return null
    if (decoded.size > MAX_DATA_URL_BYTES) return null
    return DecodedDataUrl(mimeType, decoded)
}

fun downloadFromDataUrl(
    url: String,
    fallbackBase: String = "download",
    referrer: String = "",
): DownloadSource? {
    val decoded = decodeDataUrl(url) ?: return null
    val base = if (fallbackBase.isBlank()) "download" else fallbackBase
    val fileName = sanitizeFileName(appendMimeExtension(base, decoded.mimeType))
    val info = DownloadInfo(
        fileName = fileName,
        mimeType = resolveMimeType(decoded.mimeType, fileName),
        size = decoded.bytes.size.toLong(),
        url = "",
        referrer = referrer,
    )
    return DownloadSource(info, ByteArrayInputStream(decoded.bytes))
}

private fun percentDecode(input: String): ByteArray? {
    val out = ByteArrayOutputStream(input.length)
    var index = 0
    while (index < input.length) {
        val c = input[index]
        if (c == '%' && index + 2 < input.length) {
            val hi = Character.digit(input[index + 1], 16)
            val lo = Character.digit(input[index + 2], 16)
            if (hi >= 0 && lo >= 0) {
                if (out.size() >= MAX_DATA_URL_BYTES) return null
                out.write((hi shl 4) or lo)
                index += 3
                continue
            }
        }
        if (c.code < 0x80) {
            if (out.size() >= MAX_DATA_URL_BYTES) return null
            out.write(c.code)
            index++
        } else {
            val codePoint = input.codePointAt(index)
            val count = Character.charCount(codePoint)
            val encoded = input.substring(index, index + count).toByteArray(Charsets.UTF_8)
            if (out.size() + encoded.size > MAX_DATA_URL_BYTES) return null
            out.write(encoded, 0, encoded.size)
            index += count
        }
    }
    return out.toByteArray()
}

private fun appendMimeExtension(base: String, contentType: String?): String {
    if (base.contains('.')) return base
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (!mime.contains('/')) return base
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (extension.isNullOrEmpty()) base else "$base.$extension"
}

private val dangerousExtensions = setOf("apk", "exe", "msi", "bat", "cmd", "scr", "vbs", "ps1")

/** The file types Chrome and Firefox warn about before downloading. */
fun isDangerousDownload(info: DownloadInfo): Boolean =
    info.fileName.substringAfterLast('.', "").lowercase() in dangerousExtensions ||
        info.mimeType == "application/vnd.android.package-archive"

private val filenameStarPattern = Regex("(?i)filename\\*\\s*=\\s*([^;]+)")
private val filenameQuotedPattern = Regex("(?i)filename\\s*=\\s*\"([^\"]*)\"")
private val filenamePlainPattern = Regex("(?i)filename\\s*=\\s*([^;]+)")

private fun filenameFromContentDisposition(header: String?): String? {
    if (header.isNullOrBlank()) {
        return null
    }
    val star = filenameStarPattern.find(header)?.groupValues?.getOrNull(1)?.trim()
    if (!star.isNullOrEmpty()) {
        val value = star.trim('"')
        val parts = value.split('\'', limit = 3)
        val charset = if (parts.size == 3) parts[0].ifBlank { "UTF-8" } else "UTF-8"
        val encoded = if (parts.size == 3) parts[2] else value
        return try {
            URLDecoder.decode(encoded, charset)
        } catch (_: Exception) {
            encoded
        }
    }
    val quoted = filenameQuotedPattern.find(header)?.groupValues?.getOrNull(1)
    if (!quoted.isNullOrEmpty()) {
        return quoted
    }
    return filenamePlainPattern.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        ?.takeIf { it.isNotEmpty() }
}

private fun sanitizeFileName(raw: String): String {
    val withoutPath = raw.substringAfterLast('/').substringAfterLast('\\')
    val cleaned = withoutPath.replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_").trim()
    val name = when {
        cleaned.isEmpty() || cleaned == "." || cleaned == ".." -> "download"
        cleaned.length > 180 -> cleaned.take(180)
        else -> cleaned
    }
    return name.ifEmpty { "download" }
}

private fun resolveMimeType(contentType: String?, fileName: String): String {
    val header = contentType?.substringBefore(';')?.trim()
    if (!header.isNullOrEmpty() && header.contains('/')) {
        return header
    }
    val extension = fileName.substringAfterLast('.', "").lowercase()
    if (extension.isNotEmpty()) {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
    }
    return "application/octet-stream"
}

/**
 * Writes a GeckoView download stream into app storage first and publishes it
 * to the shared Downloads collection once complete. Partial files are kept
 * across process death and resumed with a range request sent through Gecko, so
 * cookies, user agent and referrer match the page that started the download.
 * Runs on its own executor.
 */
class DownloadController(
    context: Context,
    private val store: DownloadStore,
    private val runtime: () -> GeckoRuntime,
) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val manager = appContext.getSystemService(NotificationManager::class.java)
    private val executor = ThreadPoolExecutor(
        MAX_PARALLEL_DOWNLOADS,
        MAX_PARALLEL_DOWNLOADS,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_DOWNLOADS),
    )
    private val nextNotificationId = AtomicInteger(NOTIFICATION_ID_BASE)
    private val activeLock = Any()
    private val activeDownloads = HashMap<Long, ActiveDownload>()
    private val pendingResumes = ArrayList<Long>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundDownloadId = -1L

    @Volatile
    private var webExecutor: GeckoWebExecutor? = null

    init {
        createChannel()
        reconcilePartials()
        pendingResumes.addAll(store.consumeInterruptedIds())
    }

    fun enqueue(info: DownloadInfo, isPrivate: Boolean, body: InputStream) {
        val id = store.newId()
        if (!isPrivate) {
            store.add(
                DownloadEntry(
                    name = info.fileName,
                    uri = "",
                    size = info.size ?: 0L,
                    mimeType = info.mimeType,
                    downloadedAt = System.currentTimeMillis(),
                    id = id,
                    status = DownloadStatus.RUNNING,
                    downloaded = 0L,
                    url = info.url,
                    referrer = info.referrer,
                ),
            )
        }
        val active = ActiveDownload(body)
        synchronized(activeLock) {
            activeDownloads[id] = active
            syncWakeLockLocked()
        }
        try {
            executor.execute { performDownload(id, info, isPrivate, body, active) }
        } catch (_: RejectedExecutionException) {
            synchronized(activeLock) {
                if (activeDownloads[id] === active) activeDownloads.remove(id)
                syncWakeLockLocked()
            }
            runCatching { body.close() }
            if (!isPrivate) {
                store.fail(id)
            }
        }
    }

    fun pause(id: Long) {
        val active = synchronized(activeLock) { activeDownloads[id] }
        if (active != null && !active.finishing) {
            active.paused = true
            active.abort()
        }
        store.pause(id)
    }

    fun resume(id: Long) {
        val entry = store.find(id) ?: return
        if (!entry.canResume) {
            return
        }
        executorForResume()
        val active = ActiveDownload()
        val previous = synchronized(activeLock) {
            val existing = activeDownloads[id]
            if (existing != null && !existing.paused) {
                return
            }
            activeDownloads[id] = active
            syncWakeLockLocked()
            existing
        }
        previous?.abort()
        if (!store.markRunning(id)) {
            synchronized(activeLock) {
                if (activeDownloads[id] === active) activeDownloads.remove(id)
                syncWakeLockLocked()
            }
            return
        }
        val info = DownloadInfo(
            fileName = entry.name,
            mimeType = entry.mimeType,
            size = entry.size.takeIf { it > 0L },
            url = entry.url,
            referrer = entry.referrer,
        )
        try {
            executor.execute { performDownload(id, info, false, null, active) }
        } catch (_: Exception) {
            synchronized(activeLock) {
                if (activeDownloads[id] === active) activeDownloads.remove(id)
                syncWakeLockLocked()
            }
            store.fail(id)
        }
    }

    fun delete(entry: DownloadEntry) {
        val active = synchronized(activeLock) { activeDownloads[entry.id] }
        if (active != null) {
            active.deleted = true
            active.abort()
        }
        partialFile(entry.id).delete()
        val removed = store.remove(entry) ?: entry
        deletePublished(removed.uri)
    }

    fun clearDownloads() {
        for (entry in store.all()) {
            delete(entry)
        }
    }

    private fun performDownload(
        id: Long,
        info: DownloadInfo,
        isPrivate: Boolean,
        body: InputStream?,
        active: ActiveDownload,
    ) {
        val notificationId = nextNotificationId.incrementAndGet()
        val part = partialFile(id)
        try {
            checkActive(active)
            val resumeSource = if (body == null) openResumeSource(part, info) else null
            val input = body ?: resumeSource!!.stream
            active.attach(input)
            val append = resumeSource?.append ?: false
            val expectedSize = resumeSource?.totalSize ?: info.size
            val startBytes = if (append && part.isFile) part.length() else 0L
            notifyProgress(notificationId, id, info.fileName, startBytes, expectedSize)
            val written = writeBody(
                id = id,
                part = part,
                input = input,
                append = append,
                notificationId = notificationId,
                info = info,
                expectedSize = expectedSize,
                isPrivate = isPrivate,
                active = active,
            )
            active.finishing = true
            checkActive(active)
            val published = publish(part, info, active)
            if (!isPrivate) {
                val updated = store.complete(id, published.name, published.uri.toString(), written)
                if (!updated) {
                    deletePublished(published.uri.toString())
                    part.delete()
                    manager?.cancel(notificationId)
                    return
                }
            }
            part.delete()
            if (active.deleted) {
                manager?.cancel(notificationId)
            } else {
                notifyComplete(notificationId, published.name, published.uri, info.mimeType)
            }
        } catch (_: Exception) {
            if (active.deleted) {
                part.delete()
                manager?.cancel(notificationId)
            } else if (active.paused) {
                if (!isPrivate && isCurrent(id, active)) {
                    store.pause(id)
                }
                manager?.cancel(notificationId)
            } else {
                if (isPrivate) {
                    part.delete()
                }
                if (!isPrivate && isCurrent(id, active)) {
                    store.fail(id)
                }
                notifyFailed(notificationId, info.fileName)
            }
        } finally {
            runCatching { active.stream?.close() }
            synchronized(activeLock) {
                if (activeDownloads[id] === active) activeDownloads.remove(id)
                syncWakeLockLocked()
            }
        }
    }

    fun ensureRunning() {
        val pending = synchronized(activeLock) {
            val ids = pendingResumes.toList()
            pendingResumes.clear()
            ids
        }
        for (id in pending) {
            resume(id)
        }
        synchronized(activeLock) { syncWakeLockLocked() }
    }

    /** Main thread only: the GeckoRuntime may only be initialized there. */
    private fun executorForResume(): GeckoWebExecutor {
        webExecutor?.let { return it }
        return GeckoWebExecutor(runtime()).also { webExecutor = it }
    }

    private fun syncWakeLockLocked() {
        if (activeDownloads.isEmpty()) {
            runCatching { wakeLock?.release() }
            wakeLock = null
            if (foregroundDownloadId != -1L) {
                foregroundDownloadId = -1L
                DownloadService.stop(appContext)
            }
            return
        }
        if (wakeLock != null) {
            return
        }
        wakeLock = appContext.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "oxide:downloads")
            ?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
    }

    private fun checkActive(active: ActiveDownload) {
        if (active.paused || active.deleted) {
            throw IOException("Download cancelled")
        }
    }

    private fun isCurrent(id: Long, active: ActiveDownload): Boolean =
        synchronized(activeLock) { activeDownloads[id] === active }

    private fun writeBody(
        id: Long,
        part: File,
        input: InputStream,
        append: Boolean,
        notificationId: Int,
        info: DownloadInfo,
        expectedSize: Long?,
        isPrivate: Boolean,
        active: ActiveDownload,
    ): Long {
        checkActive(active)
        var written = if (append && part.isFile) part.length() else 0L
        val output = FileOutputStream(part, append)
        output.use { out ->
            input.use { stream ->
                val buffer = ByteArray(BUFFER_SIZE)
                var lastProgress = 0L
                while (true) {
                    checkActive(active)
                    val count = stream.read(buffer)
                    if (count < 0) {
                        break
                    }
                    checkActive(active)
                    out.write(buffer, 0, count)
                    written += count
                    if (!isPrivate) {
                        store.updateProgress(id, written)
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProgress >= PROGRESS_INTERVAL_MS) {
                        lastProgress = now
                        notifyProgress(notificationId, id, info.fileName, written, expectedSize)
                    }
                }
            }
        }
        return written
    }

    private fun publish(part: File, info: DownloadInfo, active: ActiveDownload): Published {
        val target = createTarget(info)
        try {
            val output = resolver.openOutputStream(target.uri, "w")
                ?: throw IOException("No output stream")
            output.use { out ->
                part.inputStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        if (active.deleted) {
                            throw IOException("Download cancelled")
                        }
                        val count = input.read(buffer)
                        if (count < 0) {
                            break
                        }
                        out.write(buffer, 0, count)
                    }
                }
            }
            val name = finishTarget(target) ?: info.fileName
            return Published(name, target.uri)
        } catch (e: Exception) {
            deleteTarget(target)
            throw e
        }
    }

    private class ActiveDownload(initialStream: InputStream? = null) {
        @Volatile
        var paused = false

        @Volatile
        var deleted = false

        @Volatile
        var finishing = false

        @Volatile
        var stream: InputStream? = initialStream

        fun attach(input: InputStream) {
            stream = input
            if (paused || deleted) {
                runCatching { input.close() }
            }
        }

        fun abort() {
            runCatching { stream?.close() }
        }
    }

    private class ResumeSource(
        val stream: InputStream,
        val append: Boolean,
        val totalSize: Long?,
    )

    private class Published(val name: String, val uri: Uri)

    private fun openResumeSource(part: File, info: DownloadInfo): ResumeSource {
        val url = info.url
        if (!isResumableUrl(url)) {
            throw IOException("Download cannot be resumed")
        }
        val existing = if (part.isFile) part.length() else 0L
        var response = fetch(url, existing.takeIf { it > 0L }, info.referrer)
        if (response.statusCode == HTTP_RANGE_NOT_SATISFIABLE && existing > 0L) {
            closeResponse(response)
            if (info.size != null && existing >= info.size) {
                return ResumeSource(
                    ByteArrayInputStream(ByteArray(0)),
                    append = true,
                    totalSize = info.size,
                )
            }
            response = fetch(url, null, info.referrer)
        }
        val body = response.body
        if (body == null) {
            closeResponse(response)
            throw IOException("Download response has no body")
        }
        return when (response.statusCode) {
            HTTP_OK -> ResumeSource(
                body,
                append = false,
                totalSize = response.headers["content-length"]?.trim()?.toLongOrNull()
                    ?: info.size,
            )
            HTTP_PARTIAL -> ResumeSource(
                body,
                append = existing > 0L,
                totalSize = parseContentRangeTotal(response.headers["content-range"]) ?: info.size,
            )
            else -> {
                runCatching { body.close() }
                throw IOException("HTTP ${response.statusCode}")
            }
        }
    }

    /** Sends the range request through Gecko so cookies and referrer match the page. */
    private fun fetch(url: String, existing: Long?, referrer: String?): WebResponse {
        val request = WebRequest.Builder(url)
            .method("GET")
            .header("Accept-Encoding", "identity")
            .apply {
                if (existing != null && existing > 0L) {
                    header("Range", "bytes=$existing-")
                }
                if (!referrer.isNullOrEmpty()) {
                    referrer(referrer)
                }
            }
            .build()
        val executor = webExecutor ?: throw IOException("Download cannot be resumed")
        val result = executor.fetch(request, GeckoWebExecutor.FETCH_FLAGS_NONE)
        return try {
            result.poll(FETCH_TIMEOUT_MS) ?: throw IOException("Download request failed")
        } catch (e: Throwable) {
            result.cancel()
            if (e is IOException) throw e
            throw IOException(e.message ?: "Download request failed", e)
        }
    }

    private fun closeResponse(response: WebResponse) {
        runCatching { response.body?.close() }
    }

    private fun parseContentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    private fun partialDir(): File =
        File(appContext.filesDir, PARTIAL_DIR).apply {
            if (!isDirectory) {
                mkdirs()
            }
        }

    private fun partialFile(id: Long): File =
        File(partialDir(), "$id$PARTIAL_SUFFIX")

    private fun reconcilePartials() {
        val entries = store.all()
        val ids = entries.mapTo(HashSet()) { it.id }
        val dir = partialDir()
        dir.listFiles()?.forEach { file ->
            if (!file.name.endsWith(PARTIAL_SUFFIX)) {
                return@forEach
            }
            val fileId = file.name.removeSuffix(PARTIAL_SUFFIX).toLongOrNull()
            if (fileId == null || fileId !in ids) {
                file.delete()
            }
        }
        for (entry in entries) {
            if (entry.status == DownloadStatus.COMPLETED) {
                continue
            }
            val part = partialFile(entry.id)
            if (part.isFile && part.length() != entry.downloaded) {
                store.restoreProgress(entry.id, part.length())
            }
        }
    }

    private fun createTarget(info: DownloadInfo): MediaTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, info.fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create download")
            return MediaTarget(uri, pending = true)
        }

        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Could not create Downloads directory")
        }
        val file = uniqueFile(dir, info.fileName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType)
            put(MediaStore.MediaColumns.DATA, file.absolutePath)
        }
        val uri = resolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: throw IOException("Could not create download")
        return MediaTarget(uri, pending = false)
    }

    private fun finishTarget(target: MediaTarget): String? {
        if (target.pending) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            if (resolver.update(target.uri, values, null, null) != 1) {
                throw IOException("Could not publish download")
            }
        }
        return queryDisplayName(target.uri)
    }

    private fun deleteTarget(target: MediaTarget) {
        runCatching { resolver.delete(target.uri, null, null) }
    }

    private fun deletePublished(uri: String) {
        if (uri.isNotEmpty()) {
            runCatching { resolver.delete(Uri.parse(uri), null, null) }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun uniqueFile(dir: File, fileName: String): File {
        var file = File(dir, fileName)
        if (!file.exists()) {
            return file
        }
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val extension = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (file.exists()) {
            file = File(dir, "$base ($index)$extension")
            index++
        }
        return file
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || manager == null) {
            return
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            appContext.getString(R.string.download_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appContext.getString(R.string.download_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun notifyProgress(
        notificationId: Int,
        downloadId: Long,
        name: String,
        written: Long,
        expected: Long?,
    ) {
        val known = expected != null && expected > 0
        val percent = if (known) {
            ((written * 100) / expected).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val downloaded = Formatter.formatShortFileSize(appContext, written)
        val text = if (known) {
            appContext.getString(
                R.string.download_notification_size,
                downloaded,
                Formatter.formatShortFileSize(appContext, expected),
            )
        } else {
            downloaded
        }
        val builder = baseBuilder(name)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent, !known)
            .setContentIntent(downloadsIntent(notificationId))
            .addAction(
                0,
                appContext.getString(R.string.download_notification_pause),
                actionIntent(DownloadActionReceiver.ACTION_PAUSE, downloadId, notificationId),
            )
            .addAction(
                0,
                appContext.getString(R.string.download_notification_cancel),
                actionIntent(DownloadActionReceiver.ACTION_CANCEL, downloadId, notificationId),
            )
        postNotification(notificationId, downloadId, builder.build())
    }

    /**
     * The service may hold only one notification in the foreground, so the first
     * running download lends it its progress notification and a later one takes
     * over once that download is no longer active.
     */
    private fun postNotification(
        notificationId: Int,
        downloadId: Long,
        notification: Notification,
    ) {
        synchronized(activeLock) {
            val current = foregroundDownloadId
            if (current == downloadId) {
                manager?.notify(notificationId, notification)
                return
            }
            if (current == -1L || current !in activeDownloads) {
                val promoted = if (current == -1L) {
                    DownloadService.show(appContext, notificationId, notification)
                } else {
                    DownloadService.promote(appContext, notificationId, notification)
                }
                if (promoted) {
                    foregroundDownloadId = downloadId
                    return
                }
                foregroundDownloadId = -1L
            }
            manager?.notify(notificationId, notification)
        }
    }

    private fun actionIntent(action: String, downloadId: Long, notificationId: Int): PendingIntent {
        val intent = Intent(appContext, DownloadActionReceiver::class.java)
            .setAction(action)
            .putExtra(DownloadActionReceiver.EXTRA_DOWNLOAD_ID, downloadId)
            .putExtra(DownloadActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        return PendingIntent.getBroadcast(
            appContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifyComplete(notificationId: Int, name: String, uri: Uri, mimeType: String) {
        val open = fileIntent(uri, name, mimeType, notificationId)
        val builder = baseBuilder(name)
            .setContentText(appContext.getString(R.string.download_complete))
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_download, appContext.getString(R.string.download_open), open)
        manager?.notify(notificationId, builder.build())
    }

    /** Tapping a finished download opens the file, as Chrome and Firefox do. */
    private fun fileIntent(uri: Uri, name: String, mimeType: String, requestCode: Int): PendingIntent {
        val intent = if (isApkDownload(name, mimeType)) {
            Intent(appContext, LibraryActivity::class.java)
                .putExtra(LibraryActivity.EXTRA_MODE, LibraryActivity.MODE_DOWNLOADS)
                .putExtra(LibraryActivity.EXTRA_INSTALL_URI, uri.toString())
        } else {
            downloadChooserIntent(
                uri,
                name,
                mimeType,
                appContext.getString(R.string.download_open_with),
            )
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifyFailed(notificationId: Int, name: String) {
        val builder = baseBuilder(name)
            .setContentText(appContext.getString(R.string.download_failed))
            .setOngoing(false)
            .setAutoCancel(true)
        manager?.notify(notificationId, builder.build())
    }

    private fun baseBuilder(name: String): NotificationCompat.Builder =
        NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(name)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setColor(ContextCompat.getColor(appContext, R.color.accent))

    private fun downloadsIntent(notificationId: Int): PendingIntent {
        val intent = Intent(appContext, LibraryActivity::class.java)
            .putExtra(LibraryActivity.EXTRA_MODE, LibraryActivity.MODE_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            appContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private class MediaTarget(val uri: Uri, val pending: Boolean)

    private companion object {
        const val CHANNEL_ID = "oxide_downloads"
        const val NOTIFICATION_ID_BASE = 2000
        const val MAX_PARALLEL_DOWNLOADS = 3
        const val MAX_QUEUED_DOWNLOADS = 10
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_INTERVAL_MS = 350L
        const val FETCH_TIMEOUT_MS = 30_000L
        const val HTTP_OK = 200
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val PARTIAL_DIR = "downloads"
        const val PARTIAL_SUFFIX = ".part"
        const val WAKE_LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
    }
}
