package com.dakareminder.app.util

import android.content.Context

object ReminderGate {
    private const val MIN_INTERVAL_MS = 60_000L // 同分钟锁定

    suspend fun shouldBlock(context: Context, source: String): Pair<Boolean, String?> {
        val now = System.currentTimeMillis()
        val lastAlarm = ReminderStateRepository.getLastAlarmTime(context)
        val lastAlarmMinute = ReminderStateRepository.getLastAlarmMinuteKey(context)
        val nowMinute = now / 60000L
        if (lastAlarmMinute > 0 && lastAlarmMinute == nowMinute) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).second)
            return Pair(true, "同分钟锁定($source): 剩余${remain}秒")
        }
        if (lastAlarm > 0 && (now - lastAlarm) < MIN_INTERVAL_MS) {
            val remain = ((MIN_INTERVAL_MS - (now - lastAlarm)) / 1000).coerceAtLeast(0)
            return Pair(true, "60秒锁定($source): 剩余${remain}秒")
        }
        return Pair(false, null)
    }
}
