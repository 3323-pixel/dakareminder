package com.dakareminder.app.util

import java.time.Duration
import java.time.LocalTime

object ReminderCountdown {

    fun calculateNextReminderText(
        currentTime: LocalTime,
        allCount: Int,
        signCount: Int,
        completed: BooleanArray,
        periods: List<SignChecker.TimePeriod>,
        checkIntervalMinutes: Int
    ): String {
        if (signCount >= allCount && allCount > 0) {
            return "已完成"
        }

        val nowMillis = java.time.LocalDateTime.of(java.time.LocalDate.now(), currentTime)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

        val uncompletedPeriods = periods.filter { p ->
            !completed.getOrElse(p.signIndex) { false } && !p.impossibleToday && !p.missedWindow &&
                (p.latestDeadlineMillis <= 0L || nowMillis < p.latestDeadlineMillis)
        }
        if (uncompletedPeriods.isEmpty()) {
            return "今日可打时段已结束"
        }

        val currentPeriod = findActivePeriod(currentTime, nowMillis, uncompletedPeriods)
        return if (currentPeriod != null) {
            if (currentPeriod.survivalDeadlineMillis > nowMillis &&
                (currentPeriod.survivalDeadlineMillis - nowMillis) <= 30 * 60_000L
            ) {
                val limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(currentPeriod.survivalDeadlineMillis)
                val dur = Duration.ofMillis(currentPeriod.survivalDeadlineMillis - nowMillis)
                return formatCountdown(dur, "后到极限$limHm", "即将到极限$limHm")
            }
            val duration = getNextCheckDuration(currentTime, checkIntervalMinutes)
            formatCountdown(duration, "后检查", "即将检查")
        } else {
            val nextPeriod = findNextPeriodByTime(currentTime, nowMillis, uncompletedPeriods)
            if (nextPeriod != null && nextPeriod.earliestAllowedSignMillis != null) {
                if (nowMillis < nextPeriod.earliestAllowedSignMillis) {
                    val dur = Duration.ofMillis(nextPeriod.earliestAllowedSignMillis - nowMillis)
                    return formatCountdown(dur, "后满间隔可打", "即将满间隔")
                }
            }
            formatStartCountdown(currentTime, nextPeriod)
        }
    }

    private fun findActivePeriod(
        now: LocalTime,
        nowMillis: Long,
        periods: List<SignChecker.TimePeriod>
    ): SignChecker.TimePeriod? {
        val currentMinutes = now.hour * 60 + now.minute
        return periods.firstOrNull { period ->
            if (period.waitingPreviousSlotName != null) return@firstOrNull false
            if (period.earliestAllowedSignMillis != null && nowMillis < period.earliestAllowedSignMillis) {
                return@firstOrNull false
            }
            if (period.exactStartTriggerMillis > 0L && period.latestDeadlineMillis > 0L) {
                nowMillis >= period.exactStartTriggerMillis && nowMillis < period.latestDeadlineMillis
            } else {
                val startMinutes = period.startHour * 60 + period.startMinute
                val endMinutes = period.endHour * 60 + period.endMinute
                currentMinutes in startMinutes..endMinutes
            }
        }
    }

    private fun formatCountdown(
        duration: Duration,
        suffix: String,
        nearText: String
    ): String {
        val totalSeconds = duration.seconds
        if (totalSeconds <= 0) return nearText
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return when {
            totalSeconds < 60 -> nearText
            minutes > 0 -> "${minutes}分${seconds}秒$suffix"
            else -> "${seconds}秒$suffix"
        }
    }

    private fun formatStartCountdown(
        now: LocalTime,
        nextPeriod: SignChecker.TimePeriod?
    ): String {
        if (nextPeriod == null) return "已完成"
        val periodStart = LocalTime.of(nextPeriod.startHour, nextPeriod.startMinute)
        val duration = Duration.between(now, periodStart)
        val minutes = duration.toMinutes()
        val secs = duration.seconds % 60
        return when {
            minutes > 0 -> "${minutes}分${secs}秒后开始"
            else -> "${secs}秒后开始"
        }
    }

    private fun getNextCheckDuration(now: LocalTime, intervalMinutes: Int): Duration {
        val nextTime = now.plusMinutes(intervalMinutes.toLong())
        return Duration.between(now, nextTime)
    }

    private fun findNextPeriodByTime(
        currentTime: LocalTime,
        nowMillis: Long,
        allPeriods: List<SignChecker.TimePeriod>
    ): SignChecker.TimePeriod? {
        val sorted = allPeriods.sortedWith(
            compareBy<SignChecker.TimePeriod> { it.startHour }.thenBy { it.startMinute }
        )
        for (period in sorted) {
            if (period.exactStartTriggerMillis > nowMillis) {
                return period
            }
            val periodStart = LocalTime.of(period.startHour, period.startMinute)
            if (currentTime.isBefore(periodStart)) {
                return period
            }
        }
        return sorted.firstOrNull()
    }
}
