package com.oxide.browser

import android.content.Context

/**
 * Deletes the browsing data types the user picked in Settings. GeckoView's
 * StorageController handles cookies, cache and site settings; history is
 * Oxide's own file because GeckoView 162 has no history clear flag.
 */
object BrowsingDataCleaner {

    fun clear(
        context: Context,
        types: Set<ClearDataType>,
        onResult: (Boolean) -> Unit,
    ) {
        val app = context.applicationContext as? OxideApplication
        if (app == null) {
            onResult(false)
            return
        }
        val flags = ClearDataSelection.geckoFlags(types)
        val clearHistory = ClearDataSelection.clearsHistory(types)
        val clearThumbnails = ClearDataType.HISTORY in types || ClearDataType.CACHE in types

        fun finish(success: Boolean) {
            if (!success) {
                onResult(false)
                return
            }
            if (clearHistory) {
                app.history.clear()
            }
            if (ClearDataType.DOWNLOADS in types) {
                app.downloadController.clearDownloads()
            }
            if (ClearDataType.SITE_SETTINGS in types) {
                app.sitePermissions.clear()
            }
            if (clearThumbnails) {
                ThumbnailStore.deleteAll(context.cacheDir)
            }
            onResult(true)
        }

        if (flags == 0L) {
            finish(true)
            return
        }

        try {
            app.runtime.storageController.clearData(flags).accept(
                { finish(true) },
                { finish(false) },
            )
        } catch (_: Exception) {
            finish(false)
        }
    }
}
