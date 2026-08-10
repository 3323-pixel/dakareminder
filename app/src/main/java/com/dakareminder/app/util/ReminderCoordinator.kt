package com.dakareminder.app.util

import android.content.Context

object ReminderCoordinator {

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

        val periodState = ReminderStateRepository.getPeriodState(context, periodIndex)
        val lastDismiss = ReminderStateRepository.getLastDismissTime(context)
        val lastDismissMinute = ReminderStateRepository.getLastDismissMinuteKey(context)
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

        val currentPeriodKey = ReminderStateRepository.periodKey(periodIndex)
        val intervalMillis = intervalMinutes * 60 * 1000L
        if (periodState.periodKey == currentPeriodKey && (nowMillis - periodState.lastRemindedAt) < intervalMillis) {
            return Decision(false, "${source}：${intervalMinutes}分钟内已提醒过 -> 跳过")
        }

        val (blocked, reason) = ReminderGate.shouldBlock(context, source)
        if (blocked) {
            return Decision(false, reason ?: "${source}锁定")
        }

        return Decision(true, "${source}：允许提醒")
    }

    suspend fun markTriggered(context: Context, periodIndex: Int, source: String = "unknown") {
        ReminderStateRepository.markPeriodTriggered(context, periodIndex, source)
    }
}
