package com.oxide.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads a site's favicon through Gecko's network stack, so the request follows
 * the runtime's network settings instead of going around them with a plain
 * socket.
 *
 * GeckoView does not expose the page's declared icon to apps, so this asks
 * Gecko for /favicon.ico (then /favicon.png). Requests are made with
 * [GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS] so no cookies or other user data are
 * sent; private tabs additionally use [GeckoWebExecutor.FETCH_FLAGS_PRIVATE] so
 * the private browsing session's jars and cache are used. Icons are cached in
 * memory only, under a key that includes the privacy mode, and nothing is ever
 * written to disk.
 */
object FaviconLoader {

    private const val MAX_ICON_BYTES = 256 * 1024
    private const val ICON_SIZE = 64
    private const val TIMEOUT_MS = 3000L

    private val cache = object : LruCache<String, Bitmap>(64 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val workers = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var webExecutor: GeckoWebExecutor? = null

    /** Must be called once the shared [GeckoRuntime] exists. */
    fun init(runtime: GeckoRuntime) {
        if (webExecutor == null) {
            synchronized(this) {
                if (webExecutor == null) {
                    webExecutor = GeckoWebExecutor(runtime)
                }
            }
        }
    }

    fun load(imageView: ImageView, url: String, isPrivate: Boolean, fallbackRes: Int) {
        val origin = originOf(url)
        val tag = if (origin.isEmpty()) "" else cacheKey(origin, isPrivate)
        imageView.tag = tag
        if (origin.isEmpty()) {
            imageView.setImageResource(fallbackRes)
            return
        }
        val cached = cache.get(tag)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageResource(fallbackRes)
        val executor = webExecutor ?: return
        workers.execute {
            val bitmap = fetch(executor, origin, isPrivate) ?: return@execute
            cache.put(tag, bitmap)
            mainHandler.post {
                if (imageView.tag == tag) {
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun cacheKey(origin: String, isPrivate: Boolean): String =
        (if (isPrivate) "private:" else "normal:") + origin

    private fun originOf(url: String): String {
        if (url.isEmpty()) {
            return ""
        }
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) {
                ""
            } else {
                val port = if (uri.port != -1) ":${uri.port}" else ""
                "$scheme://$host$port"
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun fetch(executor: GeckoWebExecutor, origin: String, isPrivate: Boolean): Bitmap? {
        val flags = GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS or
            if (isPrivate) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE
        val candidates = listOf("$origin/favicon.ico", "$origin/favicon.png")
        for (candidate in candidates) {
            val bitmap = fetchBitmap(executor, candidate, flags)
            if (bitmap != null) {
                return scaleDown(bitmap)
            }
        }
        return null
    }

    private fun fetchBitmap(executor: GeckoWebExecutor, url: String, flags: Int): Bitmap? {
        val request = WebRequest.Builder(url)
            .header("Accept", "image/*")
            .build()
        val result = try {
            executor.fetch(request, flags)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val response = try {
            // poll() is the documented way to wait for a GeckoResult on a
            // worker thread that has no Looper.
            result.poll(TIMEOUT_MS)
        } catch (_: Exception) {
            result.cancel()
            return null
        } ?: return null

        if (response.statusCode != 200) {
            return null
        }
        response.setReadTimeoutMillis(TIMEOUT_MS)
        val body = response.body ?: return null
        val bytes = try {
            readLimited(body, MAX_ICON_BYTES)
        } catch (_: Exception) {
            null
        } finally {
            try {
                body.close()
            } catch (_: Exception) {
            }
        } ?: return null
        return decode(bytes)
    }

    private fun readLimited(stream: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) {
                break
            }
            total += read
            if (total > limit) {
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Decodes only as much of the image as the tab tray needs, so a large or
     * hostile response cannot allocate a full-size bitmap.
     */
    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }
        var sampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= ICON_SIZE) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= ICON_SIZE) {
            return bitmap
        }
        val scale = ICON_SIZE.toFloat() / maxSide
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }
}
