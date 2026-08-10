package com.dakareminder.app.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.util.UUID

private val Context.reminderStateDataStore: DataStore<Preferences> by preferencesDataStore(name = "reminder_state")

object ReminderStateRepository {

    private val LAST_ALARM_TIME = longPreferencesKey("global_last_alarm_time")
    private val LAST_ALARM_MINUTE = longPreferencesKey("global_last_alarm_minute")
    private val LAST_DISMISS_TIME = longPreferencesKey("global_last_dismiss_time")
    private val LAST_DISMISS_MINUTE = longPreferencesKey("global_last_dismiss_minute")

    private val ACTIVE_SESSION_ID = stringPreferencesKey("active_session_id")
    private val ACTIVE_SESSION_TYPE = stringPreferencesKey("active_session_type")
    private val ACTIVE_PERIOD_KEY = stringPreferencesKey("active_period_key")
    private val ACTIVE_REMINDER_ID = stringPreferencesKey("active_reminder_id")
    private val ACTIVE_SOURCE = stringPreferencesKey("active_source")
    private val ACTIVE_STARTED_AT = longPreferencesKey("active_started_at")

    data class ActiveSession(
        val id: String,
        val type: String,
        val periodKey: String,
        val reminderId: String,
        val source: String,
        val startedAt: Long
    )

    data class PeriodState(
        val periodKey: String,
        val lastRemindedAt: Long,
        val lastDismissedAt: Long,
        val lastCompletedAt: Long,
        val nextFollowUpAt: Long
    )

    private fun lastRemindedKey(periodKey: String) = longPreferencesKey("period_${periodKey}_last_reminded")
    private fun lastDismissedKey(periodKey: String) = longPreferencesKey("period_${periodKey}_last_dismissed")
    private fun lastCompletedKey(periodKey: String) = longPreferencesKey("period_${periodKey}_last_completed")
    private fun nextFollowUpKey(periodKey: String) = longPreferencesKey("period_${periodKey}_next_follow_up")
    private fun scheduleStateKey(reminderId: String) = stringPreferencesKey("schedule_${reminderId}_state")
    private fun scheduleLastAlertKey(reminderId: String) = longPreferencesKey("schedule_${reminderId}_last_alert")
    private fun scheduleSnoozeUntilKey(reminderId: String) = longPreferencesKey("schedule_${reminderId}_snooze_until")
    private fun scheduleCompletedKey(reminderId: String) = longPreferencesKey("schedule_${reminderId}_completed_at")

    fun periodKey(periodIndex: Int, date: LocalDate = LocalDate.now()): String = "${date}_$periodIndex"

    suspend fun getLastAlarmTime(context: Context): Long {
        return context.reminderStateDataStore.data.first()[LAST_ALARM_TIME] ?: 0L
    }

    suspend fun getLastAlarmMinuteKey(context: Context): Long {
        return context.reminderStateDataStore.data.first()[LAST_ALARM_MINUTE] ?: 0L
    }

    suspend fun getLastDismissTime(context: Context): Long {
        return context.reminderStateDataStore.data.first()[LAST_DISMISS_TIME] ?: 0L
    }

    suspend fun getLastDismissMinuteKey(context: Context): Long {
        return context.reminderStateDataStore.data.first()[LAST_DISMISS_MINUTE] ?: 0L
    }

    suspend fun getPeriodState(context: Context, periodIndex: Int): PeriodState {
        val prefs = context.reminderStateDataStore.data.first()
        val key = periodKey(periodIndex)
        return PeriodState(
            periodKey = key,
            lastRemindedAt = prefs[lastRemindedKey(key)] ?: 0L,
            lastDismissedAt = prefs[lastDismissedKey(key)] ?: 0L,
            lastCompletedAt = prefs[lastCompletedKey(key)] ?: 0L,
            nextFollowUpAt = prefs[nextFollowUpKey(key)] ?: 0L
        )
    }

    suspend fun getActiveSession(context: Context): ActiveSession? {
        val prefs = context.reminderStateDataStore.data.first()
        val id = prefs[ACTIVE_SESSION_ID] ?: return null
        return ActiveSession(
            id = id,
            type = prefs[ACTIVE_SESSION_TYPE] ?: "PERIOD",
            periodKey = prefs[ACTIVE_PERIOD_KEY] ?: "",
            reminderId = prefs[ACTIVE_REMINDER_ID] ?: "",
            source = prefs[ACTIVE_SOURCE] ?: "",
            startedAt = prefs[ACTIVE_STARTED_AT] ?: 0L
        )
    }

    suspend fun markPeriodTriggered(context: Context, periodIndex: Int, source: String) {
        val now = System.currentTimeMillis()
        val periodKey = periodKey(periodIndex)
        context.reminderStateDataStore.edit { prefs ->
            prefs[LAST_ALARM_TIME] = now
            prefs[LAST_ALARM_MINUTE] = now / 60000L
            prefs[lastRemindedKey(periodKey)] = now
            prefs[ACTIVE_SESSION_ID] = UUID.randomUUID().toString()
            prefs[ACTIVE_SESSION_TYPE] = "PERIOD"
            prefs[ACTIVE_PERIOD_KEY] = periodKey
            prefs[ACTIVE_REMINDER_ID] = ""
            prefs[ACTIVE_SOURCE] = source
            prefs[ACTIVE_STARTED_AT] = now
        }
    }

