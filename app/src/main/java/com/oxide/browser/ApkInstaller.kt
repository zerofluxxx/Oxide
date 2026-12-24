package com.oxide.browser

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import java.io.IOException

/** Streams a downloaded APK into a PackageInstaller session and launches the system prompt. */
object ApkInstaller {

    const val ACTION_INSTALL_RESULT = "com.oxide.browser.action.APK_INSTALL_RESULT"
    private const val TAG = "ApkInstaller"

    fun install(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        val installer = appContext.packageManager.packageInstaller
        val resolver = appContext.contentResolver
        Thread {
            var sessionId = -1
            try {
                val size = resolveSize(appContext, uri)
                if (size <= 0L) {
                    throw IOException("Unknown APK size")
                }
                val params = PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL,
                ).apply {
                    setSize(size)
                }
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    val input = resolver.openInputStream(uri)
                        ?: throw IOException("Cannot open APK")
                    input.use { source ->
                        session.openWrite("base.apk", 0, size).use { output ->
                            source.copyTo(output)
                            session.fsync(output)
                        }
                    }
                    val result = Intent(appContext, ApkInstallReceiver::class.java)
                        .setAction(ACTION_INSTALL_RESULT)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            PendingIntent.FLAG_MUTABLE
                        } else {
                            0
                        }
                    val pending = PendingIntent.getBroadcast(
                        appContext,
                        sessionId.toInt(),
                        result,
                        flags,
                    )
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                if (sessionId != -1) {
                    runCatching { installer.abandonSession(sessionId) }
                }
                Log.e(TAG, "Could not start package installer", e)
            }
        }.start()
    }

    private fun resolveSize(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                val size = cursor.getLong(0)
                if (size > 0L) {
                    return size
                }
            }
        }
        return resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    }
}

/** Receives the PackageInstaller status and launches the confirmation dialog when needed. */
class ApkInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE) !=
            PackageInstaller.STATUS_PENDING_USER_ACTION
        ) {
            return
        }
        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        } ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(confirm) }
    }
}
