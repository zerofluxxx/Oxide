package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SitePermissionStoreTest {

    @Test
    fun normalizeOriginStripsPathAndDefaultPorts() {
        assertEquals(
            "https://example.com",
            SitePermissionStore.normalizeOrigin("https://Example.com:443/path?q=1"),
        )
        assertEquals(
            "http://example.com",
            SitePermissionStore.normalizeOrigin("http://example.com:80/a"),
        )
        assertEquals(
            "https://example.com:8443",
            SitePermissionStore.normalizeOrigin("https://example.com:8443/a"),
        )
        assertNull(SitePermissionStore.normalizeOrigin("about:blank"))
        assertNull(SitePermissionStore.normalizeOrigin(""))
        assertNull(SitePermissionStore.normalizeOrigin(null))
    }

    @Test
    fun codecStoresUpdatesAndRemovesDecisions() {
        var raw: String? = null
        assertNull(SitePermissionCodec.decision(raw, "https://a.test", SitePermissionKind.CAMERA))

        raw = SitePermissionCodec.set(
            raw,
            "https://a.test",
            SitePermissionKind.CAMERA,
            SiteDecision.ALLOW,
        )
        raw = SitePermissionCodec.set(
            raw,
            "https://a.test",
            SitePermissionKind.LOCATION,
            SiteDecision.DENY,
        )
        raw = SitePermissionCodec.set(
            raw,
            "https://b.test",
            SitePermissionKind.MICROPHONE,
            SiteDecision.ALLOW,
        )

        assertEquals(
            SiteDecision.ALLOW,
            SitePermissionCodec.decision(raw, "https://a.test", SitePermissionKind.CAMERA),
        )
        assertEquals(
            SiteDecision.DENY,
            SitePermissionCodec.decision(raw, "https://a.test", SitePermissionKind.LOCATION),
        )
        assertEquals(
            listOf(
                SitePermissionEntry("https://a.test", SitePermissionKind.CAMERA),
                SitePermissionEntry("https://a.test", SitePermissionKind.LOCATION),
                SitePermissionEntry("https://b.test", SitePermissionKind.MICROPHONE),
            ),
            SitePermissionCodec.entries(raw),
        )

        raw = SitePermissionCodec.remove(raw, "https://a.test", SitePermissionKind.CAMERA)
        assertNull(
            SitePermissionCodec.decision(raw, "https://a.test", SitePermissionKind.CAMERA),
        )
        raw = SitePermissionCodec.remove(raw, "https://a.test", null)
        assertEquals(
            listOf(SitePermissionEntry("https://b.test", SitePermissionKind.MICROPHONE)),
            SitePermissionCodec.entries(raw),
        )
    }

    @Test
    fun codecSurvivesCorruptJson() {
        assertEquals(emptyList<SitePermissionEntry>(), SitePermissionCodec.entries("not json"))
        assertNull(
            SitePermissionCodec.decision("not json", "https://a.test", SitePermissionKind.CAMERA),
        )
        assertEquals(emptyList<SitePermissionEntry>(), SitePermissionCodec.entries("{}"))
    }
}
