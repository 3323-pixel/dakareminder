package com.example.dakav2.util

import android.content.Context
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import com.example.dakav2.service.jobDataStore
import kotlinx.coroutines.flow.first

object ReminderCoordinator {

    private val LAST_NOTIFIED_PERIOD_KEY = stringPreferencesKey("last_notified_period")
    private val LAST_NOTIFIED_TIME_KEY = longPreferencesKey("last_notified_time")

    data class Decision(
        val shouldNotify: Boolean,
        val reason: String
    )

    suspend fun evaluate(
        context: Context,
        source: String,
        periodIndex: Int,
        intervalMinutes: Int
    ): Decision {
        val nowMillis = System.currentTimeMillis()
        val nowMinuteKey = nowMillis / 60000L
        val lockMillis = 2 * 60 * 1000L

        SignCacheManager.init(context)
        val lastDismiss = SignCacheManager.getLastDismissTime()
        val lastDismissMinute = SignCacheManager.getLastDismissMinuteKey()
        if (lastDismissMinute > 0 && lastDismissMinute == nowMinuteKey) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(nowMillis)
                .atZone(java.time.ZoneId.systemDefault()).second)
            val reason = "同分钟内锁定 -> 跳过"
            DiagnosticsStore.recordLockRemaining("同分钟锁定: 剩余${remain}秒")
            return Decision(false, "${source}：$reason")
        }
        if (lastDismiss > 0 && (nowMillis - lastDismiss) < lockMillis) {
            val remain = ((lockMillis - (nowMillis - lastDismiss)) / 1000).coerceAtLeast(0)
            val reason = "关闭弹窗后2分钟内 -> 跳过"
            DiagnosticsStore.recordLockRemaining("2分钟锁定: 剩余${remain}秒")
            return Decision(false, "${source}：$reason")
        }

        val prefs = context.jobDataStore.data.first()
        val currentPeriodKey = "${java.time.LocalDate.now()}_${periodIndex}"
        val lastNotifiedPeriod = prefs[LAST_NOTIFIED_PERIOD_KEY] ?: ""
        val lastNotifiedTime = prefs[LAST_NOTIFIED_TIME_KEY] ?: 0L
        val intervalMillis = intervalMinutes * 60 * 1000L
        if (lastNotifiedPeriod == currentPeriodKey && (nowMillis - lastNotifiedTime) < intervalMillis) {
            return Decision(false, "${source}：${intervalMinutes}分钟内已提醒过 -> 跳过")
        }

        val (blocked, reason) = ReminderGate.shouldBlock(context, source)
        if (blocked) {
            return Decision(false, reason ?: "${source}锁定")
        }

        return Decision(true, "${source}：允许提醒")
    }

    suspend fun markTriggered(context: Context, periodIndex: Int) {
        val now = System.currentTimeMillis()
        ReminderGate.markTriggered(context)
        val currentPeriodKey = "${java.time.LocalDate.now()}_${periodIndex}"
        context.jobDataStore.edit { prefs ->
            prefs[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
            prefs[LAST_NOTIFIED_TIME_KEY] = now
        }
    }
}
