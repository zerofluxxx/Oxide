package com.oxide.browser

import org.mozilla.geckoview.WebExtension

/**
 * Plain extension rules and label mappings. Kept free of Android UI so they can
 * be unit tested, mirroring the other model files in the app.
 */
object ExtensionDefaults {

    /** Add-on id inside the signed uBlock Origin package hosted on AMO. */
    const val UBLOCK_ORIGIN_ID = "uBlock0@raymondhill.net"

    /** AMO always serves the latest signed uBlock Origin package from this URL. */
    const val UBLOCK_ORIGIN_URL =
        "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"

    /** Extensions are never allowed to run in private tabs unless the user opts in. */
    const val ALLOW_IN_PRIVATE_BROWSING = false
}

/**
 * Turns raw WebExtension permission strings into labels the interface can
 * show. Unknown permissions are kept verbatim instead of being hidden.
 */
object ExtensionPermissions {

    sealed interface Label {
        data class Text(val resId: Int) : Label
        data class Raw(val text: String) : Label
    }

    private val PERMISSION_LABELS: Map<String, Int> = mapOf(
        "activeTab" to R.string.extension_permission_active_tab,
        "alarms" to R.string.extension_permission_alarms,
        "bookmarks" to R.string.extension_permission_bookmarks,
        "browsingData" to R.string.extension_permission_browsing_data,
        "clipboardRead" to R.string.extension_permission_clipboard,
        "clipboardWrite" to R.string.extension_permission_clipboard,
        "contextMenus" to R.string.extension_permission_context_menus,
        "menus" to R.string.extension_permission_context_menus,
        "cookies" to R.string.extension_permission_cookies,
        "dns" to R.string.extension_permission_dns,
        "downloads" to R.string.extension_permission_downloads,
        "history" to R.string.extension_permission_history,
        "idle" to R.string.extension_permission_idle,
        "management" to R.string.extension_permission_management,
        "nativeMessaging" to R.string.extension_permission_native_messaging,
        "notifications" to R.string.extension_permission_notifications,
        "privacy" to R.string.extension_permission_privacy,
        "proxy" to R.string.extension_permission_proxy,
        "publicSuffix" to R.string.extension_permission_public_suffix,
        "search" to R.string.extension_permission_search,
        "sessions" to R.string.extension_permission_sessions,
        "storage" to R.string.extension_permission_storage,
        "unlimitedStorage" to R.string.extension_permission_storage,
        "tabs" to R.string.extension_permission_tabs,
        "topSites" to R.string.extension_permission_top_sites,
        "webNavigation" to R.string.extension_permission_web_navigation,
        "webRequest" to R.string.extension_permission_web_request,
        "webRequestBlocking" to R.string.extension_permission_web_request,
    )

    private val DATA_LABELS: Map<String, Int> = mapOf(
        "authenticationInfo" to R.string.extension_data_authentication,
        "bookmarksInfo" to R.string.extension_data_bookmarks,
        "browsingActivity" to R.string.extension_data_browsing_activity,
        "financialAndPaymentInfo" to R.string.extension_data_financial,
        "healthInfo" to R.string.extension_data_health,
        "locationInfo" to R.string.extension_data_location,
        "personalCommunications" to R.string.extension_data_communications,
        "personallyIdentifyingInfo" to R.string.extension_data_personal,
        "searchTerms" to R.string.extension_data_search,
        "technicalAndInteraction" to R.string.extension_data_technical,
        "websiteActivity" to R.string.extension_data_website_activity,
        "websiteContent" to R.string.extension_data_website_content,
    )

    fun labels(permissions: Array<String>, origins: Array<String>): List<Label> {
        val labels = LinkedHashSet<Label>()
        for (permission in permissions) {
            if (permission == "none") {
                continue
            }
            labels.add(labelFor(permission, PERMISSION_LABELS))
        }
        for (origin in origins) {
            if (origin == "none") {
                continue
            }
            labels.add(
                if (origin == "<all_urls>" || origin == "*://*/*") {
                    Label.Text(R.string.extension_permission_all_sites)
                } else {
                    Label.Raw(origin)
                },
            )
        }
        return labels.toList()
    }

    /** Categories other than the technical opt-in that is shown separately. */
    fun dataCollectionLabels(permissions: Array<String>): List<Label> {
        val labels = LinkedHashSet<Label>()
        for (permission in permissions) {
            if (permission == "none" || permission == "technicalAndInteraction") {
                continue
            }
            labels.add(labelFor(permission, DATA_LABELS))
        }
        return labels.toList()
    }

    fun requestsTechnicalData(permissions: Array<String>): Boolean =
        permissions.any { it == "technicalAndInteraction" }

    private fun labelFor(value: String, known: Map<String, Int>): Label {
        val resId = known[value]
        return if (resId != null) Label.Text(resId) else Label.Raw(value)
    }
}

/** Maps GeckoView install failures onto copy the user can act on. */
object ExtensionErrors {

    fun isUserCanceled(code: Int): Boolean =
        code == WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED

    fun isUserCanceled(error: Throwable?): Boolean =
        error is WebExtension.InstallException && isUserCanceled(error.code)

    /** Install failures that are not [WebExtension.InstallException]s map to generic copy. */
    fun messageRes(error: Throwable?): Int {
        val code = (error as? WebExtension.InstallException)?.code
            ?: return R.string.extension_error_generic
        return messageRes(code)
    }

    fun messageRes(code: Int): Int = when (code) {
        WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE ->
            R.string.extension_error_network
        WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE,
        WebExtension.InstallException.ErrorCodes.ERROR_INCORRECT_HASH,
        WebExtension.InstallException.ErrorCodes.ERROR_FILE_ACCESS,
        -> R.string.extension_error_corrupt
        WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED,
        WebExtension.InstallException.ErrorCodes.ERROR_SOFT_BLOCKED,
        WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED,
        -> R.string.extension_error_blocked
        WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE,
        WebExtension.InstallException.ErrorCodes.ERROR_UNSUPPORTED_ADDON_TYPE,
        WebExtension.InstallException.ErrorCodes.ERROR_UNEXPECTED_ADDON_TYPE,
        WebExtension.InstallException.ErrorCodes.ERROR_UNEXPECTED_ADDON_VERSION,
        WebExtension.InstallException.ErrorCodes.ERROR_ADMIN_INSTALL_ONLY,
        -> R.string.extension_error_incompatible
        WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED,
        WebExtension.InstallException.ErrorCodes.ERROR_POSTPONED,
        -> R.string.extension_error_canceled
        else -> R.string.extension_error_generic
    }
}
