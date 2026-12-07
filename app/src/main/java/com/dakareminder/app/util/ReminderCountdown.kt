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

        val uncompletedPeriods = periods.filterIndexed { _, p -> !completed.getOrElse(p.signIndex) { false } && !p.impossibleToday }
        if (uncompletedPeriods.isEmpty()) {
            return "今日无可排提醒"
        }

        val currentPeriod = findActivePeriodByMinutes(currentTime, uncompletedPeriods)
        return if (currentPeriod != null) {
            val duration = getNextCheckDuration(currentTime, checkIntervalMinutes)
            formatCountdown(duration, "后检查", "即将检查")
        } else {
            val nextPeriod = findNextPeriodByTime(currentTime, uncompletedPeriods)
            if (nextPeriod != null && nextPeriod.earliestAllowedSignMillis != null) {
                val nowMillis = java.time.LocalDateTime.of(java.time.LocalDate.now(), currentTime)
                    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (nowMillis < nextPeriod.earliestAllowedSignMillis) {
                    val dur = Duration.ofMillis(nextPeriod.earliestAllowedSignMillis - nowMillis)
                    return formatCountdown(dur, "后满间隔可打", "即将满间隔")
                }
            }
            formatStartCountdown(currentTime, nextPeriod)
        }
    }

    private fun findActivePeriodByMinutes(
        now: LocalTime,
        periods: List<SignChecker.TimePeriod>
    ): SignChecker.TimePeriod? {
        val currentMinutes = now.hour * 60 + now.minute
        return periods.firstOrNull { period ->
            val startMinutes = period.startHour * 60 + period.startMinute
            val endMinutes = period.endHour * 60 + period.endMinute
            currentMinutes in startMinutes..endMinutes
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
        allPeriods: List<SignChecker.TimePeriod>
    ): SignChecker.TimePeriod? {
        val sorted = allPeriods.sortedWith(
            compareBy<SignChecker.TimePeriod> { it.startHour }.thenBy { it.startMinute }
        )
        for (period in sorted) {
            val periodStart = LocalTime.of(period.startHour, period.startMinute)
            if (currentTime.isBefore(periodStart)) {
                return period
            }
        }
        return sorted.firstOrNull()
    }
}
