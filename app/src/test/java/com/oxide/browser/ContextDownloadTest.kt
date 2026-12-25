package com.oxide.browser

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextDownloadTest {

    @Test
    fun decodesBase64AndPercentEncodedDataUrls() {
        val png = decodeDataUrl("data:image/png;base64,iVBORw0KGgo=")
        assertNotNull(png)
        assertEquals("image/png", png!!.mimeType)
        assertArrayEquals(
            byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10),
            png.bytes,
        )

        val text = decodeDataUrl("data:text/plain;charset=utf-8,hello%20%E2%9C%93")
        assertNotNull(text)
        assertEquals("text/plain", text!!.mimeType)
        assertEquals("hello ✓", text.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun rejectsMalformedDataUrls() {
        assertNull(decodeDataUrl("https://example.com/a.png"))
        assertNull(decodeDataUrl("data:image/png;base64"))
        assertNull(decodeDataUrl("data:image/png;base64,***"))
    }

    @Test
    fun hidesSaveForBlobAndStreamingUrls() {
        assertTrue(isSavableContextUrl("https://example.com/photo.jpg"))
        assertTrue(isSavableContextUrl("http://example.com/file.mp4?x=1"))
        assertTrue(isSavableContextUrl("data:image/png;base64,AA=="))
        assertFalse(isSavableContextUrl("blob:https://example.com/abc"))
        assertFalse(isSavableContextUrl("mediastream:1234"))
        assertFalse(isSavableContextUrl("streaming:live"))
        assertFalse(isSavableContextUrl("https://example.com/live.m3u8?token=1"))
        assertFalse(isSavableContextUrl("https://example.com/manifest.mpd"))
        assertFalse(isSavableContextUrl("javascript:void(0)"))
        assertFalse(isSavableContextUrl(""))
        assertFalse(isSavableContextUrl(null))
    }
}
