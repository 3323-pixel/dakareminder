package com.example.dakav2.util

import android.content.Context
import com.example.dakav2.util.AppConstants

object ReminderGate {
    const val GLOBAL_TRIGGER_LOCK_MS = 60_000L
    private const val DISMISS_LOCK_MS = 2 * 60_000L

    data class Decision(
        val action: Action,
        val reason: String,
        val periodKey: String? = null
    ) {
        enum class Action {
            TRIGGER,
            SKIP_COMPLETED,
            SKIP_DISMISS_LOCK,
            SKIP_PERIOD_THROTTLE,
            SKIP_GLOBAL_LOCK
        }

        companion object {
            fun trigger(periodKey: String) = Decision(Action.TRIGGER, "允许提醒", periodKey)
            fun skipCompleted(periodKey: String) = Decision(Action.SKIP_COMPLETED, "当前时段已完成", periodKey)
            fun skipDismissLock(reason: String, periodKey: String) =
                Decision(Action.SKIP_DISMISS_LOCK, reason, periodKey)

            fun skipPeriodThrottle(reason: String, periodKey: String) =
                Decision(Action.SKIP_PERIOD_THROTTLE, reason, periodKey)

            fun skipGlobalLock(reason: String, periodKey: String? = null) =
                Decision(Action.SKIP_GLOBAL_LOCK, reason, periodKey)
        }
    }

    suspend fun evaluate(
        context: Context,
        periodIndex: Int,
        isPeriodCompleted: Boolean,
        intervalMinutes: Int,
        source: String
    ): Decision {
        val periodKey = buildPeriodKey(periodIndex)
        if (isPeriodCompleted) {
            return Decision.skipCompleted(periodKey)
        }

        val dismissDecision = checkDismissLock(context, periodKey)
        if (dismissDecision != null) {
            return dismissDecision
        }

        val intervalMillis = normalizeIntervalMinutes(intervalMinutes) * 60_000L
        return ReminderStateStore(context).tryAcquire(
            periodKey = periodKey,
            nowMillis = System.currentTimeMillis(),
            intervalMillis = intervalMillis,
            source = source
        )
    }

    fun markTriggered(context: Context) {
        SignCacheManager.init(context)
        SignCacheManager.saveLastAlarmTime(System.currentTimeMillis())
    }

    fun buildPeriodKey(periodIndex: Int, nowMillis: Long = System.currentTimeMillis()): String {
        val currentDate = java.time.Instant.ofEpochMilli(nowMillis)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDate()
            .toString()
        return "${currentDate}_${periodIndex}"
    }

    fun isSameMinute(firstMillis: Long, secondMillis: Long): Boolean {
        if (firstMillis <= 0L || secondMillis <= 0L) return false
        return (firstMillis / 60_000L) == (secondMillis / 60_000L)
    }

    fun secondsUntilNextMinute(nowMillis: Long): Long {
        val currentSecond = java.time.Instant.ofEpochMilli(nowMillis)
            .atZone(java.time.ZoneId.systemDefault())
            .second
        return (60 - currentSecond).toLong()
    }

    private fun checkDismissLock(context: Context, periodKey: String): Decision? {
        SignCacheManager.init(context)
        val nowMillis = System.currentTimeMillis()
        val lastDismiss = SignCacheManager.getLastDismissTime()
        val lastDismissMinute = SignCacheManager.getLastDismissMinuteKey()
        val nowMinute = nowMillis / 60_000L

        return when {
            lastDismissMinute > 0 && lastDismissMinute == nowMinute -> {
                val remain = secondsUntilNextMinute(nowMillis)
                Decision.skipDismissLock("关闭弹窗同分钟锁定: 剩余${remain}秒", periodKey)
            }

            lastDismiss > 0 && (nowMillis - lastDismiss) < DISMISS_LOCK_MS -> {
                val remain = ((DISMISS_LOCK_MS - (nowMillis - lastDismiss)) / 1000L).coerceAtLeast(0L)
                Decision.skipDismissLock("关闭弹窗后锁定: 剩余${remain}秒", periodKey)
            }

            else -> null
        }
    }

    private fun normalizeIntervalMinutes(intervalMinutes: Int): Int {
        return if (intervalMinutes < AppConstants.CHECK_INTERVAL_MINUTES) {
            AppConstants.CHECK_INTERVAL_MINUTES
        } else {
            intervalMinutes
        }
    }
}
