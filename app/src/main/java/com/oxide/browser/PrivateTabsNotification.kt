package com.oxide.browser

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Ongoing "private tabs open" notification. Tapping it closes the private tabs. */
object PrivateTabsNotification {

    const val ACTION_CLOSE_PRIVATE_TABS = "com.oxide.browser.action.CLOSE_PRIVATE_TABS"

    private const val CHANNEL_ID = "oxide_private_tabs"
    private const val NOTIFICATION_ID = 1500

    fun show(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(context, manager)

        val closeIntent = Intent(context, PrivateTabsActionReceiver::class.java).apply {
            action = ACTION_CLOSE_PRIVATE_TABS
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID,
            closeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mask)
            .setContentTitle(context.getString(R.string.private_tabs_notification_title))
            .setContentText(context.getString(R.string.private_tabs_notification_text))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    private fun ensureChannel(context: Context, manager: NotificationManager) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.private_tabs_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.private_tabs_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}

/** Closes any open private tabs without bringing Oxide to the foreground. */
class PrivateTabsActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PrivateTabsNotification.ACTION_CLOSE_PRIVATE_TABS) {
            return
        }
        PrivateTabsNotification.cancel(context)
        (context.applicationContext as? OxideApplication)?.closePrivateTabs?.invoke()
    }
}
