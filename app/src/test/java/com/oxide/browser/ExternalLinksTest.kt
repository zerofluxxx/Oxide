package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinksTest {

    @Test
    fun webSchemesStayInTheBrowser() {
        assertFalse(ExternalLinks.isExternal("https://example.com"))
        assertFalse(ExternalLinks.isExternal("http://example.com"))
        assertFalse(ExternalLinks.isExternal("about:blank"))
        assertFalse(ExternalLinks.isExternal("file:///sdcard/page.html"))
        assertFalse(ExternalLinks.isExternal("data:text/html,hi"))
        assertFalse(ExternalLinks.isExternal("javascript:void(0)"))
    }

    @Test
    fun appSchemesAreHandledExternally() {
        assertTrue(ExternalLinks.isExternal("intent://example/#Intent;scheme=https;end"))
        assertTrue(ExternalLinks.isExternal("market://details?id=com.example"))
        assertTrue(ExternalLinks.isExternal("tel:+628123456789"))
        assertTrue(ExternalLinks.isExternal("mailto:hello@example.com"))
        assertTrue(ExternalLinks.isExternal("sms:+628123456789"))
        assertTrue(ExternalLinks.isExternal("geo:-6.2,106.8"))
        assertTrue(ExternalLinks.isExternal("whatsapp://send?text=hi"))
    }

    @Test
    fun schemeIsParsedCaseInsensitively() {
        assertEquals("https", ExternalLinks.schemeOf("HTTPS://example.com"))
        assertEquals("tel", ExternalLinks.schemeOf("Tel:123"))
        assertEquals("web+app", ExternalLinks.schemeOf("web+app:payload"))
    }

    @Test
    fun malformedUrisHaveNoScheme() {
        assertNull(ExternalLinks.schemeOf(""))
        assertNull(ExternalLinks.schemeOf("example.com/page"))
        assertNull(ExternalLinks.schemeOf(":no-scheme"))
        assertNull(ExternalLinks.schemeOf("1http://example.com"))
        assertNull(ExternalLinks.schemeOf("ht tp://example.com"))
        assertFalse(ExternalLinks.isExternal("relative/path"))
    }

    @Test
    fun versionDisplayFallsBackWhenMissing() {
        assertEquals("0.1.0", VersionInfo.display("0.1.0"))
        assertEquals("162.0.2", VersionInfo.display(" 162.0.2 "))
        assertEquals("—", VersionInfo.display(null))
        assertEquals("—", VersionInfo.display("   "))
    }
}
