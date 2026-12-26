package com.oxide.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionUpdateWorkerTest {

    @Test
    fun updateSucceedsOnlyWhenCallbackCompletesWithoutFailures() {
        assertTrue(extensionUpdateSucceeded(completed = true, failed = 0))
        assertFalse(extensionUpdateSucceeded(completed = true, failed = 1))
        assertFalse(extensionUpdateSucceeded(completed = false, failed = 0))
    }
}
