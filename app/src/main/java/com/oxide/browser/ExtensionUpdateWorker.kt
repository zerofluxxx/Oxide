package com.oxide.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Once-a-day extension update check while the device has a network. */
class ExtensionUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val app = applicationContext as? OxideApplication ?: return Result.success()
        val done = CountDownLatch(1)
        var failed = 0
        Handler(Looper.getMainLooper()).post {
            try {
                app.extensions.updateAll { _, count ->
                    failed = count
                    done.countDown()
                }
            } catch (_: Exception) {
                failed = 1
                done.countDown()
            }
        }
        return if (extensionUpdateSucceeded(done.await(9, TimeUnit.MINUTES), failed)) {
            Result.success()
        } else Result.retry()
    }

    companion object {
        private const val UNIQUE_NAME = "oxide-extension-updates"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ExtensionUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}

internal fun extensionUpdateSucceeded(completed: Boolean, failed: Int): Boolean =
    completed && failed == 0
