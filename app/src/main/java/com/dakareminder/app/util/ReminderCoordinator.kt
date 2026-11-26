package com.dakareminder.app.util

import android.content.Context

object ReminderCoordinator {

    data class Decision(
        val shouldNotify: Boolean,
        val reason: String
    )

    internal fun computeDismissLockMillis(intervalMinutes: Int): Long {
        val safeMinutes = intervalMinutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        val intervalMillis = safeMinutes * 60_000L
        return minOf(2 * 60 * 1000L, (intervalMillis - FollowUpTiming.INTERVAL_SLACK_MS).coerceAtLeast(30_000L))
    }

    suspend fun evaluate(
        context: Context,
        source: String,
        periodIndex: Int,
        intervalMinutes: Int
    ): Decision {
        val safeIntervalMinutes = intervalMinutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        val nowMillis = System.currentTimeMillis()
        val nowMinuteKey = nowMillis / 60000L
        val lockMillis = computeDismissLockMillis(safeIntervalMinutes)

        val periodState = ReminderStateRepository.getPeriodState(context, periodIndex)
        val lastDismiss = ReminderStateRepository.getLastDismissTime(context)
        val lastDismissMinute = ReminderStateRepository.getLastDismissMinuteKey(context)
        if (safeIntervalMinutes >= 2 && lastDismissMinute > 0 && lastDismissMinute == nowMinuteKey) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(nowMillis)
                .atZone(java.time.ZoneId.systemDefault()).second)
            val reason = "同分钟内锁定 -> 跳过"
            DiagnosticsStore.recordLockRemaining("同分钟锁定: 剩余${remain}秒")
            return Decision(false, "${source}：$reason")
        }
        if (lastDismiss > 0 && (nowMillis - lastDismiss) < lockMillis) {
            val remain = ((lockMillis - (nowMillis - lastDismiss)) / 1000).coerceAtLeast(0)
            val lockSeconds = lockMillis / 1000L
            val reason = "关闭弹窗后${lockSeconds}秒内 -> 跳过"
            DiagnosticsStore.recordLockRemaining("关闭冷却锁定: 剩余${remain}秒")
            return Decision(false, "${source}：$reason")
        }

        val currentPeriodKey = ReminderStateRepository.periodKey(periodIndex)
        if (periodState.periodKey == currentPeriodKey &&
            FollowUpTiming.isStillInInterval(nowMillis, periodState.lastRemindedAt, safeIntervalMinutes)
        ) {
            return Decision(false, "${source}：${safeIntervalMinutes}分钟内已提醒过 -> 跳过")
        }

        val (blocked, reason) = ReminderGate.shouldBlock(context, source, safeIntervalMinutes)
        if (blocked) {
            return Decision(false, reason ?: "${source}锁定")
        }

        return Decision(true, "${source}：允许提醒")
    }

    suspend fun markTriggered(context: Context, periodIndex: Int, source: String = "unknown") {
        ReminderStateRepository.markPeriodTriggered(context, periodIndex, source)
    }
}
