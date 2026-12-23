package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailStoreTest {

    @Test
    fun tallCaptureShrinksToMaxHeight() {
        assertEquals(130 to 288, ThumbnailStore.scaledSize(1080, 2400, maxWidth = 384, maxHeight = 288))
    }

    @Test
    fun wideCaptureShrinksToMaxWidth() {
        assertEquals(384 to 216, ThumbnailStore.scaledSize(1920, 1080, maxWidth = 384, maxHeight = 288))
    }

    @Test
    fun smallImageIsNotUpscaled() {
        assertEquals(100 to 50, ThumbnailStore.scaledSize(100, 50, maxWidth = 384, maxHeight = 288))
    }

    @Test
    fun invalidSizeIsZero() {
        assertEquals(0 to 0, ThumbnailStore.scaledSize(0, 100))
        assertEquals(0 to 0, ThumbnailStore.scaledSize(100, -1))
    }
}
