package com.oxide.browser

import android.app.Application
import android.content.Context
import android.os.Build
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

    val settings: SettingsStore by lazy { SettingsStore(this) }

    val sitePermissions: SitePermissionStore by lazy { SitePermissionStore(this) }

    /**
     * True once the main activity has restored (or deliberately dropped) the
     * saved tabs in this process. Lets an activity recreation such as a
     * language change keep the open tabs even when "When opened" is set to
     * the home page.
     */
    var tabsRestored: Boolean = false

    /** Set by the live MainActivity so the notification action can close private tabs. */
    var closePrivateTabs: (() -> Unit)? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        downloadController
        // Gecko child processes reuse this Application; WorkManager only lives in the main one.
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            applicationInfo.processName
        }
        if (processName == packageName) {
            ExtensionUpdateWorker.schedule(this)
        }
    }

    val extensions: ExtensionManager by lazy { ExtensionManager(this) }

    val runtime: GeckoRuntime by lazy {
        val builder = GeckoRuntimeSettings.Builder()
            .consoleOutput(false)
        GeckoConfig.applyToBuilder(builder, settings)
        GeckoRuntime.create(this, builder.build()).also { runtime ->
            GeckoConfig.applyRuntimeSettings(runtime, settings)
            FaviconLoader.init(runtime)
            runtime.webNotificationDelegate = WebNotificationPresenter(this)
            extensions.attach(runtime)
        }
    }

    val history: HistoryStore by lazy {
        HistoryStore(File(filesDir, "history.txt"))
    }

    val bookmarks: BookmarkStore by lazy {
        BookmarkStore(File(filesDir, "bookmarks.txt"))
    }

    val downloads: DownloadStore by lazy {
        DownloadStore(File(filesDir, "downloads.txt"))
    }

    val downloadController: DownloadController by lazy {
        DownloadController(this, downloads) { runtime }
    }
}
