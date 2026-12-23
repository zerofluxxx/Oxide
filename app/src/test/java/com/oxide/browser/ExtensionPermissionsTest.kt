package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionPermissionsTest {

    @Test
    fun labelsKnownPermissionsAndOrigins() {
        val labels = ExtensionPermissions.labels(
            arrayOf("storage", "webRequest", "webRequestBlocking"),
            arrayOf("<all_urls>"),
        )
        assertEquals(
            listOf(
                ExtensionPermissions.Label.Text(R.string.extension_permission_storage),
                ExtensionPermissions.Label.Text(R.string.extension_permission_web_request),
                ExtensionPermissions.Label.Text(R.string.extension_permission_all_sites),
            ),
            labels,
        )
    }

    @Test
    fun labelsDedupeSharedPermissionLabels() {
        val labels = ExtensionPermissions.labels(
            arrayOf("webRequest", "webRequestBlocking"),
            emptyArray(),
        )
        assertEquals(
            listOf(ExtensionPermissions.Label.Text(R.string.extension_permission_web_request)),
            labels,
        )
    }

    @Test
    fun unknownPermissionsStayVisible() {
        assertEquals(
            listOf(ExtensionPermissions.Label.Raw("someFutureApi")),
            ExtensionPermissions.labels(arrayOf("someFutureApi"), emptyArray()),
        )
    }

    @Test
    fun nonePermissionsAreHidden() {
        assertTrue(ExtensionPermissions.labels(arrayOf("none"), arrayOf("none")).isEmpty())
        assertTrue(ExtensionPermissions.dataCollectionLabels(arrayOf("none")).isEmpty())
    }

    @Test
    fun hostOriginsAreShownVerbatim() {
        assertEquals(
            listOf(ExtensionPermissions.Label.Raw("https://example.com/*")),
            ExtensionPermissions.labels(emptyArray(), arrayOf("https://example.com/*")),
        )
    }

    @Test
    fun technicalDataIsSeparateFromCollectedCategories() {
        val data = arrayOf("technicalAndInteraction", "websiteContent")
        assertTrue(ExtensionPermissions.requestsTechnicalData(data))
        assertEquals(
            listOf(ExtensionPermissions.Label.Text(R.string.extension_data_website_content)),
            ExtensionPermissions.dataCollectionLabels(data),
        )
    }

    @Test
    fun privateBrowsingDefaultsOff() {
        assertFalse(ExtensionDefaults.ALLOW_IN_PRIVATE_BROWSING)
    }
}
