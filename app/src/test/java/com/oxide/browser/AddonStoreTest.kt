package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonStoreTest {

    @Test
    fun searchUrlEncodesQuery() {
        assertEquals(
            "https://addons.mozilla.org/api/v5/addons/search/?app=android&type=extension&sort=users&page_size=30",
            AddonStore.searchUrl("  "),
        )
        assertTrue(AddonStore.searchUrl("privacy badger").endsWith("&q=privacy+badger"))
    }

    @Test
    fun parseReadsLocalizedFieldsAndSkipsIncompleteResults() {
        val json = """
            {
              "results": [
                {
                  "guid": "uBlock0@raymondhill.net",
                  "slug": "ublock-origin",
                  "name": {"en-US": "uBlock Origin", "id": "uBlock Origin ID"},
                  "summary": {"en-US": "Blocker", "id": "Pemblokir"},
                  "description": {"en-US": "<p>Blocks ads</p>", "id": "<p>Memblokir iklan</p>"},
                  "authors": [{"name": "Raymond Hill"}],
                  "icon_url": "https://example.test/icon.png",
                  "current_version": {
                    "version": "1.2.3",
                    "license": {"name": {"en-US": "GPL-3.0", "id": "GPL-3.0 ID"}},
                  "file": {"url": "https://addons.mozilla.org/ublock.xpi"}
                  }
                },
                {
                  "guid": "missing-file@example",
                  "slug": "missing",
                  "name": {"en-US": "Missing"},
                  "current_version": {"version": "1.0"}
                }
              ]
            }
        """.trimIndent()

        val addons = AddonStore.parse(json, "id-ID")
        assertEquals(1, addons.size)
        val addon = addons.single()
        assertEquals("uBlock0@raymondhill.net", addon.guid)
        assertEquals("uBlock Origin ID", addon.name)
        assertEquals("Pemblokir", addon.summary)
        assertEquals("<p>Memblokir iklan</p>", addon.description)
        assertEquals("Raymond Hill", addon.author)
        assertEquals("GPL-3.0 ID", addon.license)
        assertEquals("1.2.3", addon.version)
         assertEquals("https://addons.mozilla.org/ublock.xpi", addon.installUrl)
        assertEquals("https://example.test/icon.png", addon.iconUrl)
    }

    @Test
    fun parseFallsBackToEnglishThenSlug() {
        val json = """
            {
              "results": [
                {
                  "guid": "example@test",
                  "slug": "example",
                  "name": {"en-US": "Example"},
                  "summary": {"en-US": "Summary"},
                  "current_version": {
                    "version": "1.0",
                  "file": {"url": "https://addons.mozilla.org/example.xpi"}
                  }
                },
                {
                  "guid": "slug-only@test",
                  "slug": "slug-only",
                  "name": {},
                  "current_version": {
                    "version": "1.0",
                  "file": {"url": "https://addons.mozilla.org/slug.xpi"}
                  }
                }
              ]
            }
        """.trimIndent()

        val addons = AddonStore.parse(json, "id")
        assertEquals("Example", addons[0].name)
        assertEquals("slug-only", addons[1].name)
    }

    @Test
    fun parseRejectsUntrustedInstallUrl() {
        val json = """
            {"results":[{"guid":"bad@test","current_version":{"file":{"url":"http://evil.test/a.xpi"}}}]}
        """.trimIndent()
        assertTrue(AddonStore.parse(json, "en").isEmpty())
    }
}
