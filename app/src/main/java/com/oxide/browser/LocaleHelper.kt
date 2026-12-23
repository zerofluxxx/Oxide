package com.oxide.browser

import android.content.Context
import android.content.res.Configuration

/**
 * Applies the language chosen in Settings to the app's resources. GeckoView's
 * own locale is handled separately in [GeckoConfig] because it needs BCP 47
 * tags and the runtime settings API.
 */
object LocaleHelper {

    fun wrap(base: Context): Context {
        val locale = SettingsStore(base).language.appLocale() ?: return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
