package com.oxide.browser

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

/**
 * Holds the single [GeckoRuntime] for the whole application.
 *
 * GeckoRuntime can only be created once per process, so it lives here in the
 * Application rather than in an Activity. Every GeckoSession in the app opens
 * against this one runtime.
 */
class OxideApplication : Application() {

    val runtime: GeckoRuntime by lazy {
        val settings = GeckoRuntimeSettings.Builder()
            .consoleOutput(false)
            .build()
        GeckoRuntime.create(this, settings).also { FaviconLoader.init(it) }
    }

    val history: HistoryStore by lazy {
        HistoryStore(File(filesDir, "history.txt"))
    }

    val bookmarks: BookmarkStore by lazy {
        BookmarkStore(File(filesDir, "bookmarks.txt"))
    }
}
