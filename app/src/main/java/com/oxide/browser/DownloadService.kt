package com.oxide.browser

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps a running download's own progress notification in the foreground so the
 * process survives backgrounding, like Firefox and Chrome do. The service shows
 * no notification of its own; the controller hands it the active progress one.
 */
class DownloadService : Service() {

    private var currentId = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra(EXTRA_NOTIFICATION_ID, -1) ?: -1
        @Suppress("DEPRECATION")
        val notification = intent?.getParcelableExtra<Notification>(EXTRA_NOTIFICATION)
        if (id == -1 || notification == null) {
            if (currentId == -1) {
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (currentId != -1 && currentId != id) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, id, notification, type)
        }.isSuccess
        if (!started) {
            if (currentId == -1) {
                stopSelf()
            }
            return START_NOT_STICKY
        }
        currentId = id
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_NOTIFICATION_ID = "notification_id"
        private const val EXTRA_NOTIFICATION = "notification"

        private fun intent(context: Context, notificationId: Int, notification: Notification) =
            Intent(context, DownloadService::class.java)
                .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                .putExtra(EXTRA_NOTIFICATION, notification)

        /** Starts the service, or updates which notification it holds in the foreground. */
        fun show(context: Context, notificationId: Int, notification: Notification): Boolean =
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    intent(context, notificationId, notification),
                )
            }.isSuccess

        /** Promotes another download's notification while the service is already running. */
        fun promote(context: Context, notificationId: Int, notification: Notification): Boolean =
            runCatching {
                context.startService(intent(context, notificationId, notification)) != null
            }.isSuccess

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, DownloadService::class.java)) }
        }
    }
}
