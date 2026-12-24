package com.oxide.browser

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the Pause and Cancel actions on the download progress notification. */
class DownloadActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as OxideApplication
        val id = intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1L)
        when (intent.action) {
            ACTION_PAUSE -> app.downloadController.pause(id)
            ACTION_CANCEL -> {
                val entry = app.downloads.find(id) ?: return
                if (entry.status != DownloadStatus.COMPLETED) {
                    app.downloadController.delete(entry)
                }
            }
        }
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (notificationId != -1) {
            app.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.oxide.browser.action.PAUSE_DOWNLOAD"
        const val ACTION_CANCEL = "com.oxide.browser.action.CANCEL_DOWNLOAD"
        const val EXTRA_DOWNLOAD_ID = "download_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
