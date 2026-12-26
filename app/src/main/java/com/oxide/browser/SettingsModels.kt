package com.oxide.browser

import java.util.Locale

/**
 * All settings models live here as plain Kotlin so their defaults, persistence
 * ids and value mappings can be unit tested without Android or GeckoView.
 */

enum class TabClosePolicy(
    val id: String,
    val labelRes: Int,
    val maxAgeMillis: Long,
) {
    MANUAL("manual", R.string.settings_tab_manual, 0L),
    ONE_DAY("day", R.string.settings_tab_one_day, 24L * 60L * 60L * 1000L),
    ONE_WEEK("week", R.string.settings_tab_one_week, 7L * 24L * 60L * 60L * 1000L),
    ONE_MONTH("month", R.string.settings_tab_one_month, 30L * 24L * 60L * 60L * 1000L),
    ;

    /** Oldest last-used timestamp a tab may have and still be restored, or null when manual. */
    fun cutoff(now: Long): Long? =
        if (maxAgeMillis <= 0L) null else now - maxAgeMillis

    companion object {
        val DEFAULT = MANUAL

        fun fromId(id: String?): TabClosePolicy =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

enum class StartPageMode(val id: String, val labelRes: Int) {
    LAST_TAB("last_tab", R.string.settings_startup_last_tab),
    HOME("home", R.string.settings_startup_home),
    ;

    companion object {
        val DEFAULT = LAST_TAB

        fun fromId(id: String?): StartPageMode =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

enum class AppLanguage(
    val id: String,
    val labelRes: Int,
    private val localeLanguage: String?,
    private val localeCountry: String?,
    /** BCP 47 tag for GeckoView, which expects modern ISO codes (id, not in). */
    val geckoLocaleTag: String?,
) {
    SYSTEM("system", R.string.settings_language_system, null, null, null),
    ENGLISH("en", R.string.settings_language_english, "en", null, "en-US"),
    INDONESIAN("id", R.string.settings_language_indonesian, "id", "ID", "id-ID"),
    ;

    fun appLocale(): Locale? {
        val language = localeLanguage ?: return null
        val builder = Locale.Builder().setLanguage(language)
        if (localeCountry != null) {
            builder.setRegion(localeCountry)
        }
        return builder.build()
    }

    companion object {
        val DEFAULT = SYSTEM

        fun fromId(id: String?): AppLanguage =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Values match GeckoRuntimeSettings.ALLOW_ALL / HTTPS_ONLY_PRIVATE /
 * HTTPS_ONLY (0 / 1 / 2), accepted by setAllowInsecureConnections(int) in
 * GeckoView 162.0.2.
 */
enum class HttpsOnlyMode(val id: String, val labelRes: Int, val geckoValue: Int) {
    OFF("off", R.string.settings_https_only_off, 0),
    PRIVATE("private", R.string.settings_https_only_private, 1),
    ALL("all", R.string.settings_https_only_all, 2),
    ;

    companion object {
        val DEFAULT = ALL

        fun fromId(id: String?): HttpsOnlyMode =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Firefox maps these policies onto three Gecko prefs
 * (toolkit/components/extensions/parent/ext-privacy.js):
 * default_address_only, no_host and proxy_only_if_behind_proxy.
 * GeckoView 162.0.2 has no typed API for them.
 */
enum class WebRtcIpHandlingPolicy(
    val id: String,
    val labelRes: Int,
    private val defaultAddressOnly: Boolean,
    private val noHost: Boolean,
    private val proxyOnlyIfBehindProxy: Boolean,
) {
    DEFAULT(
        "default",
        R.string.settings_webrtc_policy_default,
        false,
        false,
        false,
    ),
    DEFAULT_PUBLIC_AND_PRIVATE_INTERFACES(
        "default_public_and_private_interfaces",
        R.string.settings_webrtc_policy_default_public_and_private,
        true,
        false,
        false,
    ),
    DEFAULT_PUBLIC_INTERFACE_ONLY(
        "default_public_interface_only",
        R.string.settings_webrtc_policy_default_public_only,
        true,
        true,
        false,
    ),
    DISABLE_NON_PROXIED_UDP(
        "disable_non_proxied_udp",
        R.string.settings_webrtc_policy_disable_non_proxied_udp,
        true,
        true,
        true,
    ),
    ;

    val prefs: Map<String, Boolean>
        get() = mapOf(
            "media.peerconnection.ice.default_address_only" to defaultAddressOnly,
            "media.peerconnection.ice.no_host" to noHost,
            "media.peerconnection.ice.proxy_only_if_behind_proxy" to proxyOnlyIfBehindProxy,
        )

    companion object {
        fun fromId(id: String?): WebRtcIpHandlingPolicy =
            entries.firstOrNull { it.id == id } ?: DISABLE_NON_PROXIED_UDP
    }
}

/**
 * Firefox-style DoH protection levels. GeckoView 162.0.2 only has three TRR
 * modes, so Default and Increased both mean TRR_MODE_FIRST (2): DoH with the
 * system DNS as fallback. Max means TRR_MODE_ONLY (3), no fallback.
 */
enum class DohProtection(
    val id: String,
    val labelRes: Int,
    val summaryRes: Int,
    val trrMode: Int,
) {
    OFF(
        "off",
        R.string.settings_doh_protection_off,
        R.string.settings_doh_protection_off_summary,
        0,
    ),
    DEFAULT(
        "default",
        R.string.settings_doh_protection_default,
        R.string.settings_doh_protection_default_summary,
        2,
    ),
    INCREASED(
        "increased",
        R.string.settings_doh_protection_increased,
        R.string.settings_doh_protection_increased_summary,
        2,
    ),
    MAX(
        "max",
        R.string.settings_doh_protection_max,
        R.string.settings_doh_protection_max_summary,
        3,
    ),
    ;

    companion object {
        fun fromId(id: String?): DohProtection =
            entries.firstOrNull { it.id == id } ?: MAX
    }
}

/**
 * DNS over HTTPS providers. The built-in URIs are the canonical DoH endpoints
 * for each resolver; the provider only matters while [DohProtection] is not off.
 */
enum class DohProvider(val id: String, val labelRes: Int, private val builtInUri: String?) {
    CLOUDFLARE(
        "cloudflare",
        R.string.settings_doh_cloudflare,
        "https://mozilla.cloudflare-dns.com/dns-query",
    ),
    QUAD9(
        "quad9",
        R.string.settings_doh_quad9,
        "https://dns.quad9.net/dns-query",
    ),
    ADGUARD(
        "adguard",
        R.string.settings_doh_adguard,
        "https://dns.adguard-dns.com/dns-query",
    ),
    CUSTOM("custom", R.string.settings_doh_custom, null),
    ;

    fun resolveUri(customUri: String?): String? = when (this) {
        CUSTOM -> normalizeCustomUri(customUri)
        else -> builtInUri
    }

    companion object {
        val DEFAULT = QUAD9

        fun fromId(id: String?): DohProvider =
            entries.firstOrNull { it.id == id } ?: DEFAULT

        fun normalizeCustomUri(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return null
            }
            if (!trimmed.startsWith("https://", ignoreCase = true)) {
                return null
            }
            val rest = trimmed.substring("https://".length)
            if (rest.isBlank() || rest.any { it.isWhitespace() }) {
                return null
            }
            return trimmed
        }
    }
}

/**
 * Values match ContentBlocking.EtpLevel.NONE / DEFAULT / STRICT (0 / 1 / 2)
 * in GeckoView 162.0.2.
 */
enum class TrackingProtection(val id: String, val labelRes: Int, val etpLevel: Int) {
    OFF("off", R.string.settings_tracking_off, 0),
    STANDARD("standard", R.string.settings_tracking_standard, 1),
    STRICT("strict", R.string.settings_tracking_strict, 2),
    ;

    companion object {
        val DEFAULT = STRICT

        fun fromId(id: String?): TrackingProtection =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * GeckoView PermissionDelegate content permission type values in
 * GeckoView 162.0.20261218144139 (see ContentPermission.convertType). Types 3
 * (XR) and 7 (tracking) are intentionally not exposed in Settings.
 */
object GeckoContentPermission {
    const val GEOLOCATION = 0
    const val DESKTOP_NOTIFICATION = 1
    const val PERSISTENT_STORAGE = 2
    const val AUTOPLAY_INAUDIBLE = 4
    const val AUTOPLAY_AUDIBLE = 5
    const val MEDIA_KEY_SYSTEM_ACCESS = 6
    const val STORAGE_ACCESS = 8
    const val LOCAL_DEVICE_ACCESS = 9
    const val LOCAL_NETWORK_ACCESS = 10
}

enum class SitePermissionKind(
    val id: String,
    val labelRes: Int,
    val iconRes: Int,
    val androidPermission: String?,
    val geckoPermissions: IntArray,
) {
    AUTOPLAY(
        "autoplay",
        R.string.settings_site_permission_autoplay,
        R.drawable.ic_perm_autoplay,
        null,
        intArrayOf(
            GeckoContentPermission.AUTOPLAY_INAUDIBLE,
            GeckoContentPermission.AUTOPLAY_AUDIBLE,
        ),
    ),
    CAMERA(
        "camera",
        R.string.settings_site_permission_camera,
        R.drawable.ic_perm_camera,
        "android.permission.CAMERA",
        intArrayOf(),
    ),
    LOCATION(
        "location",
        R.string.settings_site_permission_location,
        R.drawable.ic_perm_location,
        "android.permission.ACCESS_FINE_LOCATION",
        intArrayOf(GeckoContentPermission.GEOLOCATION),
    ),
    MICROPHONE(
        "microphone",
        R.string.settings_site_permission_microphone,
        R.drawable.ic_perm_microphone,
        "android.permission.RECORD_AUDIO",
        intArrayOf(),
    ),
    NOTIFICATIONS(
        "notifications",
        R.string.settings_site_permission_notifications,
        R.drawable.ic_perm_notifications,
        "android.permission.POST_NOTIFICATIONS",
        intArrayOf(GeckoContentPermission.DESKTOP_NOTIFICATION),
    ),
    PERSISTENT_STORAGE(
        "persistent_storage",
        R.string.settings_site_permission_persistent_storage,
        R.drawable.ic_perm_storage,
        null,
        intArrayOf(GeckoContentPermission.PERSISTENT_STORAGE),
    ),
    CROSS_SITE_COOKIES(
        "cross_site_cookies",
        R.string.settings_site_permission_cross_site_cookies,
        R.drawable.ic_perm_cookies,
        null,
        intArrayOf(GeckoContentPermission.STORAGE_ACCESS),
    ),
    DRM_CONTENT(
        "drm_content",
        R.string.settings_site_permission_drm,
        R.drawable.ic_perm_drm,
        null,
        intArrayOf(GeckoContentPermission.MEDIA_KEY_SYSTEM_ACCESS),
    ),
    LOCAL_NETWORK(
        "local_network",
        R.string.settings_site_permission_local_network,
        R.drawable.ic_perm_local_network,
        "android.permission.ACCESS_LOCAL_NETWORK",
        intArrayOf(
            GeckoContentPermission.LOCAL_DEVICE_ACCESS,
            GeckoContentPermission.LOCAL_NETWORK_ACCESS,
        ),
    ),
    ;

    val usesAndroidPermission: Boolean get() = androidPermission != null

    companion object {
        fun fromGeckoPermission(permission: Int): SitePermissionKind? =
            entries.firstOrNull { permission in it.geckoPermissions }
    }
}

enum class SiteDecision(val id: String) {
    ALLOW("allow"),
    DENY("deny"),
    ;

    companion object {
        fun fromId(id: String?): SiteDecision? = entries.firstOrNull { it.id == id }
    }
}

/** 0 = allow all, 1 = block audio only, 5 = block all (`media.autoplay.default`). */
enum class AutoplayPolicy(val id: String, val labelRes: Int, val geckoPrefValue: Int) {
    ALLOW_ALL("allow_all", R.string.settings_autoplay_allow_all, 0),
    BLOCK_AUDIO_ONLY(
        "block_audio_only",
        R.string.settings_autoplay_block_audio_only,
        1,
    ),
    BLOCK_ALL("block_all", R.string.settings_autoplay_block_all, 5),
    ;

    companion object {
        val DEFAULT = BLOCK_AUDIO_ONLY

        fun fromId(id: String?): AutoplayPolicy =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

enum class SitePermissionPolicy(val id: String, val labelRes: Int) {
    ASK("ask", R.string.settings_site_permission_ask),
    BLOCK("block", R.string.settings_site_permission_block),
    ;

    companion object {
        val DEFAULT = ASK

        fun fromId(id: String?): SitePermissionPolicy =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

enum class ExternalLinkPolicy(val id: String, val labelRes: Int) {
    ASK("ask", R.string.settings_open_in_app_ask),
    ALWAYS("always", R.string.settings_open_in_app_always),
    NEVER("never", R.string.settings_open_in_app_never),
    ;

    companion object {
        val DEFAULT = ASK

        fun fromId(id: String?): ExternalLinkPolicy =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Browsing data types the user can clear. GeckoView 162.0.2 exposes these
 * StorageController.ClearFlags values:
 *   COOKIES = 1, NETWORK_CACHE = 2, IMAGE_CACHE = 4, DOM_STORAGES = 16,
 *   AUTH_SESSIONS = 32, PERMISSIONS = 64, ALL_CACHES = 6, SITE_SETTINGS = 192.
 * There is no GeckoView flag for history, open tabs or downloads in this
 * version; those are Oxide's own stores.
 */
enum class ClearDataType(
    val id: String,
    val labelRes: Int,
    val geckoFlags: Long,
    /** Second line under the switch, as Firefox explains a few types. */
    val summaryRes: Int? = null,
) {
    OPEN_TABS("open_tabs", R.string.settings_clear_data_type_open_tabs, 0L),
    HISTORY("history", R.string.settings_clear_data_type_history, 0L),
    COOKIES(
        "cookies",
        R.string.settings_clear_data_type_cookies,
        1L or 16L,
        R.string.settings_clear_data_type_cookies_summary,
    ),
    CACHE(
        "cache",
        R.string.settings_clear_data_type_cache,
        2L or 4L,
        R.string.settings_clear_data_type_cache_summary,
    ),
    SITE_SETTINGS("site_settings", R.string.settings_clear_data_type_site_settings, 192L),
    DOWNLOADS("downloads", R.string.settings_clear_data_type_downloads, 0L),
    ;

    companion object {
        /**
         * Types the manual "Delete browsing data" screen offers, and the
         * default for both that screen and "Delete browsing data on quit".
         * Open tabs and downloads stay opt-in so enabling the quit delete
         * cannot close tabs the user did not ask to lose.
         */
        val DEFAULT: Set<ClearDataType> = setOf(HISTORY, COOKIES, CACHE, SITE_SETTINGS)

        fun fromIds(ids: Set<String>?): Set<ClearDataType> {
            if (ids == null) {
                return DEFAULT
            }
            return entries.filter { it.id in ids }.toSet()
        }
    }
}

object ClearDataSelection {

    const val FLAG_HISTORY = 0L

    fun geckoFlags(types: Set<ClearDataType>): Long =
        types.fold(0L) { flags, type -> flags or type.geckoFlags }

    fun clearsHistory(types: Set<ClearDataType>): Boolean =
        ClearDataType.HISTORY in types
}

object TabExpiry {

    /**
     * Decides which saved tabs are too old under [policy]. Tabs with unknown
     * timestamps (0, saved by older versions) are treated as fresh so an
     * upgrade does not wipe an existing session.
     */
    fun filterActive(
        tabs: List<SavedTab>,
        policy: TabClosePolicy,
        now: Long,
    ): List<SavedTab> {
        val cutoff = policy.cutoff(now) ?: return tabs
        return tabs.filter { tab ->
            val lastUsed = if (tab.lastUsed <= 0L) now else tab.lastUsed
            lastUsed >= cutoff
        }
    }
}
