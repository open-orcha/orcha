package io.openorcha.mobile.alerts

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * The background check. Android picks the exact time; 15 minutes is its shortest interval.
 * It asks for no network condition: Android's "connected" means the internet, and a project can
 * be on a local network without it. A check that reaches nothing changes nothing.
 */
internal class AlertCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        NeedsYouAlerts(applicationContext).check()
        return Result.success()
    }

    companion object {
        internal const val NAME = "needs-you-alerts"
        private const val MINUTES = 15L

        /** Safe to call again: a schedule that exists keeps its time. */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AlertCheckWorker>(MINUTES, TimeUnit.MINUTES)
                    .setInitialDelay(MINUTES, TimeUnit.MINUTES)
                    .build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
