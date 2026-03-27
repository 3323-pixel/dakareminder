package com.example.dakav2.data

import android.content.Context
import com.example.dakav2.util.AppConstants
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

object SettingsCache {
    @Volatile private var guardianEnabled = false
    @Volatile private var checkIntervalMinutes = AppConstants.CHECK_INTERVAL_MINUTES
    @Volatile private var initialized = false

    suspend fun refresh(context: Context) {
        val repository = SettingsRepository(context)
        guardianEnabled = repository.guardianEnabled.first()
        val minutes = repository.checkIntervalMinutes.first()
        checkIntervalMinutes = minutes.coerceAtLeast(AppConstants.CHECK_INTERVAL_MINUTES)
        initialized = true
    }

    fun refreshBlocking(context: Context) {
        runBlocking {
            refresh(context)
        }
    }

    fun ensureInitialized(context: Context) {
        if (!initialized) {
            refreshBlocking(context)
        }
    }

    fun updateGuardianEnabled(enabled: Boolean) {
        guardianEnabled = enabled
        initialized = true
    }

    fun updateCheckIntervalMinutes(minutes: Int) {
        checkIntervalMinutes = minutes.coerceAtLeast(AppConstants.CHECK_INTERVAL_MINUTES)
        initialized = true
    }

    fun isGuardianEnabled(): Boolean = guardianEnabled

    fun getCheckIntervalMinutes(): Int = checkIntervalMinutes
}
