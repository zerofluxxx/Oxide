package com.oxide.browser

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.math.min

data class DownloadFileBadge(val label: String, val color: Int)

private const val APK_COLOR = 0xFF2E9E5B.toInt()
private const val ZIP_COLOR = 0xFFFB8C00.toInt()
private const val RAR_COLOR = 0xFF8E24AA.toInt()
private const val ARCHIVE_COLOR = 0xFF00897B.toInt()
private const val PDF_COLOR = 0xFFE53935.toInt()
private const val IMAGE_COLOR = 0xFF1E88E5.toInt()
private const val VIDEO_COLOR = 0xFFD81B60.toInt()
private const val AUDIO_COLOR = 0xFFF57C00.toInt()
private const val DOCUMENT_COLOR = 0xFF546E7A.toInt()
private const val GENERIC_COLOR = 0xFF607D8B.toInt()

private val apkExtensions = setOf("apk", "apks", "xapk", "aab")
private val zipExtensions = setOf("zip", "jar", "xpi")
private val rarExtensions = setOf("rar")
private val archiveExtensions = setOf("7z", "tar", "gz", "tgz", "bz2", "xz", "zst")
private val pdfExtensions = setOf("pdf")
private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "ico")
private val videoExtensions = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v")
private val audioExtensions = setOf("mp3", "wav", "flac", "ogg", "m4a", "aac", "opus")
private val documentExtensions = setOf(
    "doc", "docx", "odt", "rtf", "txt", "md", "csv", "xls", "xlsx", "ppt", "pptx",
)

private val zipMimes = setOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/java-archive",
)
private val rarMimes = setOf(
    "application/vnd.rar",
    "application/x-rar",
    "application/x-rar-compressed",
)
private val archiveMimes = setOf(
    "application/x-7z-compressed",
    "application/x-tar",
    "application/gzip",
    "application/x-gzip",
    "application/x-bzip2",
    "application/x-xz",
    "application/zstd",
)

/** Picks a short label and badge color from the file name, falling back to the MIME type. */
fun downloadFileBadge(fileName: String, mimeType: String): DownloadFileBadge {
    val extension = fileName.substringAfterLast('.', "")
        .lowercase()
        .filter { it.isLetterOrDigit() }
        .take(4)
    val mime = mimeType.substringBefore(';').trim().lowercase()

    val color = when {
        extension in apkExtensions || mime == "application/vnd.android.package-archive" -> APK_COLOR
        extension in zipExtensions || mime in zipMimes -> ZIP_COLOR
        extension in rarExtensions || mime in rarMimes -> RAR_COLOR
        extension in archiveExtensions || mime in archiveMimes -> ARCHIVE_COLOR
        extension in pdfExtensions || mime == "application/pdf" -> PDF_COLOR
        extension in imageExtensions || mime.startsWith("image/") -> IMAGE_COLOR
        extension in videoExtensions || mime.startsWith("video/") -> VIDEO_COLOR
        extension in audioExtensions || mime.startsWith("audio/") -> AUDIO_COLOR
        extension in documentExtensions ||
            mime.startsWith("text/") ||
            mime.contains("word") ||
            mime.contains("excel") ||
            mime.contains("spreadsheet") ||
            mime.contains("powerpoint") ||
            mime.contains("presentation") ||
            mime == "application/rtf" -> DOCUMENT_COLOR
        else -> GENERIC_COLOR
    }
    val label = extension.takeIf { it.isNotEmpty() }?.uppercase()
        ?: when {
            mime == "application/vnd.android.package-archive" -> "APK"
            mime in zipMimes -> "ZIP"
            mime in rarMimes -> "RAR"
            mime == "application/pdf" -> "PDF"
            mime in archiveMimes -> "ARC"
            mime.startsWith("image/") -> "IMG"
            mime.startsWith("video/") -> "VID"
            mime.startsWith("audio/") -> "AUD"
            mime.startsWith("text/") -> "TXT"
            else -> "FILE"
        }
    return DownloadFileBadge(label, color)
}

object DownloadFileIcons {
    fun drawable(fileName: String, mimeType: String): Drawable =
        FileTypeBadgeDrawable(downloadFileBadge(fileName, mimeType))
}

private class FileTypeBadgeDrawable(private val badge: DownloadFileBadge) : Drawable() {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = badge.color }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private var alphaValue = 255
    private var colorFilterValue: ColorFilter? = null

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) {
            return
        }
        val radius = min(width, height) * 0.22f
        canvas.drawRoundRect(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat(),
            radius,
            radius,
            backgroundPaint,
        )
        textPaint.textSize = min(width, height) * when (badge.label.length) {
            1 -> 0.62f
            2 -> 0.48f
            3 -> 0.35f
            else -> 0.28f
        }
        val metrics = textPaint.fontMetrics
        val baseline = bounds.exactCenterY() - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(badge.label, bounds.exactCenterX(), baseline, textPaint)
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        backgroundPaint.alpha = alpha
        textPaint.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        colorFilterValue = colorFilter
        backgroundPaint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun getColorFilter(): ColorFilter? = colorFilterValue

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
