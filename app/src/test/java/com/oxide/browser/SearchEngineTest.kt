package com.oxide.browser

import org.junit.Assert.assertEquals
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
