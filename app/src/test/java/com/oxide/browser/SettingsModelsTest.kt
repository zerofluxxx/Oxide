package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SettingsModelsTest {

    @Test
    fun tabClosePolicyDefaultsAndMappings() {
        assertEquals(TabClosePolicy.MANUAL, TabClosePolicy.DEFAULT)
        assertEquals(TabClosePolicy.MANUAL, TabClosePolicy.fromId(null))
        assertEquals(TabClosePolicy.MANUAL, TabClosePolicy.fromId("nonsense"))
        assertEquals(TabClosePolicy.ONE_WEEK, TabClosePolicy.fromId("week"))
        assertNull(TabClosePolicy.MANUAL.cutoff(1_000L))
    }

    @Test
    fun tabClosePolicyCutoffsAreRelativeToNow() {
        val now = 2_000_000_000_000L
        assertEquals(now - 24L * 60L * 60L * 1000L, TabClosePolicy.ONE_DAY.cutoff(now))
        assertEquals(now - 7L * 24L * 60L * 60L * 1000L, TabClosePolicy.ONE_WEEK.cutoff(now))
        assertEquals(now - 30L * 24L * 60L * 60L * 1000L, TabClosePolicy.ONE_MONTH.cutoff(now))
    }

    @Test
    fun tabExpiryKeepsTabsWithinPolicy() {
        val now = 100_000_000L
        val fresh = savedTab(id = 1L, lastUsed = now - 1_000L)
        val stale = savedTab(id = 2L, lastUsed = now - TabClosePolicy.ONE_DAY.maxAgeMillis - 1L)
        val active = TabExpiry.filterActive(
            listOf(fresh, stale),
            TabClosePolicy.ONE_DAY,
            now,
        )
        assertEquals(listOf(fresh), active)
    }

    @Test
    fun tabExpiryKeepsEverythingWhenManual() {
        val tabs = listOf(
            savedTab(id = 1L, lastUsed = 1L),
            savedTab(id = 2L, lastUsed = 2L),
        )
        assertEquals(tabs, TabExpiry.filterActive(tabs, TabClosePolicy.MANUAL, 99L))
    }

    @Test
    fun tabExpiryTreatsUnknownTimestampsAsFresh() {
        val legacy = savedTab(id = 1L, lastUsed = 0L)
        val active = TabExpiry.filterActive(listOf(legacy), TabClosePolicy.ONE_DAY, 99_000_000L)
        assertEquals(listOf(legacy), active)
    }

    @Test
    fun startupModesDefaultAndMapFromIds() {
        assertEquals(StartPageMode.LAST_TAB, StartPageMode.DEFAULT)
        assertEquals(StartPageMode.LAST_TAB, StartPageMode.fromId(null))
        assertEquals(StartPageMode.HOME, StartPageMode.fromId("home"))
        assertEquals(StartPageMode.LAST_TAB, StartPageMode.fromId("last_tab"))
    }

    @Test
    fun languageDefaultsToSystemAndMapsLocales() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.DEFAULT)
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromId(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromId("en"))
        assertEquals(AppLanguage.INDONESIAN, AppLanguage.fromId("id"))

        assertNull(AppLanguage.SYSTEM.appLocale())
        assertEquals(Locale.ENGLISH, AppLanguage.ENGLISH.appLocale())
        assertEquals(
            Locale.Builder().setLanguage("id").setRegion("ID").build(),
            AppLanguage.INDONESIAN.appLocale(),
        )
        assertEquals("en-US", AppLanguage.ENGLISH.geckoLocaleTag)
        assertEquals("id-ID", AppLanguage.INDONESIAN.geckoLocaleTag)
    }

    @Test
    fun externalLinkPolicyDefaultsAndMapsFromIds() {
        assertEquals(ExternalLinkPolicy.ASK, ExternalLinkPolicy.DEFAULT)
        assertEquals(ExternalLinkPolicy.ASK, ExternalLinkPolicy.fromId(null))
        assertEquals(ExternalLinkPolicy.ALWAYS, ExternalLinkPolicy.fromId("always"))
        assertEquals(ExternalLinkPolicy.NEVER, ExternalLinkPolicy.fromId("never"))
    }

    @Test
    fun httpsOnlyModeMapsToGeckoValues() {
        assertEquals(HttpsOnlyMode.ALL, HttpsOnlyMode.DEFAULT)
        assertEquals(HttpsOnlyMode.ALL, HttpsOnlyMode.fromId(null))
        assertEquals(0, HttpsOnlyMode.OFF.geckoValue)
        assertEquals(1, HttpsOnlyMode.PRIVATE.geckoValue)
        assertEquals(2, HttpsOnlyMode.ALL.geckoValue)
        assertEquals(HttpsOnlyMode.PRIVATE, HttpsOnlyMode.fromId("private"))
        assertEquals(HttpsOnlyMode.ALL, HttpsOnlyMode.fromId("all"))
    }

    @Test
    fun privacyHardeningDisablesTelemetryAndBackgroundConnections() {
        val booleans = PrivacyHardening.booleanPrefs
        assertEquals(false, booleans["toolkit.telemetry.enabled"])
        assertEquals(false, booleans["datareporting.healthreport.uploadEnabled"])
        assertEquals(false, booleans["datareporting.policy.dataSubmissionEnabled"])
        assertEquals(false, booleans["app.shield.optoutstudies.enabled"])
        assertEquals(false, booleans["app.normandy.enabled"])
        assertEquals(false, booleans["browser.tabs.crashReporting.sendReport"])
        assertEquals(false, booleans["network.captive-portal-service.enabled"])
        assertEquals(false, booleans["network.predictor.enabled"])
        assertEquals(true, booleans["network.dns.disablePrefetch"])
        assertEquals(true, booleans["privacy.partition.network_state"])
        assertEquals(false, booleans["browser.safebrowsing.malware.enabled"])
        assertEquals(false, booleans["browser.safebrowsing.phishing.enabled"])
        assertEquals(false, booleans["browser.safebrowsing.downloads.enabled"])
        assertEquals(false, booleans["browser.safebrowsing.downloads.remote.enabled"])
        assertEquals(false, booleans["browser.safebrowsing.globalCache.enabled"])
        assertEquals(false, booleans["browser.safebrowsing.realTime.enabled"])
        assertEquals(0, PrivacyHardening.intPrefs["network.http.speculative-parallel-limit"])
        assertEquals(5, PrivacyHardening.intPrefs["network.cookie.cookieBehavior"])
        assertEquals(5, PrivacyHardening.intPrefs["network.cookie.cookieBehavior.pbmode"])
        assertEquals(2, PrivacyHardening.intPrefs["network.http.referer.XOriginTrimmingPolicy"])
    }

    @Test
    fun generatedPrivacyPrefsAreMerged() {
        assertTrue(GeneratedPrivacyPrefs.booleanPrefs.isNotEmpty())
        for ((key, value) in GeneratedPrivacyPrefs.booleanPrefs) {
            assertEquals(key, value, PrivacyHardening.booleanPrefs[key])
        }
    }

    @Test
    fun webrtcIpHandlingPolicyMapsToFirefoxPrefs() {
        assertEquals(
            WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP,
            WebRtcIpHandlingPolicy.fromId(null),
        )
        assertEquals(
            WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP,
            WebRtcIpHandlingPolicy.fromId("nonsense"),
        )
        assertEquals(
            WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP,
            WebRtcIpHandlingPolicy.fromId("disable_non_proxied_udp"),
        )
        assertEquals(
            mapOf(
                "media.peerconnection.ice.default_address_only" to false,
                "media.peerconnection.ice.no_host" to false,
                "media.peerconnection.ice.proxy_only_if_behind_proxy" to false,
            ),
            WebRtcIpHandlingPolicy.DEFAULT.prefs,
        )
        assertEquals(
            mapOf(
                "media.peerconnection.ice.default_address_only" to true,
                "media.peerconnection.ice.no_host" to false,
                "media.peerconnection.ice.proxy_only_if_behind_proxy" to false,
            ),
            WebRtcIpHandlingPolicy.DEFAULT_PUBLIC_AND_PRIVATE_INTERFACES.prefs,
        )
        assertEquals(
            mapOf(
                "media.peerconnection.ice.default_address_only" to true,
                "media.peerconnection.ice.no_host" to true,
                "media.peerconnection.ice.proxy_only_if_behind_proxy" to false,
            ),
            WebRtcIpHandlingPolicy.DEFAULT_PUBLIC_INTERFACE_ONLY.prefs,
        )
        assertEquals(
            mapOf(
                "media.peerconnection.ice.default_address_only" to true,
                "media.peerconnection.ice.no_host" to true,
                "media.peerconnection.ice.proxy_only_if_behind_proxy" to true,
            ),
            WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP.prefs,
        )
    }

    @Test
    fun dohProtectionMapsToTrrModes() {
        assertEquals(DohProtection.MAX, DohProtection.fromId(null))
        assertEquals(DohProtection.MAX, DohProtection.fromId("nonsense"))
        assertEquals(0, DohProtection.OFF.trrMode)
        assertEquals(2, DohProtection.DEFAULT.trrMode)
        assertEquals(2, DohProtection.INCREASED.trrMode)
        assertEquals(3, DohProtection.MAX.trrMode)
        assertEquals(DohProtection.MAX, DohProtection.fromId("max"))
        assertEquals(DohProtection.INCREASED, DohProtection.fromId("increased"))
    }

    @Test
    fun dohProvidersResolveCanonicalUris() {
        assertEquals(DohProvider.QUAD9, DohProvider.DEFAULT)
        assertEquals(DohProvider.QUAD9, DohProvider.fromId(null))
        assertEquals(DohProvider.QUAD9, DohProvider.fromId("off"))
        assertEquals(
            "https://mozilla.cloudflare-dns.com/dns-query",
            DohProvider.CLOUDFLARE.resolveUri(null),
        )
        assertEquals("https://dns.quad9.net/dns-query", DohProvider.QUAD9.resolveUri(null))
        assertEquals(
            "https://dns.adguard-dns.com/dns-query",
            DohProvider.ADGUARD.resolveUri(null),
        )
        assertEquals("https://dns.quad9.net/dns-query", DohProvider.fromId("quad9").resolveUri(null))
    }

    @Test
    fun customDohUriMustBeHttpsWithoutWhitespace() {
        assertEquals(
            "https://example.com/dns-query",
            DohProvider.normalizeCustomUri(" https://example.com/dns-query "),
        )
        assertNull(DohProvider.normalizeCustomUri(null))
        assertNull(DohProvider.normalizeCustomUri(""))
        assertNull(DohProvider.normalizeCustomUri("http://example.com/dns-query"))
        assertNull(DohProvider.normalizeCustomUri("https://"))
        assertNull(DohProvider.normalizeCustomUri("https://example.com/dns query"))
        assertEquals(
            "https://example.com/dns-query",
            DohProvider.CUSTOM.resolveUri("https://example.com/dns-query"),
        )
        assertNull(DohProvider.CUSTOM.resolveUri("http://example.com/dns-query"))
    }

    @Test
    fun trackingProtectionMapsToEtpLevels() {
        assertEquals(TrackingProtection.STRICT, TrackingProtection.DEFAULT)
        assertEquals(TrackingProtection.STRICT, TrackingProtection.fromId(null))
        assertEquals(0, TrackingProtection.OFF.etpLevel)
        assertEquals(1, TrackingProtection.STANDARD.etpLevel)
        assertEquals(2, TrackingProtection.STRICT.etpLevel)
        assertEquals(TrackingProtection.STRICT, TrackingProtection.fromId("strict"))
    }

    @Test
    fun sitePermissionPoliciesDefaultToAsk() {
        assertEquals(SitePermissionPolicy.ASK, SitePermissionPolicy.DEFAULT)
        assertEquals(SitePermissionPolicy.ASK, SitePermissionPolicy.fromId(null))
        assertEquals(SitePermissionPolicy.BLOCK, SitePermissionPolicy.fromId("block"))
        assertEquals(SitePermissionKind.AUTOPLAY, SitePermissionKind.entries.first())
        assertEquals(9, SitePermissionKind.entries.size)
    }

    @Test
    fun autoplayPolicyDefaultsToBlockAudioOnly() {
        assertEquals(AutoplayPolicy.BLOCK_AUDIO_ONLY, AutoplayPolicy.DEFAULT)
        assertEquals(AutoplayPolicy.BLOCK_AUDIO_ONLY, AutoplayPolicy.fromId(null))
        assertEquals(0, AutoplayPolicy.ALLOW_ALL.geckoPrefValue)
        assertEquals(1, AutoplayPolicy.BLOCK_AUDIO_ONLY.geckoPrefValue)
        assertEquals(5, AutoplayPolicy.BLOCK_ALL.geckoPrefValue)
        assertEquals(AutoplayPolicy.BLOCK_ALL, AutoplayPolicy.fromId("block_all"))
    }

    @Test
    fun geckoPermissionTypesMapToSitePermissionKinds() {
        assertEquals(
            SitePermissionKind.AUTOPLAY,
            SitePermissionKind.fromGeckoPermission(4),
        )
        assertEquals(
            SitePermissionKind.AUTOPLAY,
            SitePermissionKind.fromGeckoPermission(5),
        )
        assertEquals(
            SitePermissionKind.LOCATION,
            SitePermissionKind.fromGeckoPermission(0),
        )
        assertEquals(
            SitePermissionKind.NOTIFICATIONS,
            SitePermissionKind.fromGeckoPermission(1),
        )
        assertEquals(
            SitePermissionKind.PERSISTENT_STORAGE,
            SitePermissionKind.fromGeckoPermission(2),
        )
        assertEquals(
            SitePermissionKind.DRM_CONTENT,
            SitePermissionKind.fromGeckoPermission(6),
        )
        assertEquals(
            SitePermissionKind.CROSS_SITE_COOKIES,
            SitePermissionKind.fromGeckoPermission(8),
        )
        assertEquals(
            SitePermissionKind.LOCAL_NETWORK,
            SitePermissionKind.fromGeckoPermission(10),
        )
        assertNull(SitePermissionKind.fromGeckoPermission(3))
        assertNull(SitePermissionKind.fromGeckoPermission(7))
    }

    @Test
    fun clearDataFlagsCombineSelectedTypes() {
        assertEquals(1L or 16L, ClearDataType.COOKIES.geckoFlags)
        assertEquals(2L or 4L, ClearDataType.CACHE.geckoFlags)
        assertEquals(192L, ClearDataType.SITE_SETTINGS.geckoFlags)
        assertEquals(0L, ClearDataType.HISTORY.geckoFlags)
        assertEquals(0L, ClearDataType.OPEN_TABS.geckoFlags)
        assertEquals(0L, ClearDataType.DOWNLOADS.geckoFlags)

        val types = setOf(ClearDataType.COOKIES, ClearDataType.CACHE)
        assertEquals(1L or 16L or 2L or 4L, ClearDataSelection.geckoFlags(types))
        assertEquals(0L, ClearDataSelection.geckoFlags(emptySet()))
        assertEquals(
            0L,
            ClearDataSelection.geckoFlags(
                setOf(ClearDataType.OPEN_TABS, ClearDataType.DOWNLOADS),
            ),
        )
        assertEquals(false, ClearDataSelection.clearsHistory(types))
        assertEquals(true, ClearDataSelection.clearsHistory(setOf(ClearDataType.HISTORY)))
    }

    @Test
    fun clearDataTypeSelectionFallsBackToAll() {
        assertEquals(ClearDataType.DEFAULT, ClearDataType.fromIds(null))
        assertFalse(ClearDataType.OPEN_TABS in ClearDataType.DEFAULT)
        assertFalse(ClearDataType.DOWNLOADS in ClearDataType.DEFAULT)
        assertEquals(
            setOf(ClearDataType.HISTORY, ClearDataType.CACHE),
            ClearDataType.fromIds(setOf("history", "cache")),
        )
        assertEquals(
            setOf(ClearDataType.OPEN_TABS, ClearDataType.DOWNLOADS),
            ClearDataType.fromIds(setOf("open_tabs", "downloads")),
        )
        assertEquals(emptySet<ClearDataType>(), ClearDataType.fromIds(emptySet()))
        assertEquals(
            setOf(ClearDataType.COOKIES),
            ClearDataType.fromIds(setOf("cookies", "not-a-type")),
        )
    }

    private fun savedTab(id: Long, lastUsed: Long): SavedTab = SavedTab(
        id = id,
        url = "https://example.com/$id",
        title = "Tab $id",
        state = null,
        openerId = null,
        openedFromLink = false,
        lastUsed = lastUsed,
    )
}
