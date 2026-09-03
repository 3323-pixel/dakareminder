package com.dakareminder.app.util

/**
 * 时段内补提醒的时间计算。
 * 不能把触发时刻削到整分，否则会比间隔略早，被闸门判成「刚提醒过」而跳过一整轮。
 */
object FollowUpTiming {
    const val INTERVAL_SLACK_MS = 15_000L

    fun isStillInInterval(
        nowMillis: Long,
        lastRemindedAt: Long,
        intervalMinutes: Int,
        slackMillis: Long = INTERVAL_SLACK_MS
    ): Boolean {
        if (lastRemindedAt <= 0L) return false
        val intervalMillis = intervalMinutes * 60L * 1000L
        val threshold = (intervalMillis - slackMillis).coerceAtLeast(0L)
        return (nowMillis - lastRemindedAt) < threshold
    }

    fun nextTriggerMillis(
        nowMillis: Long,
        intervalMinutes: Int,
        lastRemindedAt: Long = 0L
    ): Long {
        val intervalMillis = intervalMinutes * 60L * 1000L
        if (lastRemindedAt > 0L) {
            val fromLast = lastRemindedAt + intervalMillis
            if (fromLast > nowMillis) return fromLast
        }
        return nowMillis + intervalMillis
    }

    fun restoreTriggerMillis(
        nowMillis: Long,
        savedTriggerMillis: Long,
        periodEndMillis: Long
    ): Long {
        if (savedTriggerMillis <= nowMillis) return -1L
        if (savedTriggerMillis > periodEndMillis) return -1L
        return savedTriggerMillis
    }

    fun missedFollowUpRetryMillis(
        nowMillis: Long,
        savedTriggerMillis: Long,
        periodEndMillis: Long
    ): Long {
        if (savedTriggerMillis <= 0L) return -1L
        if (savedTriggerMillis >= nowMillis) return -1L
        if (nowMillis >= periodEndMillis) return -1L
        return nowMillis + 5_000L
    }
}
