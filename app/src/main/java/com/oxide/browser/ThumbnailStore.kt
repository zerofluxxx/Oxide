package com.oxide.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Stores small page thumbnails for the tab tray. Normal tabs keep their
 * thumbnail in cacheDir as a small JPEG; the caller keeps private thumbnails
 * only in memory on the tab itself.
 */
object ThumbnailStore {

    const val MAX_WIDTH = 384
    const val MAX_HEIGHT = 288
    private const val JPEG_QUALITY = 80
    private const val FILE_PREFIX = "tab_thumb_"
    private const val FILE_SUFFIX = ".jpg"

    /** Size of the scaled thumbnail, preserving aspect ratio and never upscaling. */
    fun scaledSize(
        width: Int,
        height: Int,
        maxWidth: Int = MAX_WIDTH,
        maxHeight: Int = MAX_HEIGHT,
    ): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxWidth <= 0 || maxHeight <= 0) {
            return 0 to 0
        }
        val scale = minOf(maxWidth.toFloat() / width, maxHeight.toFloat() / height, 1f)
        val scaledWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val scaledHeight = (height * scale).roundToInt().coerceAtLeast(1)
        return scaledWidth to scaledHeight
    }

    /**
     * Shrinks a page capture to thumbnail size, preserving the full page aspect
     * so the same bitmap works in the tray card and as a page transition.
     */
    fun prepare(bitmap: Bitmap): Bitmap {
        val (targetWidth, targetHeight) = scaledSize(bitmap.width, bitmap.height)
        if (targetWidth <= 0 || targetHeight <= 0) {
            return bitmap
        }
        if (targetWidth == bitmap.width && targetHeight == bitmap.height) {
            return bitmap
        }
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    fun fileFor(cacheDir: File, tabId: Long): File =
        File(cacheDir, "$FILE_PREFIX$tabId$FILE_SUFFIX")

    fun save(file: File, bitmap: Bitmap) {
        try {
            val parent = file.parentFile ?: return
            if (!parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File(parent, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    tmp.delete()
                    return
                }
            }
            if (file.exists()) {
                file.delete()
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: IOException) {
            // Thumbnails are best-effort; a failed write just leaves no image.
        } catch (_: SecurityException) {
        }
    }

    fun load(file: File): Bitmap? {
        if (!file.isFile) {
            return null
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
                bounds.outWidth > MAX_WIDTH * 8 || bounds.outHeight > MAX_HEIGHT * 8
            ) {
                return null
            }
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= MAX_WIDTH ||
                bounds.outHeight / (sampleSize * 2) >= MAX_HEIGHT
            ) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun delete(file: File) {
        try {
            if (file.exists()) {
                file.delete()
            }
        } catch (_: SecurityException) {
        }
    }

    /** Removes every cached tab thumbnail, e.g. when saved tabs are dropped. */
    fun deleteAll(cacheDir: File) {
        try {
            val files = cacheDir.listFiles() ?: return
            for (file in files) {
                if (file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)) {
                    file.delete()
                }
            }
        } catch (_: SecurityException) {
        }
    }
}
