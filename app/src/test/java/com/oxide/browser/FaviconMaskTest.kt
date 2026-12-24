package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaviconMaskTest {

    @Test
    fun transparentSingleColorLogoKeepsAlphaSilhouette() {
        val transparent = 0x00000000
        val red = 0xFFFF0000.toInt()
        val pixels = intArrayOf(
            transparent, transparent, transparent,
            transparent, red, transparent,
            transparent, transparent, transparent,
        )
        val mask = monochromeMaskPixels(pixels, 3, 3)!!
        assertEquals(0, alphaOfPixel(mask[0]))
        assertEquals(255, alphaOfPixel(mask[4]))
        assertEquals(0x00FFFFFF, mask[4] and 0x00FFFFFF)
    }

    @Test
    fun solidBackgroundIsRemovedToRevealGlyph() {
        val red = 0xFFFF0000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val pixels = IntArray(9) { red }
        pixels[4] = white
        val mask = monochromeMaskPixels(pixels, 3, 3)!!
        assertEquals(0, alphaOfPixel(mask[0]))
        assertTrue(alphaOfPixel(mask[4]) > 200)
        assertEquals(0x00FFFFFF, mask[4] and 0x00FFFFFF)
    }

    @Test
    fun fullyTransparentInputReturnsNull() {
        assertNull(monochromeMaskPixels(IntArray(4), 2, 2))
    }


    @Test
    fun transparentMulticolorLogoKeepsEveryOpaquePixel() {
        val transparent = 0x00000000
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val pixels = intArrayOf(
            transparent, transparent, transparent,
            transparent, red, transparent,
            transparent, blue, transparent,
        )
        val mask = monochromeMaskPixels(pixels, 3, 3)!!
        assertEquals(0, alphaOfPixel(mask[0]))
        assertEquals(255, alphaOfPixel(mask[4]))
        assertEquals(255, alphaOfPixel(mask[7]))
        assertEquals(0x00FFFFFF, mask[4] and 0x00FFFFFF)
        assertEquals(0x00FFFFFF, mask[7] and 0x00FFFFFF)
    }

    @Test
    fun roundedSolidIconRemovesBackgroundColor() {
        val transparent = 0x00000000
        val red = 0xFFFF0000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val pixels = intArrayOf(
            transparent, red, red, red, transparent,
            red, red, red, red, red,
            red, red, white, red, red,
            red, red, red, red, red,
            transparent, red, red, red, transparent,
        )
        val mask = monochromeMaskPixels(pixels, 5, 5)!!
        assertEquals(0, alphaOfPixel(mask[0]))
        assertEquals(0, alphaOfPixel(mask[1]))
        assertEquals(255, alphaOfPixel(mask[12]))
    }

    @Test
    fun icoDibReads32BitPixelsAndKeepsAlpha() {
        val dib = ByteArray(48)
        putInt(dib, 0, 40)
        putInt(dib, 4, 1)
        putInt(dib, 8, 2)
        putShort(dib, 12, 1)
        putShort(dib, 14, 32)
        putInt(dib, 16, 0)
        dib[40] = 0x33
        dib[41] = 0x22
        dib[42] = 0x11
        dib[43] = 0xFF.toByte()
        dib[44] = 0x80.toByte()
        val decoded = decodeIcoDib(dib)!!
        assertEquals(1, decoded.width)
        assertEquals(1, decoded.height)
        assertEquals(0xFF112233.toInt(), decoded.pixels[0])
    }

    @Test
    fun icoDibUsesAndMaskWhenAlphaBytesAreZero() {
        val dib = ByteArray(48)
        putInt(dib, 0, 40)
        putInt(dib, 4, 1)
        putInt(dib, 8, 2)
        putShort(dib, 12, 1)
        putShort(dib, 14, 32)
        putInt(dib, 16, 0)
        dib[40] = 0x33
        dib[41] = 0x22
        dib[42] = 0x11
        dib[44] = 0x80.toByte()
        val decoded = decodeIcoDib(dib)!!
        assertEquals(0, alphaOfPixel(decoded.pixels[0]))
    }

    @Test
    fun discoversRelativeAndSvgIconLinks() {
        val html = """
            <link rel="icon" type="image/svg+xml" href="/icon.svg">
            <link rel="shortcut icon" href="/assets/logo.png">
            <link rel="apple-touch-icon" href="https://cdn.example.com/touch.png">
        """.trimIndent()
        assertEquals(
            listOf(
                "https://example.com/assets/logo.png",
                "https://cdn.example.com/touch.png",
            ),
            discoverIconUrls(html, "https://example.com/"),
        )
    }

    private fun putInt(data: ByteArray, offset: Int, value: Int) {
        data[offset] = value.toByte()
        data[offset + 1] = (value ushr 8).toByte()
        data[offset + 2] = (value ushr 16).toByte()
        data[offset + 3] = (value ushr 24).toByte()
    }

    private fun putShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = value.toByte()
        data[offset + 1] = (value ushr 8).toByte()
    }

    private fun alphaOfPixel(pixel: Int): Int = (pixel ushr 24) and 0xFF
}
