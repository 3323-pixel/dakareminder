package com.example.dakav2.util

import android.content.Context

object ReminderGate {
    private const val MIN_INTERVAL_MS = 60_000L // 同分钟锁定

    fun shouldBlock(context: Context, source: String): Pair<Boolean, String?> {
        SignCacheManager.init(context)
        val now = System.currentTimeMillis()
        val lastAlarm = SignCacheManager.getLastAlarmTime()
        val lastAlarmMinute = SignCacheManager.getLastAlarmMinuteKey()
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

    fun markTriggered(context: Context) {
        SignCacheManager.init(context)
        SignCacheManager.saveLastAlarmTime(System.currentTimeMillis())
    }
}