    suspend fun markPeriodDismissed(context: Context, periodKey: String? = null) {
        val now = System.currentTimeMillis()
        val active = getActiveSession(context)
        val targetPeriodKey = periodKey ?: active?.periodKey.orEmpty()
        context.reminderStateDataStore.edit { prefs ->
            prefs[LAST_DISMISS_TIME] = now
            prefs[LAST_DISMISS_MINUTE] = now / 60000L
            if (targetPeriodKey.isNotBlank()) {
                prefs[lastDismissedKey(targetPeriodKey)] = now
            }
            prefs.remove(ACTIVE_SESSION_ID)
            prefs.remove(ACTIVE_SESSION_TYPE)
            prefs.remove(ACTIVE_PERIOD_KEY)
            prefs.remove(ACTIVE_REMINDER_ID)
            prefs.remove(ACTIVE_SOURCE)
            prefs.remove(ACTIVE_STARTED_AT)
        }
    }

    suspend fun clearActiveSession(context: Context) {
        context.reminderStateDataStore.edit { prefs ->
            prefs.remove(ACTIVE_SESSION_ID)
            prefs.remove(ACTIVE_SESSION_TYPE)
            prefs.remove(ACTIVE_PERIOD_KEY)
            prefs.remove(ACTIVE_REMINDER_ID)
            prefs.remove(ACTIVE_SOURCE)
            prefs.remove(ACTIVE_STARTED_AT)
        }
    }

    suspend fun markPeriodCompleted(context: Context, periodIndex: Int) {
        val now = System.currentTimeMillis()
        val periodKey = periodKey(periodIndex)
        context.reminderStateDataStore.edit { prefs ->
            prefs[lastCompletedKey(periodKey)] = now
            if ((prefs[ACTIVE_PERIOD_KEY] ?: "") == periodKey) {
                prefs.remove(ACTIVE_SESSION_ID)
                prefs.remove(ACTIVE_SESSION_TYPE)
                prefs.remove(ACTIVE_PERIOD_KEY)
                prefs.remove(ACTIVE_REMINDER_ID)
                prefs.remove(ACTIVE_SOURCE)
                prefs.remove(ACTIVE_STARTED_AT)
            }
        }
    }

    suspend fun recordNextFollowUp(context: Context, periodIndex: Int, triggerAtMillis: Long) {
        val periodKey = periodKey(periodIndex)
        context.reminderStateDataStore.edit { prefs ->
            prefs[nextFollowUpKey(periodKey)] = triggerAtMillis
        }
    }

    suspend fun clearNextFollowUp(context: Context, periodIndex: Int) {
        val periodKey = periodKey(periodIndex)
        context.reminderStateDataStore.edit { prefs ->
            prefs.remove(nextFollowUpKey(periodKey))
        }
    }

    suspend fun markScheduleTriggered(context: Context, reminderId: String, source: String = "Schedule") {
        val now = System.currentTimeMillis()
        context.reminderStateDataStore.edit { prefs ->
            prefs[LAST_ALARM_TIME] = now
            prefs[LAST_ALARM_MINUTE] = now / 60000L
            prefs[scheduleStateKey(reminderId)] = "ALERTING"
            prefs[scheduleLastAlertKey(reminderId)] = now
            prefs[ACTIVE_SESSION_ID] = UUID.randomUUID().toString()
            prefs[ACTIVE_SESSION_TYPE] = "SCHEDULE"
            prefs[ACTIVE_PERIOD_KEY] = ""
            prefs[ACTIVE_REMINDER_ID] = reminderId
            prefs[ACTIVE_SOURCE] = source
            prefs[ACTIVE_STARTED_AT] = now
        }
    }

    suspend fun markScheduleSnoozed(context: Context, reminderId: String, snoozeUntilMillis: Long) {
        context.reminderStateDataStore.edit { prefs ->
            prefs[scheduleStateKey(reminderId)] = "SNOOZED"
            prefs[scheduleSnoozeUntilKey(reminderId)] = snoozeUntilMillis
            if ((prefs[ACTIVE_REMINDER_ID] ?: "") == reminderId) {
                prefs.remove(ACTIVE_SESSION_ID)
                prefs.remove(ACTIVE_SESSION_TYPE)
                prefs.remove(ACTIVE_PERIOD_KEY)
                prefs.remove(ACTIVE_REMINDER_ID)
                prefs.remove(ACTIVE_SOURCE)
                prefs.remove(ACTIVE_STARTED_AT)
            }
        }
    }


    suspend fun getActiveSessionSummary(context: Context): String {
        val active = getActiveSession(context) ?: return "无"
        return when (active.type) {
            "PERIOD" -> "${active.type} ${active.periodKey} source=${active.source}"
            "SCHEDULE" -> "${active.type} ${active.reminderId} source=${active.source}"
            else -> "${active.type} source=${active.source}"
        }
    }

    suspend fun getPeriodStateSummary(context: Context, periodIndex: Int): String {
        val state = getPeriodState(context, periodIndex)
        return "lastReminded=${state.lastRemindedAt}, lastDismissed=${state.lastDismissedAt}, lastCompleted=${state.lastCompletedAt}, nextFollowUp=${state.nextFollowUpAt}"
    }

    suspend fun markScheduleCompleted(context: Context, reminderId: String) {
        val now = System.currentTimeMillis()
        context.reminderStateDataStore.edit { prefs ->
            prefs[scheduleStateKey(reminderId)] = "COMPLETED"
            prefs[scheduleCompletedKey(reminderId)] = now
            prefs.remove(scheduleSnoozeUntilKey(reminderId))
            if ((prefs[ACTIVE_REMINDER_ID] ?: "") == reminderId) {
                prefs.remove(ACTIVE_SESSION_ID)
                prefs.remove(ACTIVE_SESSION_TYPE)
                prefs.remove(ACTIVE_PERIOD_KEY)
                prefs.remove(ACTIVE_REMINDER_ID)
                prefs.remove(ACTIVE_SOURCE)
                prefs.remove(ACTIVE_STARTED_AT)
            }
        }
    }
}
