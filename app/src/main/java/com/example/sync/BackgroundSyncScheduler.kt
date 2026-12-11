package com.example.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object BackgroundSyncScheduler {

    const val UNIQUE_PERIODIC_WORK = "spesavicino_bg_periodic_sync"
    const val UNIQUE_DEFERRED_WORK = "spesavicino_bg_deferred_sync"

    fun buildConstraints(wifiOnly: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

    fun syncScheduleWithPreferences(context: Context) {
        val prefs = SyncPreferences(context)
        if (!prefs.isBackgroundSyncEnabled()) {
            cancelAll(context)
            return
        }
        schedulePeriodicSync(context, prefs.isWifiOnly(), replaceExisting = true)
    }

    fun schedulePeriodicSync(
        context: Context,
        wifiOnly: Boolean = SyncPreferences(context).isWifiOnly(),
        replaceExisting: Boolean = false
    ) {
        val workManager = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
        val request = PeriodicWorkRequestBuilder<BackgroundSyncWorker>(
            15, TimeUnit.MINUTES,
            5, TimeUnit.MINUTES
        )
            .setConstraints(buildConstraints(wifiOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK,
            if (replaceExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun scheduleDeferredPendingSync(context: Context) {
        val prefs = SyncPreferences(context)
        if (!prefs.isBackgroundSyncEnabled()) return
        val workManager = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
        val request = OneTimeWorkRequestBuilder<BackgroundSyncWorker>()
            .setConstraints(buildConstraints(prefs.isWifiOnly()))
            .setInitialDelay(10, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
            .build()

        workManager.enqueueUniqueWork(
            UNIQUE_DEFERRED_WORK,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelAll(context: Context) {
        val workManager = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
        workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
        workManager.cancelUniqueWork(UNIQUE_DEFERRED_WORK)
    }
}
