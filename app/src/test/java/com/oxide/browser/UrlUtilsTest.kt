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
}
