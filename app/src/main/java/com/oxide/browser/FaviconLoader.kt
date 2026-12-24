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
import java.lang.ref.WeakReference
import java.net.URI
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads a site's favicon through Gecko's network stack, so the request follows
 * the runtime's network settings instead of going around them with a plain
 * socket.
 *
 * GeckoView does not expose the page's declared icon to apps, so this asks
 * Gecko for /favicon.ico (then /favicon.png and /apple-touch-icon.png), and
 * falls back to the icon links declared by the site's homepage. ICO files are
 * decoded directly because Android's BitmapFactory does not handle them.
 * Requests are made with [GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS] so no cookies
 * or other user data are sent; private tabs additionally use
 * [GeckoWebExecutor.FETCH_FLAGS_PRIVATE] so the private browsing session's jars
 * and cache are used. Icons are cached in memory only, under a key that
 * includes the privacy mode, and nothing is ever written to disk.
 */
object FaviconLoader {

    private const val MAX_ICON_BYTES = 512 * 1024
    private const val MAX_HTML_BYTES = 128 * 1024
    private const val ICON_SIZE = 64
    private const val TIMEOUT_MS = 3000L

    private val cache = object : LruCache<String, Bitmap>(64 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val workers = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class PendingLoad(
        val imageView: WeakReference<ImageView>,
        val url: String,
        val isPrivate: Boolean,
        val fallbackRes: Int,
        val monochrome: Boolean,
    )

    private val pendingLoads = ArrayList<PendingLoad>()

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
        val retry = synchronized(pendingLoads) {
            if (pendingLoads.isEmpty()) {
                return
            }
            ArrayList(pendingLoads).also { pendingLoads.clear() }
        }
        for (pending in retry) {
            pending.imageView.get()?.let {
                load(it, pending.url, pending.isPrivate, pending.fallbackRes, pending.monochrome)
            }
        }
    }

