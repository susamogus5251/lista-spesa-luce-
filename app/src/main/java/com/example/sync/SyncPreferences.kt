package com.example.sync

import android.content.Context
import com.example.model.BackgroundSyncConfig

class SyncPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getConfig(): BackgroundSyncConfig {
        return BackgroundSyncConfig(
            enabled = prefs.getBoolean(KEY_BG_ENABLED, true),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false),
            lastBackgroundSyncMillis = prefs.getLong(KEY_LAST_BG_SYNC, 0L).takeIf { it > 0L }
        )
    }

    fun isBackgroundSyncEnabled(): Boolean = prefs.getBoolean(KEY_BG_ENABLED, true)

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BG_ENABLED, enabled).apply()
    }

    fun isWifiOnly(): Boolean = prefs.getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(wifiOnly: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
    }

    fun recordBackgroundSyncSuccess(timestampMillis: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_BG_SYNC, timestampMillis).apply()
    }

    fun recordEfficiencySavings(skippedInc: Int = 0, bytesSavedInc: Long = 0L) {
        if (skippedInc <= 0 && bytesSavedInc <= 0L) return
        val currentSkipped = prefs.getInt(KEY_SKIPPED_SYNCS, 0)
        val currentSaved = prefs.getLong(KEY_BYTES_SAVED, 0L)
        prefs.edit()
            .putInt(KEY_SKIPPED_SYNCS, currentSkipped + skippedInc)
            .putLong(KEY_BYTES_SAVED, currentSaved + bytesSavedInc)
            .apply()
    }

    fun getSkippedNoChangeSyncs(): Int = prefs.getInt(KEY_SKIPPED_SYNCS, 0)

    fun getEstimatedBytesSaved(): Long = prefs.getLong(KEY_BYTES_SAVED, 0L)

    companion object {
        private const val PREFS_NAME = "spesavicino_sync_prefs"
        private const val KEY_BG_ENABLED = "bg_sync_enabled"
        private const val KEY_WIFI_ONLY = "bg_wifi_only"
        private const val KEY_LAST_BG_SYNC = "last_bg_sync_millis"
        private const val KEY_SKIPPED_SYNCS = "skipped_no_change_syncs"
        private const val KEY_BYTES_SAVED = "estimated_bytes_saved"
    }
}
