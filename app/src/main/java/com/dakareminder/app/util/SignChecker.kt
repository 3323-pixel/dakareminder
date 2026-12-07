package com.dakareminder.app.util

import android.content.Context
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.data.TimePeriodSettings
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

object SignChecker {

    data class TimePeriod(
        val stableId: String,
        val name: String,
        val startHour: Int,
        val startMinute: Int,
        val endHour: Int,
        val endMinute: Int,
        val signIndex: Int,
        val baseStartHour: Int = startHour,
        val baseStartMinute: Int = startMinute,
        val baseEndHour: Int = endHour,
        val baseEndMinute: Int = endMinute,
        val exactStartTriggerMillis: Long = 0L,
        val latestDeadlineMillis: Long = 0L,
        val fullTargetSurvivalMillis: Long = 0L,
        val survivalDeadlineMillis: Long = 0L,
        val earliestAllowedSignMillis: Long? = null,
        val completed: Boolean = false,
        val impossibleToday: Boolean = false,
        val missedWindow: Boolean = false,
        val waitingPreviousSlotName: String? = null
    ) {
        fun isActive(currentTime: LocalTime): Boolean {
            if (impossibleToday || missedWindow) return false
            val start = LocalTime.of(startHour, startMinute)
            val end = LocalTime.of(endHour, endMinute, 59)
            return !currentTime.isBefore(start) && !currentTime.isAfter(end)
        }

        fun isActiveForReminder(nowMillis: Long, currentTime: LocalTime): Boolean {
            if (completed || impossibleToday || missedWindow) return false
            if (waitingPreviousSlotName != null) return false
            val unlock = earliestAllowedSignMillis
            if (unlock != null && nowMillis < unlock) return false
            if (exactStartTriggerMillis > 0L && latestDeadlineMillis > 0L) {
                return nowMillis >= exactStartTriggerMillis && nowMillis < latestDeadlineMillis
            }
            return isActive(currentTime)
        }
    }

    private fun getPeriods(context: Context?): List<TimePeriod> {
        val configs = if (context != null) TimePeriodCache.getPeriods() else TimePeriodSettings.DEFAULT_PERIODS
        val ruleConfig = if (context != null) SettingsCache.getCheckInRuleConfig() else CheckInRuleConfig()
        val signTimes = if (context != null) ManualSignManager.getCachedSignTimesToday() else emptyMap()
        val resolved = CheckInRuleEngine.resolveTodaySlots(
            config = ruleConfig,
            configuredPeriods = configs,
            completedSignTimesByStableId = signTimes
        )
        return resolved.map { slot ->
            TimePeriod(
                stableId = slot.stableId,
                name = slot.name,
                startHour = slot.effectiveStartHour,
                startMinute = slot.effectiveStartMinute,
                endHour = slot.effectiveEndHour,
                endMinute = slot.effectiveEndMinute,
                signIndex = slot.index,
                baseStartHour = slot.baseStartHour,
                baseStartMinute = slot.baseStartMinute,
                baseEndHour = slot.baseEndHour,
                baseEndMinute = slot.baseEndMinute,
                exactStartTriggerMillis = slot.exactStartTriggerMillis,
                latestDeadlineMillis = slot.latestDeadlineMillis,
                fullTargetSurvivalMillis = slot.fullTargetSurvivalMillis,
                survivalDeadlineMillis = slot.survivalDeadlineMillis,
                earliestAllowedSignMillis = slot.earliestAllowedSignMillis,
                completed = slot.completed,
                impossibleToday = slot.impossibleToday,
                missedWindow = slot.missedWindow,
                waitingPreviousSlotName = slot.waitingPreviousSlotName
            )
        }
    }

    /**
     * 获取当前应检查提醒的活跃槽位（自动过滤未满 4 小时间隔冷却中、已完成或今日不可达槽位）
     */
    fun getCurrentPeriod(currentTime: LocalTime, context: Context? = null): TimePeriod? {
        val periods = getPeriods(context)
        val rule = if (context != null) SettingsCache.getCheckInRuleConfig() else CheckInRuleConfig()
        if (rule.resolvedMode() == CheckInRuleMode.FIXED) {
            return periods.find { it.isActive(currentTime) }
        }
        val nowMillis = LocalDateTime.of(LocalDate.now(), currentTime)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return periods.firstOrNull { period ->
            period.isActiveForReminder(nowMillis, currentTime)
        }
    }

    fun getSignStatusDescription(signCount: Int, targetCount: Int = 3): String {
        val remain = (targetCount - signCount).coerceAtLeast(0)
        return when {
            signCount <= 0 -> "今日尚未打卡"
            remain == 0 -> "今日打卡已完成！"
            else -> "今日已打卡 $signCount 次（还需 $remain 次）"
        }
    }

    fun getAllPeriods(context: Context? = null): List<TimePeriod> {
        return getPeriods(context)
    }
}