    fun load(
        imageView: ImageView,
        url: String,
        isPrivate: Boolean,
        fallbackRes: Int,
        monochrome: Boolean = false,
    ) {
        val origin = originOf(url)
        val tag = if (origin.isEmpty()) "" else cacheKey(origin, isPrivate, monochrome)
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
        val executor = webExecutor
        if (executor == null) {
            synchronized(pendingLoads) {
                pendingLoads.removeAll {
                    val view = it.imageView.get()
                    view == null || view === imageView
                }
                pendingLoads.add(
                    PendingLoad(WeakReference(imageView), url, isPrivate, fallbackRes, monochrome),
                )
            }
            return
        }
        workers.execute {
            val fetched = fetch(executor, origin, isPrivate) ?: return@execute
            val bitmap = if (monochrome) monochromeMask(fetched) ?: fetched else fetched
            cache.put(tag, bitmap)
            mainHandler.post {
                if (imageView.tag == tag) {
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun cacheKey(origin: String, isPrivate: Boolean, monochrome: Boolean): String {
        val privacy = if (isPrivate) "private:" else "normal:"
        val mode = if (monochrome) "mono:" else "color:"
        return privacy + mode + origin
    }

    private fun monochromeMask(source: Bitmap): Bitmap? {
        if (source.width <= 0 || source.height <= 0) {
            return null
        }
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val masked = monochromeMaskPixels(pixels, source.width, source.height) ?: return null
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        result.setPixels(masked, 0, source.width, 0, 0, source.width, source.height)
        return result
    }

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
        val candidates = listOf(
            "$origin/favicon.ico",
            "$origin/favicon.png",
            "$origin/apple-touch-icon.png",
        )
        for (candidate in candidates) {
            val bytes = fetchBytes(executor, candidate, flags, MAX_ICON_BYTES, truncate = false) ?: continue
            val bitmap = decodeIcon(bytes) ?: continue
            return scaleDown(bitmap)
        }

        val htmlBytes = fetchBytes(executor, "$origin/", flags, MAX_HTML_BYTES, truncate = true) ?: return null
        val html = String(htmlBytes, Charsets.UTF_8)
        for (iconUrl in discoverIconUrls(html, "$origin/")) {
            val bytes = fetchBytes(executor, iconUrl, flags, MAX_ICON_BYTES, truncate = false) ?: continue
            val bitmap = decodeIcon(bytes) ?: continue
            return scaleDown(bitmap)
        }
        return null
    }

    private fun fetchBytes(
        executor: GeckoWebExecutor,
        url: String,
        flags: Int,
        maxBytes: Int,
        truncate: Boolean,
    ): ByteArray? {
        val request = WebRequest.Builder(url)
            .header("Accept", if (truncate) "text/html,application/xhtml+xml" else "image/*,*/*;q=0.8")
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
            readLimited(body, maxBytes, truncate)
        } catch (_: Exception) {
            null
        } finally {
            try {
                body.close()
            } catch (_: Exception) {
            }
        }
        return bytes?.takeIf { it.isNotEmpty() }
    }

    private fun readLimited(stream: InputStream, limit: Int, truncate: Boolean): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) {
                break
            }
            val remaining = limit - total
            if (remaining <= 0) {
                if (truncate) {
                    break
                }
                return null
            }
            val toWrite = minOf(read, remaining)
            out.write(buffer, 0, toWrite)
            total += read
            if (total > limit && !truncate) {
                return null
            }
            if (total >= limit && truncate) {
                break
            }
        }
        return out.toByteArray()
    }

    private fun decodeIcon(bytes: ByteArray): Bitmap? =
        decodeIco(bytes) ?: decodeBitmap(bytes)

    private fun decodeIco(bytes: ByteArray): Bitmap? {
        if (bytes.size < 6 || readU16(bytes, 0) != 0 || readU16(bytes, 2) != 1) {
            return null
        }
        val count = readU16(bytes, 4)
        if (count !in 1..64) {
            return null
        }
        var bestOffset = -1
        var bestSize = 0
        var bestArea = 0
        var bestBits = 0
        for (i in 0 until count) {
            val entry = 6 + i * 16
            if (entry + 16 > bytes.size) {
                break
            }
            val width = (bytes[entry].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val height = (bytes[entry + 1].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val bitCount = readU16(bytes, entry + 6)
            val size = readU32(bytes, entry + 8)
            val offset = readU32(bytes, entry + 12)
            if (size <= 0L || size > MAX_ICON_BYTES || offset < 0L ||
                offset + size > bytes.size.toLong()
            ) {
                continue
            }
            val area = width * height
            if (area > bestArea || (area == bestArea && bitCount > bestBits)) {
                bestOffset = offset.toInt()
                bestSize = size.toInt()
                bestArea = area
                bestBits = bitCount
            }
        }
        if (bestOffset < 0 || bestSize <= 0) {
            return null
        }
        val slice = bytes.copyOfRange(bestOffset, bestOffset + bestSize)
        if (isPng(slice)) {
            return decodeBitmap(slice)
        }
        val decoded = decodeIcoDib(slice) ?: return null
        return try {
            Bitmap.createBitmap(
                decoded.pixels,
                decoded.width,
                decoded.height,
                Bitmap.Config.ARGB_8888,
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Decodes only as much of the image as the tab tray needs, so a large or
     * hostile response cannot allocate a full-size bitmap.
     */
    private fun decodeBitmap(bytes: ByteArray): Bitmap? {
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

private const val MAX_DISCOVERED_ICONS = 6

private val LINK_TAG = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
private val REL_ATTR = Regex(
    "\\brel\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
    RegexOption.IGNORE_CASE,
)
private val HREF_ATTR = Regex(
    "\\bhref\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
    RegexOption.IGNORE_CASE,
)

internal fun discoverIconUrls(html: String, baseUrl: String): List<String> {
    val urls = ArrayList<String>()
    val seen = HashSet<String>()
    for (match in LINK_TAG.findAll(html)) {
        val tag = match.value
        if (tag.contains("image/svg", ignoreCase = true)) {
            continue
        }
        val rel = attrValue(REL_ATTR, tag)?.lowercase() ?: continue
        val isIcon = rel.split(Regex("\\s+")).any {
            it == "icon" || it == "apple-touch-icon" || it == "apple-touch-icon-precomposed"
        }
        if (!isIcon) {
            continue
        }
        val href = attrValue(HREF_ATTR, tag)
            ?.trim()
            ?.replace("&amp;", "&")
            ?.takeIf { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
            ?: continue
        if (href.substringBefore('?').substringBefore('#').endsWith(".svg", ignoreCase = true)) {
            continue
        }
        val resolved = try {
            URI(baseUrl).resolve(href.replace(" ", "%20")).toString()
        } catch (_: Exception) {
            continue
        }
        if (!resolved.startsWith("http://", ignoreCase = true) &&
            !resolved.startsWith("https://", ignoreCase = true)
        ) {
            continue
        }
        if (seen.add(resolved)) {
            urls.add(resolved)
            if (urls.size >= MAX_DISCOVERED_ICONS) {
                break
            }
        }
    }
    return urls
}

private fun attrValue(regex: Regex, tag: String): String? {
    val match = regex.find(tag) ?: return null
    return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
}

/** Raw pixels decoded from an ICO entry, before a Bitmap is allocated. */
internal data class DecodedIcon(val width: Int, val height: Int, val pixels: IntArray)

/**
 * Decodes the BMP/DIB payload of an ICO directory entry. Kept free of
 * android.graphics so the pixel format handling can be unit-tested.
 */
internal fun decodeIcoDib(data: ByteArray): DecodedIcon? {
    if (data.size < 40) {
        return null
    }
    val headerSizeLong = readU32(data, 0)
    if (headerSizeLong < 40 || headerSizeLong > data.size.toLong()) {
        return null
    }
    val headerSize = headerSizeLong.toInt()
    val width = readI32(data, 4)
    val rawHeight = readI32(data, 8)
    if (width <= 0 || width > 512 || rawHeight <= 0 || rawHeight > 1024 || rawHeight % 2 != 0) {
        return null
    }
    val height = rawHeight / 2
    val bitCount = readU16(data, 14)
    val compression = readU32(data, 16)
    if (bitCount != 1 && bitCount != 4 && bitCount != 8 &&
        bitCount != 16 && bitCount != 24 && bitCount != 32
    ) {
        return null
    }
    if (compression != 0L && compression != 3L) {
        return null
    }
    if (bitCount <= 8 && compression != 0L) {
        return null
    }
    if (bitCount == 24 && compression != 0L) {
        return null
    }

    var paletteCount = 0
    if (bitCount <= 8) {
        val colorsUsed = readU32(data, 32)
        val maxColors = (1 shl bitCount).toLong()
        paletteCount = if (colorsUsed >= 1L && colorsUsed <= maxColors) colorsUsed.toInt() else maxColors.toInt()
    }
    val paletteOffset = headerSize
    if (paletteOffset + paletteCount * 4 > data.size) {
        return null
    }

    var redMask = 0L
    var greenMask = 0L
    var blueMask = 0L
    var alphaMask = 0L
    if (compression == 3L) {
        val masksOffset = if (headerSize >= 52) 40 else headerSize
        if (masksOffset + 12 > data.size) {
            return null
        }
        redMask = readU32(data, masksOffset)
        greenMask = readU32(data, masksOffset + 4)
        blueMask = readU32(data, masksOffset + 8)
        if (headerSize >= 56 && masksOffset + 16 <= data.size) {
            alphaMask = readU32(data, masksOffset + 12)
        }
    }

    var pixelOffset = headerSize.toLong() + paletteCount.toLong() * 4L
    if (compression == 3L && headerSize == 40) {
        pixelOffset += 12L
    }
    if (pixelOffset > data.size.toLong()) {
        return null
    }
    val rowStride = ((width * bitCount + 31) / 32) * 4
    val xorBytes = rowStride * height
    if (xorBytes <= 0 || pixelOffset + xorBytes > data.size.toLong()) {
        return null
    }
    val pixelStart = pixelOffset.toInt()
    val maskOffset = pixelStart + xorBytes
    val maskStride = ((width + 31) / 32) * 4
    val maskBytes = maskStride * height
    val hasMask = maskOffset <= data.size && maskBytes <= data.size - maskOffset

    val palette = IntArray(paletteCount)
    for (i in 0 until paletteCount) {
        val p = paletteOffset + i * 4
        palette[i] = argb(255, data[p + 2].toInt(), data[p + 1].toInt(), data[p].toInt())
    }

    val pixels = IntArray(width * height)
    var hasAlpha = false
    for (y in 0 until height) {
        val srcRow = pixelStart + (height - 1 - y) * rowStride
        val dst = y * width
        for (x in 0 until width) {
            val color = when (bitCount) {
                32 -> {
                    val p = srcRow + x * 4
                    if (compression == 3L) {
                        val value = readU32(data, p)
                        val r = expandChannel(value, redMask)
                        val g = expandChannel(value, greenMask)
                        val b = expandChannel(value, blueMask)
                        val a = if (alphaMask != 0L) expandChannel(value, alphaMask) else 255
                        if (alphaMask != 0L && a != 0) {
                            hasAlpha = true
                        }
                        argb(a, r, g, b)
                    } else {
                        val b = data[p].toInt() and 0xFF
                        val g = data[p + 1].toInt() and 0xFF
                        val r = data[p + 2].toInt() and 0xFF
                        val a = data[p + 3].toInt() and 0xFF
                        if (a != 0) {
                            hasAlpha = true
                        }
                        argb(a, r, g, b)
                    }
                }
                24 -> {
                    val p = srcRow + x * 3
                    argb(
                        255,
                        data[p + 2].toInt(),
                        data[p + 1].toInt(),
                        data[p].toInt(),
                    )
                }
                16 -> {
                    val value = readU16(data, srcRow + x * 2).toLong()
                    if (compression == 3L) {
                        val r = expandChannel(value, redMask)
                        val g = expandChannel(value, greenMask)
                        val b = expandChannel(value, blueMask)
                        val a = if (alphaMask != 0L) expandChannel(value, alphaMask) else 255
                        argb(a, r, g, b)
                    } else {
                        val r = (value ushr 10) and 0x1F
                        val g = (value ushr 5) and 0x1F
                        val b = value and 0x1F
                        argb(
                            255,
                            (r.toInt() shl 3) or (r.toInt() shr 2),
                            (g.toInt() shl 3) or (g.toInt() shr 2),
                            (b.toInt() shl 3) or (b.toInt() shr 2),
                        )
                    }
                }
                8 -> palette[data[srcRow + x].toInt() and 0xFF]
                4 -> {
                    val byte = data[srcRow + x / 2].toInt() and 0xFF
                    val index = if (x % 2 == 0) byte ushr 4 else byte and 0x0F
                    palette[index]
                }
                else -> {
                    val byte = data[srcRow + x / 8].toInt() and 0xFF
                    palette[(byte ushr (7 - (x % 8))) and 1]
                }
            }
            pixels[dst + x] = color
        }
    }

    if (bitCount == 32) {
        if (!hasAlpha) {
            if (hasMask) {
                applyIcoMask(pixels, width, height, data, maskOffset, maskStride, setOpaque = true)
            } else {
                for (i in pixels.indices) {
                    pixels[i] = pixels[i] or (0xFF shl 24)
                }
            }
        }
    } else if (hasMask) {
        applyIcoMask(pixels, width, height, data, maskOffset, maskStride, setOpaque = false)
    }

    return DecodedIcon(width, height, pixels)
}

private fun applyIcoMask(
    pixels: IntArray,
    width: Int,
    height: Int,
    data: ByteArray,
    maskOffset: Int,
    maskStride: Int,
    setOpaque: Boolean,
) {
    for (y in 0 until height) {
        val row = maskOffset + (height - 1 - y) * maskStride
        for (x in 0 until width) {
            val byte = data[row + (x ushr 3)].toInt() and 0xFF
            val transparent = ((byte ushr (7 - (x and 7))) and 1) != 0
            val index = y * width + x
            if (transparent) {
                pixels[index] = pixels[index] and 0x00FFFFFF
            } else if (setOpaque) {
                pixels[index] = pixels[index] or (0xFF shl 24)
            }
        }
    }
}

private fun expandChannel(value: Long, mask: Long): Int {
    if (mask == 0L) {
        return 0
    }
    var shift = 0
    while (shift < 32 && ((mask ushr shift) and 1L) == 0L) {
        shift++
    }
    val bits = java.lang.Long.bitCount(mask)
    if (bits == 0) {
        return 0
    }
    val raw = (value and mask) ushr shift
    val maxValue = (1L shl bits) - 1L
    return ((raw * 255L + maxValue / 2L) / maxValue).toInt()
}

private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
    ((a and 0xFF) shl 24) or
        ((r and 0xFF) shl 16) or
        ((g and 0xFF) shl 8) or
        (b and 0xFF)

private fun isPng(data: ByteArray): Boolean =
    data.size >= 8 &&
        data[0] == 0x89.toByte() &&
        data[1] == 0x50.toByte() &&
        data[2] == 0x4E.toByte() &&
        data[3] == 0x47.toByte() &&
        data[4] == 0x0D.toByte() &&
        data[5] == 0x0A.toByte() &&
        data[6] == 0x1A.toByte() &&
        data[7] == 0x0A.toByte()

private fun readU16(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xFF) or
        ((data[offset + 1].toInt() and 0xFF) shl 8)

private fun readI32(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xFF) or
        ((data[offset + 1].toInt() and 0xFF) shl 8) or
        ((data[offset + 2].toInt() and 0xFF) shl 16) or
        ((data[offset + 3].toInt() and 0xFF) shl 24)

private fun readU32(data: ByteArray, offset: Int): Long =
    readI32(data, offset).toLong() and 0xFFFFFFFFL

private fun alphaOf(pixel: Int): Int = (pixel ushr 24) and 0xFF
private fun redOf(pixel: Int): Int = (pixel ushr 16) and 0xFF
private fun greenOf(pixel: Int): Int = (pixel ushr 8) and 0xFF
private fun blueOf(pixel: Int): Int = pixel and 0xFF
private fun colorBucket(pixel: Int): Int =
    ((redOf(pixel) shr 4) shl 8) or ((greenOf(pixel) shr 4) shl 4) or (blueOf(pixel) shr 4)

/**
 * Turns a favicon into a white-on-transparent mask so it can be tinted with
 * the app theme without losing the logo shape on solid-background icons.
 */
internal fun monochromeMaskPixels(pixels: IntArray, width: Int, height: Int): IntArray? {
    if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
        return null
    }
    val buckets = IntArray(4096)
    var opaqueCount = 0
    for (pixel in pixels) {
        if (alphaOf(pixel) > 128) {
            opaqueCount++
            buckets[colorBucket(pixel)]++
        }
    }
    if (opaqueCount == 0) {
        return null
    }
    var dominantBucket = 0
    for (i in buckets.indices) {
        if (buckets[i] > buckets[dominantBucket]) {
            dominantBucket = i
        }
    }

    var borderOpaque = 0
    var borderTotal = 0
    fun countBorder(pixel: Int) {
        borderTotal++
        if (alphaOf(pixel) > 128) {
            borderOpaque++
        }
    }
    for (x in 0 until width) {
        countBorder(pixels[x])
        if (height > 1) {
            countBorder(pixels[(height - 1) * width + x])
        }
    }
    for (y in 1 until height - 1) {
        countBorder(pixels[y * width])
        if (width > 1) {
            countBorder(pixels[y * width + width - 1])
        }
    }
    val corners = intArrayOf(
        pixels[0],
        pixels[width - 1],
        pixels[(height - 1) * width],
        pixels[height * width - 1],
    )
    val cornersOpaque = corners.count { alphaOf(it) > 128 } >= 2
    val solidBackground = cornersOpaque || borderOpaque * 100 / borderTotal >= 50

    val out = IntArray(pixels.size)
    if (!solidBackground) {
        for (i in pixels.indices) {
            val alpha = alphaOf(pixels[i])
            if (alpha > 0) {
                out[i] = (alpha shl 24) or 0x00FFFFFF
            }
        }
        return out
    }

    var baseR = 0
    var baseG = 0
    var baseB = 0
    var baseCount = 0
    for (pixel in pixels) {
        if (alphaOf(pixel) > 128 && colorBucket(pixel) == dominantBucket) {
            baseR += redOf(pixel)
            baseG += greenOf(pixel)
            baseB += blueOf(pixel)
            baseCount++
        }
    }
    if (baseCount == 0) {
        return null
    }
    val avgR = baseR / baseCount
    val avgG = baseG / baseCount
    val avgB = baseB / baseCount
    var visible = 0
    for (i in pixels.indices) {
        val pixel = pixels[i]
        val alpha = alphaOf(pixel)
        if (alpha == 0) {
            continue
        }
        val diff = maxOf(
            abs(redOf(pixel) - avgR),
            abs(greenOf(pixel) - avgG),
            abs(blueOf(pixel) - avgB),
        )
        if (diff <= 12) {
            continue
        }
        val maskAlpha = ((diff - 12) * 255 / 96).coerceAtMost(255)
        val finalAlpha = maskAlpha * alpha / 255
        if (finalAlpha == 0) {
            continue
        }
        out[i] = (finalAlpha shl 24) or 0x00FFFFFF
        if (finalAlpha > 32) {
            visible++
        }
    }
    if (visible == 0) {
        for (i in pixels.indices) {
            val alpha = alphaOf(pixels[i])
            if (alpha > 0) {
                out[i] = (alpha shl 24) or 0x00FFFFFF
            }
        }
    }
    return out
}
