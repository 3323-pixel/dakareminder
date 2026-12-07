package com.dakareminder.app.data

import android.content.Context
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.CheckInRuleConfig
import kotlinx.coroutines.flow.first

object SettingsCache {
    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var guardianEnabled: Boolean = false

    @Volatile
    private var checkIntervalMinutes: Int = AppConstants.CHECK_INTERVAL_MINUTES

    @Volatile
    private var checkInRuleConfig: CheckInRuleConfig = CheckInRuleConfig()

    suspend fun refresh(context: Context) {
        val repo = SettingsRepository(context)
        guardianEnabled = repo.guardianEnabled.first()
        checkIntervalMinutes = repo.checkIntervalMinutes.first()
            .coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        checkInRuleConfig = repo.getCheckInRuleConfigOnce()
        ManualSignManager(context).refreshRuntimeCache()
        initialized = true
    }

    fun updateGuardianEnabled(enabled: Boolean) {
        guardianEnabled = enabled
    }

    fun updateCheckIntervalMinutes(minutes: Int) {
        checkIntervalMinutes = minutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
    }

    fun updateCheckInRuleConfig(config: CheckInRuleConfig) {
        checkInRuleConfig = config.sanitized()
    }

    fun isGuardianEnabled(): Boolean = guardianEnabled

    fun getCheckIntervalMinutes(): Int = checkIntervalMinutes

    fun getCheckInRuleConfig(): CheckInRuleConfig = checkInRuleConfig

    fun isInitialized(): Boolean = initialized
}
