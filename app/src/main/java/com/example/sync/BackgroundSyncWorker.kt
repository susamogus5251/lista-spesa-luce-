package com.example.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import com.example.data.local.LocalFamilyRepository
import com.example.data.remote.CloudFamilyRepository
import com.example.notifications.FamilyNotificationHelper
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.auth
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
            val firebaseReady = runCatching {
                FirebaseApp.getApps(applicationContext).isNotEmpty()
            }.getOrDefault(false)

            if (firebaseReady && Firebase.auth.currentUser != null) {
                val cloudRepo = CloudFamilyRepository(applicationContext)
                val snapshot = withTimeoutOrNull(WORKER_TIMEOUT_MS) {
                    cloudRepo.fetchRemoteFamilySnapshotOnce(familyId).getOrNull()
                }
                if (snapshot != null) {
                    val events = repository.mergeRemoteSnapshot(snapshot, profile.profileId)
                    events.addedItems.firstOrNull()?.let { added ->
                        notificationHelper.notifyFamilyChange(
                            "${added.addedByName} ha aggiunto un articolo",
                            "${added.name} (${added.quantity} ${added.unit})",
                            "add_${added.id}"
                        )
                    }
                    events.checkedItems.firstOrNull()?.let { checked ->
                        val actor = checked.checkedByName ?: "Un familiare"
                        notificationHelper.notifyFamilyChange(
                            "$actor ha spuntato un articolo",
                            "${checked.name} (${checked.quantity} ${checked.unit})",
                            "chk_${checked.id}_true"
                        )
                    }
                }
            }

            prefs.recordBackgroundSyncSuccess()
            Log.d(TAG, "Cloud background sync completed for family=$familyId")
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Background sync encountered transient error", e)
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
