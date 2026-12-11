package com.example.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import com.example.data.local.LocalFamilyRepository
import com.example.notifications.FamilyNotificationHelper
import com.example.p2p.PeerToPeerSyncManager
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "BackgroundSyncWorker"
private const val WORKER_TIMEOUT_MS = 12_000L

class BackgroundSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = SyncPreferences(applicationContext)
        if (!prefs.isBackgroundSyncEnabled()) {
            return Result.success()
        }

        val db = AppDatabase.getInstance(applicationContext)
        val repository = LocalFamilyRepository(db)
        val profile = repository.getActiveProfile() ?: return Result.success()
        val familyId = profile.activeFamilyId ?: return Result.success()
        val notificationHelper = FamilyNotificationHelper(applicationContext)

        return try {
            val syncedCount = withTimeoutOrNull(WORKER_TIMEOUT_MS) {
                PeerToPeerSyncManager.runHeadlessBackgroundSync(
                    context = applicationContext,
                    repository = repository,
                    notificationHelper = notificationHelper,
                    profile = profile,
                    familyId = familyId
                )
            } ?: 0

            prefs.recordBackgroundSyncSuccess()
            Log.d(TAG, "Low-power background sync completed with $syncedCount peer(s)")
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Background sync encountered transient error", e)
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
