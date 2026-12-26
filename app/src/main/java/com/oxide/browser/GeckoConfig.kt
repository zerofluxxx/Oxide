package com.oxide.browser

import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.util.Locale

/**
 * Maps the settings shown in the UI onto GeckoView 162.0.2 runtime APIs.
 *
 * Everything here was verified against the GeckoView API jar that this app
 * builds against; options GeckoView does not expose are not surfaced in
 * Settings.
 */
object GeckoConfig {

    // GeckoRuntimeSettings.TRR_MODE_OFF; the active mode comes from DohProtection.
    private const val TRR_MODE_OFF = 0

    /** Uses the BCP 47 tag GeckoView expects, e.g. "id-ID" for Indonesian. */
    fun localeTag(language: AppLanguage): String =
        language.geckoLocaleTag ?: Locale.getDefault().toLanguageTag()

    fun useTrackingProtection(settings: SettingsStore): Boolean =
        settings.trackingProtection != TrackingProtection.OFF

    fun applyToBuilder(builder: GeckoRuntimeSettings.Builder, settings: SettingsStore) {
        builder.locales(arrayOf(localeTag(settings.language)))
        builder.allowInsecureConnections(settings.httpsOnlyMode.geckoValue)
        builder.remoteDebuggingEnabled(settings.remoteDebugging)
        builder.automaticFontSizeAdjustment(settings.automaticFontSizing)
        if (!settings.automaticFontSizing) {
            builder.fontSizeFactor(settings.fontSizePercent / 100f)
        }
        builder.forceUserScalableEnabled(settings.zoomOnAllWebsites)
        builder.globalPrivacyControlEnabled(true)

        applyDohToBuilder(builder, settings)
        applyTrackingProtectionToBuilder(builder, settings)
    }

    /** Applies settings that GeckoView can change while the runtime is alive. */
    fun applyRuntimeSettings(runtime: GeckoRuntime, settings: SettingsStore) {
        runtime.settings.locales = arrayOf(localeTag(settings.language))
        runtime.settings.allowInsecureConnections = settings.httpsOnlyMode.geckoValue
        runtime.settings.remoteDebuggingEnabled = settings.remoteDebugging
        if (settings.automaticFontSizing) {
            if (!runtime.settings.automaticFontSizeAdjustment) {
                // GeckoView forbids a fixed factor while automatic sizing is on.
                runtime.settings.fontSizeFactor = 1f
                runtime.settings.automaticFontSizeAdjustment = true
            }
        } else {
            runtime.settings.automaticFontSizeAdjustment = false
            runtime.settings.fontSizeFactor = settings.fontSizePercent / 100f
        }
        runtime.settings.forceUserScalableEnabled = settings.zoomOnAllWebsites
        runtime.settings.setGlobalPrivacyControl(true)
        applyDohToRuntime(runtime, settings)
        runtime.settings.contentBlocking.setEnhancedTrackingProtectionLevel(
            settings.trackingProtection.etpLevel,
        )
        // GeckoView enables Google Safe Browsing by default; keep it off.
        runtime.settings.contentBlocking.setSafeBrowsing(ContentBlocking.SafeBrowsing.NONE)
        runtime.settings.contentBlocking.setQueryParameterStrippingEnabled(true)
        runtime.settings.contentBlocking.setQueryParameterStrippingPrivateBrowsingEnabled(true)
        applyBooleanPrefs(PrivacyHardening.booleanPrefs)
        applyIntPrefs(PrivacyHardening.intPrefs)
        applyBooleanPrefs(settings.webrtcIpHandlingPolicy.prefs)
        applyAutoplayPolicy(settings)
    }

    @OptIn(ExperimentalGeckoViewApi::class)
    private fun applyBooleanPrefs(prefs: Map<String, Boolean>) {
        for ((pref, value) in prefs) {
            GeckoPreferenceController.setGeckoPref(
                pref,
                value,
                GeckoPreferenceController.PREF_BRANCH_USER,
            )
        }
    }

    @OptIn(ExperimentalGeckoViewApi::class)
    private fun applyIntPrefs(prefs: Map<String, Int>) {
        for ((pref, value) in prefs) {
            GeckoPreferenceController.setGeckoPref(
                pref,
                value,
                GeckoPreferenceController.PREF_BRANCH_USER,
            )
        }
    }

    @OptIn(ExperimentalGeckoViewApi::class)
    private fun applyAutoplayPolicy(settings: SettingsStore) {
        GeckoPreferenceController.setGeckoPref(
            "media.autoplay.default",
            settings.autoplayPolicy.geckoPrefValue,
            GeckoPreferenceController.PREF_BRANCH_USER,
        )
    }

    private fun applyDohToBuilder(
        builder: GeckoRuntimeSettings.Builder,
        settings: SettingsStore,
    ) {
        val uri = settings.dohProvider.resolveUri(settings.dohCustomUri) ?: return
        builder.trustedRecursiveResolverUri(uri)
        builder.trustedRecursiveResolverMode(settings.dohProtection.trrMode)
    }

    private fun applyDohToRuntime(runtime: GeckoRuntime, settings: SettingsStore) {
        val mode = settings.dohProtection.trrMode
        val uri = settings.dohProvider.resolveUri(settings.dohCustomUri)
        if (mode == TRR_MODE_OFF || uri == null) {
            runtime.settings.setTrustedRecursiveResolverMode(TRR_MODE_OFF)
            return
        }
        // Set the endpoint before enabling the resolver so a half-applied
        // change can never point DoH at an empty URI.
        runtime.settings.setTrustedRecursiveResolverUri(uri)
        runtime.settings.setDefaultRecursiveResolverUri(uri)
        runtime.settings.setTrustedRecursiveResolverMode(mode)
    }

    private fun applyTrackingProtectionToBuilder(
        builder: GeckoRuntimeSettings.Builder,
        settings: SettingsStore,
    ) {
        val contentBlocking = ContentBlocking.Settings.Builder()
            .enhancedTrackingProtectionLevel(settings.trackingProtection.etpLevel)
            .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .build()
        builder.contentBlocking(contentBlocking)
    }
}
