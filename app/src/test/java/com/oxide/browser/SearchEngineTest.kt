package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineTest {

    @Test
    fun defaultIsDuckDuckGo() {
        assertEquals(SearchEngine.DUCK_DUCK_GO, SearchEngine.DEFAULT)
        assertEquals(SearchEngine.DUCK_DUCK_GO, SearchEngine.fromId(null))
        assertEquals(SearchEngine.DUCK_DUCK_GO, SearchEngine.fromId("unknown"))
    }

    @Test
    fun fromIdRestoresSavedEngine() {
        assertEquals(SearchEngine.GOOGLE, SearchEngine.fromId("google"))
        assertEquals(SearchEngine.BING, SearchEngine.fromId("bing"))
        assertEquals(SearchEngine.BRAVE, SearchEngine.fromId("brave"))
    }

    @Test
    fun customEngineValidatesAndRoundTrips() {
        val engine = SearchEngine.custom(
            label = "  Kagi  ",
            searchUrl = " https://kagi.com/search?q=%s ",
            id = "custom:1",
        )
        assertEquals("Kagi", engine?.customLabel)
        assertEquals("https://kagi.com/search?q=%s", engine?.searchUrl)
        assertTrue(engine?.isCustom == true)

        assertNull(SearchEngine.custom("Bad", "https://example.com/search", id = "custom:2"))
        assertNull(SearchEngine.custom("", "https://example.com/?q=%s", id = "custom:3"))
        assertNull(SearchEngine.custom("Bad", "javascript:alert(%s)", id = "custom:4"))
        assertNull(SearchEngine.custom("Bad", "https://example.com/?q=%s", id = "builtin"))

        val decoded = CustomSearchEngineCodec.decode(
            CustomSearchEngineCodec.encode(listOf(SearchEngine.GOOGLE, engine!!)),
        )
        assertEquals(listOf(engine), decoded)
        assertEquals(
            "https://kagi.com/search?q=red+pandas",
            UrlUtils.toUri("red pandas", engine),
        )
    }

    @Test
    fun queryUsesSelectedEngine() {
        assertEquals(
            "https://www.google.com/search?q=red+pandas",
            UrlUtils.toUri("red pandas", SearchEngine.GOOGLE),
        )
        assertEquals(
            "https://www.bing.com/search?q=kucing",
            UrlUtils.toUri("kucing", SearchEngine.BING),
        )
        assertEquals(
            "https://search.brave.com/search?q=debian",
            UrlUtils.toUri("debian", SearchEngine.BRAVE),
        )
    }
}
