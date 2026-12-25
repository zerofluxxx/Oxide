package com.oxide.browser

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent user settings. Every value has a default and an id string so it
 * survives restarts and can be mapped from UI choices.
 */
class SettingsStore(context: Context) {

    private val appContext = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        migrateLegacySearchEngine()
    }

    private fun migrateLegacySearchEngine() {
        if (prefs.contains(KEY_SEARCH_ENGINE)) {
            return
        }
        val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SEARCH_ENGINE, null)
        if (legacy != null) {
            prefs.edit().putString(KEY_SEARCH_ENGINE, legacy).apply()
        }
    }

    var searchEngine: SearchEngine
        get() {
            val id = prefs.getString(KEY_SEARCH_ENGINE, null)
            val available = searchEngines
            return available.firstOrNull { it.id == id }
                ?: available.firstOrNull()
                ?: SearchEngine.DEFAULT
        }
        set(value) = prefs.edit().putString(KEY_SEARCH_ENGINE, value.id).apply()

    val searchEngines: List<SearchEngine>
        get() = SearchEngine.entries.filterNot { it.id in removedSearchEngineIds } +
            customSearchEngines

    private var removedSearchEngineIds: Set<String>
        get() = prefs.getStringSet(KEY_REMOVED_SEARCH_ENGINES, null)?.toSet() ?: emptySet()
        set(value) {
            prefs.edit()
                .putStringSet(KEY_REMOVED_SEARCH_ENGINES, value.toHashSet())
                .apply()
        }

    var customSearchEngines: List<SearchEngine>
        get() = CustomSearchEngineCodec.decode(prefs.getString(KEY_CUSTOM_SEARCH_ENGINES, null))
        set(value) {
            prefs.edit()
                .putString(KEY_CUSTOM_SEARCH_ENGINES, CustomSearchEngineCodec.encode(value))
                .apply()
        }

    fun addCustomSearchEngine(label: String, searchUrl: String): SearchEngine? {
        val engine = SearchEngine.custom(label, searchUrl) ?: return null
        customSearchEngines = customSearchEngines + engine
        searchEngine = engine
        return engine
    }

    fun removeSearchEngine(engine: SearchEngine): Boolean {
        val remaining = searchEngines.filterNot { it.id == engine.id }
        if (remaining.isEmpty()) {
            return false
        }
        if (engine.isCustom) {
            customSearchEngines = customSearchEngines.filterNot { it.id == engine.id }
        } else {
            removedSearchEngineIds = removedSearchEngineIds + engine.id
        }
        if (prefs.getString(KEY_SEARCH_ENGINE, null) == engine.id) {
            searchEngine = remaining.firstOrNull { it.id == SearchEngine.DEFAULT.id }
                ?: remaining.first()
        }
        return true
    }

    var tabClosePolicy: TabClosePolicy
        get() = TabClosePolicy.fromId(prefs.getString(KEY_TAB_CLOSE_POLICY, null))
        set(value) = prefs.edit().putString(KEY_TAB_CLOSE_POLICY, value.id).apply()

    var startPageMode: StartPageMode
        get() = StartPageMode.fromId(prefs.getString(KEY_START_PAGE_MODE, null))
        set(value) = prefs.edit().putString(KEY_START_PAGE_MODE, value.id).apply()

    var language: AppLanguage
        get() = AppLanguage.fromId(prefs.getString(KEY_LANGUAGE, null))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.id).apply()

    var httpsOnlyMode: HttpsOnlyMode
        get() = HttpsOnlyMode.fromId(prefs.getString(KEY_HTTPS_ONLY, null))
        set(value) = prefs.edit().putString(KEY_HTTPS_ONLY, value.id).apply()

    var dohProvider: DohProvider
        get() = DohProvider.fromId(prefs.getString(KEY_DOH_PROVIDER, null))
        set(value) = prefs.edit().putString(KEY_DOH_PROVIDER, value.id).apply()

    var webrtcIpHandlingPolicy: WebRtcIpHandlingPolicy
        get() = WebRtcIpHandlingPolicy.fromId(
            prefs.getString(KEY_WEBRTC_IP_HANDLING_POLICY, null),
        )
        set(value) = prefs.edit()
            .putString(KEY_WEBRTC_IP_HANDLING_POLICY, value.id)
            .apply()

    var dohProtection: DohProtection
        get() {
            prefs.getString(KEY_DOH_PROTECTION, null)?.let { return DohProtection.fromId(it) }
            // Older versions had no protection level: a real provider meant
            // DoH with fallback, "off" (or nothing) meant disabled.
            val legacyProvider = prefs.getString(KEY_DOH_PROVIDER, null)
            return if (legacyProvider == null || legacyProvider == "off") {
                DohProtection.OFF
            } else {
                DohProtection.DEFAULT
            }
        }
        set(value) = prefs.edit().putString(KEY_DOH_PROTECTION, value.id).apply()

    var dohCustomUri: String
        get() = prefs.getString(KEY_DOH_CUSTOM_URI, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_DOH_CUSTOM_URI, value).apply()

    var trackingProtection: TrackingProtection
        get() = TrackingProtection.fromId(prefs.getString(KEY_TRACKING_PROTECTION, null))
        set(value) = prefs.edit().putString(KEY_TRACKING_PROTECTION, value.id).apply()

    var clearOnExit: Boolean
        get() = prefs.getBoolean(KEY_CLEAR_ON_EXIT, false)
        set(value) = prefs.edit().putBoolean(KEY_CLEAR_ON_EXIT, value).apply()

    var autoRevokePermissions: Boolean
        get() = prefs.getBoolean(KEY_AUTO_REVOKE_PERMISSIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_REVOKE_PERMISSIONS, value).apply()

    var pendingClearOnExit: Boolean
        get() = prefs.getBoolean(KEY_PENDING_CLEAR, false)
        set(value) = prefs.edit().putBoolean(KEY_PENDING_CLEAR, value).apply()

    var remoteDebugging: Boolean
        get() = prefs.getBoolean(KEY_REMOTE_DEBUGGING, false)
        set(value) = prefs.edit().putBoolean(KEY_REMOTE_DEBUGGING, value).apply()

    var automaticFontSizing: Boolean
        get() = prefs.getBoolean(KEY_AUTOMATIC_FONT_SIZING, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOMATIC_FONT_SIZING, value).apply()

    var fontSizePercent: Int
        get() = prefs.getInt(KEY_FONT_SIZE_PERCENT, 100).coerceIn(50, 200)
        set(value) = prefs.edit().putInt(KEY_FONT_SIZE_PERCENT, value.coerceIn(50, 200)).apply()

    var zoomOnAllWebsites: Boolean
        get() = prefs.getBoolean(KEY_ZOOM_ON_ALL_WEBSITES, false)
        set(value) = prefs.edit().putBoolean(KEY_ZOOM_ON_ALL_WEBSITES, value).apply()

    var externalLinkPolicy: ExternalLinkPolicy
        get() = ExternalLinkPolicy.fromId(prefs.getString(KEY_EXTERNAL_LINKS, null))
        set(value) = prefs.edit().putString(KEY_EXTERNAL_LINKS, value.id).apply()

    var clearDataTypes: Set<ClearDataType>
        get() = ClearDataType.fromIds(prefs.getStringSet(KEY_CLEAR_TYPES, null))
        set(value) {
            prefs.edit()
                .putStringSet(KEY_CLEAR_TYPES, value.mapTo(HashSet()) { it.id })
                .apply()
        }

    var clearOnExitTypes: Set<ClearDataType>
        get() = prefs.getStringSet(KEY_CLEAR_ON_EXIT_TYPES, null)
            ?.let(ClearDataType::fromIds)
            ?: ClearDataType.DEFAULT
        set(value) {
            prefs.edit()
                .putStringSet(KEY_CLEAR_ON_EXIT_TYPES, value.mapTo(HashSet()) { it.id })
                .apply()
        }

    var autoplayPolicy: AutoplayPolicy
        get() = AutoplayPolicy.fromId(prefs.getString(KEY_AUTOPLAY_POLICY, null))
        set(value) = prefs.edit().putString(KEY_AUTOPLAY_POLICY, value.id).apply()

    fun sitePermission(type: SitePermissionKind): SitePermissionPolicy =
        SitePermissionPolicy.fromId(prefs.getString(sitePermissionKey(type), null))

    fun setSitePermission(type: SitePermissionKind, policy: SitePermissionPolicy) {
        prefs.edit().putString(sitePermissionKey(type), policy.id).apply()
    }

    private fun sitePermissionKey(type: SitePermissionKind): String =
        "$KEY_SITE_PERMISSION_PREFIX${type.id}"

    private companion object {
        const val PREFS_NAME = "oxide_settings"
        const val LEGACY_PREFS_NAME = "oxide_tabs"

        const val KEY_SEARCH_ENGINE = "search_engine"
        const val KEY_CUSTOM_SEARCH_ENGINES = "custom_search_engines"
        const val KEY_REMOVED_SEARCH_ENGINES = "removed_search_engines"
        const val KEY_TAB_CLOSE_POLICY = "tab_close_policy"
        const val KEY_START_PAGE_MODE = "start_page_mode"
        const val KEY_LANGUAGE = "language"
        const val KEY_HTTPS_ONLY = "https_only_mode"
        const val KEY_DOH_PROVIDER = "doh_provider"
        const val KEY_WEBRTC_IP_HANDLING_POLICY = "webrtc_ip_handling_policy"
        const val KEY_DOH_PROTECTION = "doh_protection"
        const val KEY_DOH_CUSTOM_URI = "doh_custom_uri"
        const val KEY_TRACKING_PROTECTION = "tracking_protection"
        const val KEY_CLEAR_ON_EXIT = "clear_on_exit"
        const val KEY_AUTO_REVOKE_PERMISSIONS = "auto_revoke_permissions"
        const val KEY_PENDING_CLEAR = "pending_clear_on_exit"
        const val KEY_REMOTE_DEBUGGING = "remote_debugging"
        const val KEY_AUTOMATIC_FONT_SIZING = "automatic_font_sizing"
        const val KEY_FONT_SIZE_PERCENT = "font_size_percent"
        const val KEY_ZOOM_ON_ALL_WEBSITES = "zoom_on_all_websites"
        const val KEY_EXTERNAL_LINKS = "external_link_policy"
        const val KEY_CLEAR_TYPES = "clear_data_types"
        const val KEY_CLEAR_ON_EXIT_TYPES = "clear_on_exit_types"
        const val KEY_AUTOPLAY_POLICY = "autoplay_policy"
        const val KEY_SITE_PERMISSION_PREFIX = "site_permission_"
    }
}
