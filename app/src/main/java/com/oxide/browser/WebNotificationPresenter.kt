package com.oxide.browser

import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate

/**
 * Displays web notifications that GeckoView has already been granted through
 * the site-permission settings. Private-browsing notifications are dropped so
 * nothing from a private tab ends up on the lock screen.
 */
class WebNotificationPresenter(private val context: Context) : WebNotificationDelegate {

    private val manager: NotificationManager? =
        context.getSystemService(NotificationManager::class.java)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notification_channel_description)
            }
            manager.createNotificationChannel(channel)
        }
    }

    override fun onShowNotification(notification: WebNotification) {
        if (notification.privateBrowsing) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = manager ?: return

        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = notification.title?.takeIf { it.isNotBlank() } ?: notification.origin.orEmpty()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_globe)
            .setContentTitle(title)
            .setContentText(notification.text.orEmpty())
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setSilent(notification.silent)
        manager.notify(notificationId(notification), builder.build())
        notification.show()
    }

    override fun onCloseNotification(notification: WebNotification) {
        manager?.cancel(notificationId(notification))
    }

    private fun notificationId(notification: WebNotification): Int =
        (notification.origin + "|" + notification.tag).hashCode()

    private companion object {
        const val CHANNEL_ID = "oxide_web_notifications"
    }
}
