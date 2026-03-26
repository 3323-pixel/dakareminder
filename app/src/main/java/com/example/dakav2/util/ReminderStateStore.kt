package com.example.dakav2.util

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

private val Context.reminderStateDataStore by preferencesDataStore(name = "reminder_state")

class ReminderStateStore(private val context: Context) {

    private companion object {
        private val LAST_NOTIFIED_PERIOD_KEY = stringPreferencesKey("last_notified_period")
        private val LAST_NOTIFIED_TIME_KEY = longPreferencesKey("last_notified_time")
        private val LAST_TRIGGERED_TIME_KEY = longPreferencesKey("last_triggered_time")
        private val LAST_TRIGGERED_SOURCE_KEY = stringPreferencesKey("last_triggered_source")
    }

    suspend fun tryAcquire(
        periodKey: String,
        nowMillis: Long,
        intervalMillis: Long,
        source: String
    ): ReminderGate.Decision {
        var decision: ReminderGate.Decision = ReminderGate.Decision.skipGlobalLock("状态未初始化")

        context.reminderStateDataStore.edit { prefs ->
            val lastNotifiedPeriod = prefs[LAST_NOTIFIED_PERIOD_KEY] ?: ""
            val lastNotifiedTime = prefs[LAST_NOTIFIED_TIME_KEY] ?: 0L
            val lastTriggeredTime = prefs[LAST_TRIGGERED_TIME_KEY] ?: 0L

            decision = when {
                lastNotifiedPeriod == periodKey &&
                    lastNotifiedTime > 0 &&
                    (nowMillis - lastNotifiedTime) < intervalMillis -> {
                    val remain = ((intervalMillis - (nowMillis - lastNotifiedTime)) / 1000L).coerceAtLeast(0L)
                    ReminderGate.Decision.skipPeriodThrottle("同一时段节流: 剩余${remain}秒", periodKey)
                }

                ReminderGate.isSameMinute(lastTriggeredTime, nowMillis) -> {
                    val remain = ReminderGate.secondsUntilNextMinute(nowMillis)
                    ReminderGate.Decision.skipGlobalLock("同分钟全局锁定: 剩余${remain}秒", periodKey)
                }

                lastTriggeredTime > 0 &&
                    (nowMillis - lastTriggeredTime) < ReminderGate.GLOBAL_TRIGGER_LOCK_MS -> {
                    val remain = ((ReminderGate.GLOBAL_TRIGGER_LOCK_MS - (nowMillis - lastTriggeredTime)) / 1000L)
                        .coerceAtLeast(0L)
                    ReminderGate.Decision.skipGlobalLock("全局提醒锁定: 剩余${remain}秒", periodKey)
                }

                else -> {
                    prefs[LAST_NOTIFIED_PERIOD_KEY] = periodKey
                    prefs[LAST_NOTIFIED_TIME_KEY] = nowMillis
                    prefs[LAST_TRIGGERED_TIME_KEY] = nowMillis
                    prefs[LAST_TRIGGERED_SOURCE_KEY] = source
                    ReminderGate.Decision.trigger(periodKey)
                }
            }
        }

        return decision
    }
}
