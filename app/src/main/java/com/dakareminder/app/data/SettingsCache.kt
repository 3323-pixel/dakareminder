package com.dakareminder.app.data

import android.content.Context
import com.dakareminder.app.util.AppConstants
import kotlinx.coroutines.flow.first

object SettingsCache {
    @Volatile private var guardianEnabled = false
    @Volatile private var checkIntervalMinutes = AppConstants.CHECK_INTERVAL_MINUTES
    @Volatile private var initialized = false

    suspend fun refresh(context: Context) {
        val repository = SettingsRepository(context)
        guardianEnabled = repository.guardianEnabled.first()
        val minutes = repository.checkIntervalMinutes.first()
        checkIntervalMinutes = minutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        initialized = true
    }

    fun updateGuardianEnabled(enabled: Boolean) {
        guardianEnabled = enabled
        initialized = true
    }

    fun updateCheckIntervalMinutes(minutes: Int) {
        checkIntervalMinutes = minutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        initialized = true
    }

    fun isGuardianEnabled(): Boolean = guardianEnabled

    fun getCheckIntervalMinutes(): Int = checkIntervalMinutes

    fun isInitialized(): Boolean = initialized
}
