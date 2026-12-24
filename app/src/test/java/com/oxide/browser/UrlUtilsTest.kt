package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlUtilsTest {

    @Test
    fun fullUrlIsKept() {
        assertEquals("https://mozilla.org/x", UrlUtils.toUri("https://mozilla.org/x"))
    }

    @Test
    fun bareDomainGetsHttps() {
        assertEquals("https://example.com/path", UrlUtils.toUri("example.com/path"))
    }

    @Test
    fun localhostGetsHttp() {
        assertEquals("http://localhost:3000", UrlUtils.toUri("localhost:3000"))
    }

    @Test
    fun ipWithPortGetsHttps() {
        assertEquals("https://192.168.1.10:8080", UrlUtils.toUri("192.168.1.10:8080"))
    }

    @Test
    fun aboutPageIsKept() {
        assertEquals("about:blank", UrlUtils.toUri("about:blank"))
    }

    @Test
    fun wordsBecomeDuckDuckGoSearch() {
        assertEquals("https://duckduckgo.com/?q=red+pandas", UrlUtils.toUri("red pandas"))
    }

    @Test
    fun singleWordBecomesSearch() {
        assertEquals("https://duckduckgo.com/?q=kucing", UrlUtils.toUri("kucing"))
    }

    @Test
    fun blankInputStaysBlank() {
        assertEquals("", UrlUtils.toUri("   "))
    }

    @Test
    fun trackingParamsAreStrippedOnNavigation() {
        assertEquals(
            "https://example.com/page?id=7#top",
            UrlUtils.toUri(
                "https://example.com/page?utm_source=x&id=7&fbclid=y&gclid=z#top",
            ),
        )
        assertEquals("https://example.com/page", UrlUtils.toUri("example.com/page?UTM_MEDIUM=a"))
        assertEquals(
            "https://example.com/page?q=1",
            UrlUtils.stripTrackingParams("https://example.com/page?q=1&utm_campaign=z"),
        )
    }
}
