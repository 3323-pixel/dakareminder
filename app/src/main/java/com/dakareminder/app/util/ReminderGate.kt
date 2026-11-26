package com.dakareminder.app.util

import android.content.Context

object ReminderGate {
    private const val MIN_INTERVAL_MS = 60_000L // 同分钟防重基准

    internal fun computeGateWindowMs(intervalMinutes: Int): Long {
        val safeMinutes = intervalMinutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        val intervalMillis = safeMinutes * 60_000L
        return minOf(MIN_INTERVAL_MS, (intervalMillis - FollowUpTiming.INTERVAL_SLACK_MS).coerceAtLeast(30_000L))
    }

    suspend fun shouldBlock(
        context: Context,
        source: String,
        intervalMinutes: Int = AppConstants.DEFAULT_CHECK_INTERVAL_MINUTES
    ): Pair<Boolean, String?> {
        val safeMinutes = intervalMinutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        val now = System.currentTimeMillis()
        val lastAlarm = ReminderStateRepository.getLastAlarmTime(context)
        val lastAlarmMinute = ReminderStateRepository.getLastAlarmMinuteKey(context)
        val nowMinute = now / 60000L
        if (safeMinutes >= 2 && lastAlarmMinute > 0 && lastAlarmMinute == nowMinute) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).second)
            return Pair(true, "同分钟锁定($source): 剩余${remain}秒")
        }
        val gateWindowMs = computeGateWindowMs(safeMinutes)
        if (lastAlarm > 0 && (now - lastAlarm) < gateWindowMs) {
            val remain = ((gateWindowMs - (now - lastAlarm)) / 1000).coerceAtLeast(0)
            return Pair(true, "${gateWindowMs / 1000}秒锁定($source): 剩余${remain}秒")
        }
        return Pair(false, null)
    }
}
