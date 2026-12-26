package com.oxide.browser

/**
 * Gecko prefs that switch off telemetry, studies, crash uploads and
 * speculative/background connections. Applied to the user branch so they
 * override GeckoView defaults.
 *
 * Telemetry prefs are generated from the resolved GeckoView AAR at build time,
 * so new GeckoView versions are stripped automatically on update.
 * Kept free of Android and GeckoView types so unit tests can check it.
 */
object PrivacyHardening {

    val booleanPrefs: Map<String, Boolean> = GeneratedPrivacyPrefs.booleanPrefs + mapOf(
        // Telemetry, studies and crash reporting.
        "toolkit.telemetry.enabled" to false,
        "toolkit.telemetry.coverage.opt-out" to true,
        "toolkit.coverage.opt-out" to true,
        "toolkit.telemetry.unified" to false,
        "toolkit.telemetry.archive.enabled" to false,
        "datareporting.healthreport.uploadEnabled" to false,
        "datareporting.policy.dataSubmissionEnabled" to false,
        "app.shield.optoutstudies.enabled" to false,
        "app.normandy.enabled" to false,
        "browser.discovery.enabled" to false,
        "browser.newtabpage.activity-stream.feeds.telemetry" to false,
        "browser.newtabpage.activity-stream.telemetry" to false,
        "browser.ping-centre.telemetry" to false,
        "browser.crashReports.unsubmittedCheck.enabled" to false,
        "browser.crashReports.unsubmittedCheck.autoSubmit2" to false,
        "browser.tabs.crashReporting.sendReport" to false,
        // Background and speculative network activity.
        "network.connectivity-service.enabled" to false,
        "network.captive-portal-service.enabled" to false,
        "network.predictor.enabled" to false,
        "network.prefetch-next" to false,
        "network.dns.disablePrefetch" to true,
        "browser.urlbar.speculativeConnect.enabled" to false,
        "browser.send_pings" to false,
        "extensions.systemAddon.update.enabled" to false,
        "extensions.getAddons.cache.enabled" to false,
        "browser.region.update.enabled" to false,
        "browser.newtabpage.activity-stream.feeds.section.topstories" to false,
        // Network state partitioning alongside dFPI.
        "privacy.partition.network_state" to true,
        // Google Safe Browsing lookups; GeckoView also disables via API.
        "browser.safebrowsing.malware.enabled" to false,
        "browser.safebrowsing.phishing.enabled" to false,
        "browser.safebrowsing.downloads.enabled" to false,
        "browser.safebrowsing.downloads.remote.enabled" to false,
        "browser.safebrowsing.downloads.remote.block_potentially_unwanted" to false,
        "browser.safebrowsing.downloads.remote.block_uncommon" to false,
        "browser.safebrowsing.globalCache.enabled" to false,
        "browser.safebrowsing.realTime.enabled" to false,
    )

    val intPrefs: Map<String, Int> = mapOf(
        "network.http.speculative-parallel-limit" to 0,
        // Total Cookie Protection / dFPI, normal and private windows.
        "network.cookie.cookieBehavior" to 5,
        "network.cookie.cookieBehavior.pbmode" to 5,
        // Trim cross-origin referrers to scheme+host+port.
        "network.http.referer.XOriginTrimmingPolicy" to 2,
    )
}
