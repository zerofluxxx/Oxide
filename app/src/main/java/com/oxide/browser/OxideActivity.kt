package com.oxide.browser

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Base activity that applies the user's in-app language before the activity
 * inflates any resources.
 */
open class OxideActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    /** Recreate when the language preference changed while this activity was stopped. */
    protected var appliedLanguage: AppLanguage? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        appliedLanguage = SettingsStore(this).language
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        val current = SettingsStore(this).language
        if (appliedLanguage != null && appliedLanguage != current) {
            appliedLanguage = current
            recreate()
        }
    }
}
