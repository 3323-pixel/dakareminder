package com.dakareminder.app.util

import com.dakareminder.app.data.TimePeriodSettings
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class CheckInRuleMode(val storageValue: String, val displayName: String) {
    FIXED("FIXED", "固定时段"),
    PERIOD_INTERVAL("PERIOD_INTERVAL", "早中晚+间隔"),
    FLEXIBLE_QUOTA("FLEXIBLE_QUOTA", "全天按次");

    companion object {
        fun fromStorage(raw: String?): CheckInRuleMode =
            entries.firstOrNull { it.storageValue == raw } ?: FIXED
    }
}

@Serializable
data class CheckInRuleConfig(
    val mode: String = CheckInRuleMode.FIXED.storageValue,
    val minIntervalMinutes: Int = DEFAULT_MIN_INTERVAL_MINUTES,
    val maxIntervalMinutes: Int = 0,
    val dailyTargetCount: Int = 3,
    val dayStartHour: Int = 8,
    val dayStartMinute: Int = 0,
    val dayEndHour: Int = 23,
    val dayEndMinute: Int = 0,
    val leadRemindMinutes: Int = 30
) {
    fun resolvedMode(): CheckInRuleMode = CheckInRuleMode.fromStorage(mode)

    fun effectiveMinIntervalMinutes(): Int = when (resolvedMode()) {
        CheckInRuleMode.FIXED -> 0
        CheckInRuleMode.PERIOD_INTERVAL, CheckInRuleMode.FLEXIBLE_QUOTA ->
            minIntervalMinutes.coerceIn(0, MAX_INTERVAL_CONFIG_MINUTES)
    }

    fun effectiveMaxIntervalMinutes(): Int = when (resolvedMode()) {
        CheckInRuleMode.FIXED -> 0
        CheckInRuleMode.PERIOD_INTERVAL, CheckInRuleMode.FLEXIBLE_QUOTA ->
            maxIntervalMinutes.coerceIn(0, MAX_INTERVAL_CONFIG_MINUTES)
    }

    fun sanitized(): CheckInRuleConfig {
        val safeMode = resolvedMode().storageValue
        val safeMin = minIntervalMinutes.coerceIn(0, MAX_INTERVAL_CONFIG_MINUTES)
        val rawMax = maxIntervalMinutes.coerceIn(0, MAX_INTERVAL_CONFIG_MINUTES)
        val safeMax = if (rawMax > 0 && safeMin > 0 && rawMax < safeMin) safeMin else rawMax
        val safeCount = dailyTargetCount.coerceIn(1, MAX_FLEXIBLE_COUNT)
        val safeStartH = dayStartHour.coerceIn(0, 22)
        val safeStartM = dayStartMinute.coerceIn(0, 59)
        var safeEndH = dayEndHour.coerceIn(1, 23)
        var safeEndM = dayEndMinute.coerceIn(0, 59)
        if (safeEndH * 60 + safeEndM <= safeStartH * 60 + safeStartM + 30) {
            val fixedEnd = (safeStartH * 60 + safeStartM + 120).coerceAtMost(23 * 60 + 55)
            safeEndH = fixedEnd / 60
            safeEndM = fixedEnd % 60
        }
        val safeLead = leadRemindMinutes.coerceIn(5, 180)
        return copy(
            mode = safeMode,
            minIntervalMinutes = safeMin,
            maxIntervalMinutes = safeMax,
            dailyTargetCount = safeCount,
            dayStartHour = safeStartH,
            dayStartMinute = safeStartM,
            dayEndHour = safeEndH,
            dayEndMinute = safeEndM,
            leadRemindMinutes = safeLead
        )
    }

    fun summarySubtitle(): String {
        val m = resolvedMode()
        if (m == CheckInRuleMode.FIXED) return "固定时间段打卡"
        val parts = mutableListOf<String>()
        if (m == CheckInRuleMode.PERIOD_INTERVAL) {
            parts += "分时段打卡"
        } else {
            parts += "每日打满${dailyTargetCount.coerceIn(1, MAX_FLEXIBLE_COUNT)}次"
        }
        val minM = effectiveMinIntervalMinutes()
        val maxM = effectiveMaxIntervalMinutes()
        if (minM > 0) parts += "间隔满${CheckInRuleEngine.formatDurationShort(minM)}"
        if (maxM > 0) parts += "不超${CheckInRuleEngine.formatDurationShort(maxM)}"
        return parts.joinToString(" · ")
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MINUTES = 240 // 4 小时
        const val MAX_INTERVAL_CONFIG_MINUTES = 720  // 12 小时
        const val MAX_FLEXIBLE_COUNT = 6

        val WIDE_THREE_PERIODS: List<TimePeriodSettings.PeriodConfig> = listOf(
            TimePeriodSettings.PeriodConfig(
                stableId = TimePeriodSettings.DEFAULT_PERIODS[0].stableId,
                index = 0,
                name = "上午",
                startHour = 8,
                startMinute = 0,
                endHour = 11,
                endMinute = 55
            ),
            TimePeriodSettings.PeriodConfig(
                stableId = TimePeriodSettings.DEFAULT_PERIODS[1].stableId,
                index = 1,
                name = "下午",
                startHour = 12,
                startMinute = 0,
                endHour = 17,
                endMinute = 55
            ),
            TimePeriodSettings.PeriodConfig(
                stableId = TimePeriodSettings.DEFAULT_PERIODS[2].stableId,
                index = 2,
                name = "晚上",
                startHour = 18,
                startMinute = 0,
                endHour = 23,
                endMinute = 0
            )
        )
    }
}

object CheckInRuleEngine {

    private val hmFormatter = DateTimeFormatter.ofPattern("HH:mm")

    data class BaseSlotSpec(
        val stableId: String,
        val index: Int,
        val name: String,
        val baseStartHour: Int,
        val baseStartMinute: Int,
        val baseEndHour: Int,
        val baseEndMinute: Int
    ) {
        fun baseTimeRange(): String = String.format(
            "%02d:%02d-%02d:%02d",
            baseStartHour, baseStartMinute, baseEndHour, baseEndMinute
        )
    }

    data class ResolvedSlot(
        val stableId: String,
        val index: Int,
        val name: String,
        val baseStartHour: Int,
        val baseStartMinute: Int,
        val baseEndHour: Int,
        val baseEndMinute: Int,
        val effectiveStartHour: Int,
        val effectiveStartMinute: Int,
        val effectiveEndHour: Int,
        val effectiveEndMinute: Int,
        val exactStartTriggerMillis: Long,
        val latestDeadlineMillis: Long,
        val earliestAllowedSignMillis: Long?,
        val previousSignMillis: Long?,
        val completed: Boolean,
        val signTimeMillis: Long?,
        val impossibleToday: Boolean,
        val waitingPreviousSlotName: String?
    ) {
        fun effectiveTimeRange(): String = String.format(
            "%02d:%02d-%02d:%02d",
            effectiveStartHour, effectiveStartMinute, effectiveEndHour, effectiveEndMinute
        )

        fun baseTimeRange(): String = String.format(
            "%02d:%02d-%02d:%02d",
            baseStartHour, baseStartMinute, baseEndHour, baseEndMinute
        )

        fun isActiveForReminder(nowMillis: Long): Boolean {
            if (completed || impossibleToday) return false
            if (waitingPreviousSlotName != null) return false
            if (earliestAllowedSignMillis != null && nowMillis < earliestAllowedSignMillis) return false
            return nowMillis in exactStartTriggerMillis..latestDeadlineMillis
        }
    }

    sealed class SignEligibility {
        data object Allowed : SignEligibility()
        data class CooldownLocked(
            val unlockAtMillis: Long,
            val previousSignMillis: Long,
            val requiredMinutes: Int
        ) : SignEligibility()
        data class WaitingPreviousSlot(val previousSlotName: String) : SignEligibility()
        data class WaitingPeriodStart(val periodName: String, val startText: String) : SignEligibility()
        data class PastWindow(val periodName: String, val rangeText: String) : SignEligibility()
        data class ImpossibleToday(val previousSignMillis: Long, val requiredMinutes: Int) : SignEligibility()
    }

    fun formatDurationShort(minutes: Int): String {
        if (minutes <= 0) return "不限"
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}小时${m}分"
            h > 0 -> "${h}小时"
            else -> "${m}分钟"
        }
    }

    fun formatMillisHm(millis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(millis).atZone(zoneId).toLocalTime().format(hmFormatter)

    /**
     * 将毫秒时间戳向上取整到整分（若存在秒/毫秒余数则进 1 分钟），确保到达 HH:mm:00 时严格满足 >= 间隔要求
     */
    fun ceilingToWholeMinuteMillis(rawMillis: Long): Long {
        if (rawMillis <= 0L) return 0L
        return ((rawMillis + 59_999L) / 60_000L) * 60_000L
    }

    fun getBaseSlots(
        config: CheckInRuleConfig,
        configuredPeriods: List<TimePeriodSettings.PeriodConfig>
    ): List<BaseSlotSpec> {
        val clean = config.sanitized()
        return when (clean.resolvedMode()) {
            CheckInRuleMode.FIXED, CheckInRuleMode.PERIOD_INTERVAL -> {
                val list = configuredPeriods.ifEmpty { TimePeriodSettings.DEFAULT_PERIODS }
                    .sortedWith(compareBy<TimePeriodSettings.PeriodConfig> { it.startHour }.thenBy { it.startMinute })
                list.map { p ->
                    BaseSlotSpec(
                        stableId = p.stableId,
                        index = p.index,
                        name = p.name,
                        baseStartHour = p.startHour,
                        baseStartMinute = p.startMinute,
                        baseEndHour = p.endHour,
                        baseEndMinute = p.endMinute
                    )
                }
            }
            CheckInRuleMode.FLEXIBLE_QUOTA -> {
                val count = clean.dailyTargetCount
                val startTotal = clean.dayStartHour * 60 + clean.dayStartMinute
                val endTotal = clean.dayEndHour * 60 + clean.dayEndMinute
                val span = (endTotal - startTotal).coerceAtLeast(count * 30)
                val minGap = clean.effectiveMinIntervalMinutes()
                (0 until count).map { idx ->
                    val baseStartMin = if (minGap > 0) {
                        (startTotal + idx * minGap).coerceAtMost(endTotal - 15)
                    } else {
                        val step = span / count
                        (startTotal + idx * step).coerceAtMost(endTotal - 15)
                    }
                    val remainingAfter = count - 1 - idx
                    val latestFeasibleEndMin = if (minGap > 0) {
                        (endTotal - remainingAfter * minGap).coerceAtLeast(baseStartMin + 15)
                    } else {
                        endTotal
                    }.coerceAtMost(23 * 60 + 58)
                    BaseSlotSpec(
                        stableId = "flex_slot_$idx",
                        index = idx,
                        name = "第 ${idx + 1} 次打卡",
                        baseStartHour = baseStartMin / 60,
                        baseStartMinute = baseStartMin % 60,
                        baseEndHour = latestFeasibleEndMin / 60,
                        baseEndMinute = latestFeasibleEndMin % 60
                    )
                }
            }
        }
    }

    /**
     * 解析今日所有时段的动态生效时间窗、精确解锁时刻与防误打状态
     */
    fun resolveTodaySlots(
        config: CheckInRuleConfig,
        configuredPeriods: List<TimePeriodSettings.PeriodConfig>,
        completedSignTimesByStableId: Map<String, Long>,
        today: LocalDate = LocalDate.now(),
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<ResolvedSlot> {
        val clean = config.sanitized()
        val mode = clean.resolvedMode()
        val baseSlots = getBaseSlots(clean, configuredPeriods)
        if (baseSlots.isEmpty()) return emptyList()

        val endOfTodayMillis = LocalDateTime.of(today, LocalTime.of(23, 58, 59))
            .atZone(zoneId).toInstant().toEpochMilli()

        if (mode == CheckInRuleMode.FIXED) {
            return baseSlots.map { spec ->
                val signTs = completedSignTimesByStableId[spec.stableId]?.takeIf { it > 0L }
                val startMillis = LocalDateTime.of(today, LocalTime.of(spec.baseStartHour, spec.baseStartMinute))
                    .atZone(zoneId).toInstant().toEpochMilli()
                val endMillis = LocalDateTime.of(today, LocalTime.of(spec.baseEndHour, spec.baseEndMinute, 59))
                    .atZone(zoneId).toInstant().toEpochMilli()
                ResolvedSlot(
                    stableId = spec.stableId,
                    index = spec.index,
                    name = spec.name,
                    baseStartHour = spec.baseStartHour,
                    baseStartMinute = spec.baseStartMinute,
                    baseEndHour = spec.baseEndHour,
                    baseEndMinute = spec.baseEndMinute,
                    effectiveStartHour = spec.baseStartHour,
                    effectiveStartMinute = spec.baseStartMinute,
                    effectiveEndHour = spec.baseEndHour,
                    effectiveEndMinute = spec.baseEndMinute,
                    exactStartTriggerMillis = startMillis,
                    latestDeadlineMillis = endMillis,
                    earliestAllowedSignMillis = null,
                    previousSignMillis = null,
                    completed = signTs != null,
                    signTimeMillis = signTs,
                    impossibleToday = false,
                    waitingPreviousSlotName = null
                )
            }
        }

        val minGapMs = clean.effectiveMinIntervalMinutes() * 60_000L
        val maxGapMs = clean.effectiveMaxIntervalMinutes() * 60_000L
        val leadMs = clean.leadRemindMinutes * 60_000L

        val results = mutableListOf<ResolvedSlot>()
        var lastActualSignMillis: Long? = null
        var lastPredictedReferenceMillis: Long? = null

        for ((pos, spec) in baseSlots.withIndex()) {
            val signTs = completedSignTimesByStableId[spec.stableId]?.takeIf { it > 0L }
            val completed = signTs != null
            val baseStartMillis = LocalDateTime.of(today, LocalTime.of(spec.baseStartHour, spec.baseStartMinute))
                .atZone(zoneId).toInstant().toEpochMilli()
            val baseEndMillis = LocalDateTime.of(today, LocalTime.of(spec.baseEndHour, spec.baseEndMinute, 59))
                .atZone(zoneId).toInstant().toEpochMilli()

            // 找到前序尚未完成且仍未过期的槽位（用于提示先完成上一槽位）
            val activeUncompletedPrev: ResolvedSlot? = results.firstOrNull { prev ->
                !prev.completed && !prev.impossibleToday && (
                    mode == CheckInRuleMode.FLEXIBLE_QUOTA || nowMillis <= prev.latestDeadlineMillis
                )
            }

            val prevSignForThis = lastActualSignMillis
            val earliestAllowedMillis: Long? = if (minGapMs > 0L && prevSignForThis != null) {
                ceilingToWholeMinuteMillis(prevSignForThis + minGapMs)
            } else {
                null
            }

            val impossible = !completed && earliestAllowedMillis != null && earliestAllowedMillis > endOfTodayMillis

            // 计算今日该槽位的截止时间与闹钟起点
            val remainingAfter = baseSlots.size - 1 - pos
            val dayHardEndMillis = if (mode == CheckInRuleMode.FLEXIBLE_QUOTA) {
                LocalDateTime.of(today, LocalTime.of(clean.dayEndHour, clean.dayEndMinute, 59))
                    .atZone(zoneId).toInstant().toEpochMilli()
            } else {
                endOfTodayMillis
            }
            val latestFeasibleByRemaining = if (minGapMs > 0L && remainingAfter > 0) {
                (dayHardEndMillis - remainingAfter * minGapMs).coerceAtLeast(baseStartMillis + 15 * 60_000L)
            } else {
                dayHardEndMillis
            }

            var deadlineMillis = if (mode == CheckInRuleMode.FLEXIBLE_QUOTA) {
                latestFeasibleByRemaining
            } else {
                baseEndMillis
            }

            if (maxGapMs > 0L && prevSignForThis != null) {
                val maxCap = prevSignForThis + maxGapMs
                deadlineMillis = minOf(deadlineMillis, maxCap)
            }
            if (mode == CheckInRuleMode.FLEXIBLE_QUOTA && !completed && activeUncompletedPrev == null && nowMillis > deadlineMillis) {
                // 全天按次模式下，若当前轮到的这一项已超过建议截止时间仍未打卡，自动延续提醒至全天结束，避免漏打死锁
                deadlineMillis = maxOf(dayHardEndMillis, minOf(endOfTodayMillis, nowMillis + 60 * 60_000L))
            }
            deadlineMillis = deadlineMillis.coerceAtMost(endOfTodayMillis)

            var triggerMillis = when (mode) {
                CheckInRuleMode.PERIOD_INTERVAL -> {
                    if (earliestAllowedMillis != null) {
                        maxOf(baseStartMillis, earliestAllowedMillis)
                    } else {
                        baseStartMillis
                    }
                }
                CheckInRuleMode.FLEXIBLE_QUOTA -> {
                    if (pos == 0) {
                        baseStartMillis
                    } else if (prevSignForThis != null) {
                        if (maxGapMs > 0L) {
                            val remindBeforeMax = (prevSignForThis + maxGapMs - leadMs)
                            maxOf(earliestAllowedMillis ?: baseStartMillis, remindBeforeMax)
                        } else {
                            earliestAllowedMillis ?: baseStartMillis
                        }
                    } else {
                        val ref = lastPredictedReferenceMillis ?: baseStartMillis
                        val gap = if (minGapMs > 0L) minGapMs else 180 * 60_000L
                        ceilingToWholeMinuteMillis(ref + gap)
                    }
                }
                CheckInRuleMode.FIXED -> baseStartMillis
            }

            if (!impossible) {
                triggerMillis = triggerMillis.coerceAtMost(endOfTodayMillis - 60_000L)
                // 若因前序较晚打卡导致解锁时间晚于原定结束时间，自动向后顺延有效窗口（至少给 60 分钟窗口，不超今日 23:58）
                if (triggerMillis >= deadlineMillis) {
                    deadlineMillis = minOf(endOfTodayMillis, triggerMillis + 60 * 60_000L)
                }
            } else {
                triggerMillis = endOfTodayMillis
                deadlineMillis = endOfTodayMillis
            }

            val effStartLocal = Instant.ofEpochMilli(triggerMillis).atZone(zoneId).toLocalTime()
            val effEndLocal = Instant.ofEpochMilli(deadlineMillis).atZone(zoneId).toLocalTime()

            val waitingPrevName = if (!completed && activeUncompletedPrev != null) {
                activeUncompletedPrev.name
            } else {
                null
            }

            val slot = ResolvedSlot(
                stableId = spec.stableId,
                index = spec.index,
                name = spec.name,
                baseStartHour = spec.baseStartHour,
                baseStartMinute = spec.baseStartMinute,
                baseEndHour = spec.baseEndHour,
                baseEndMinute = spec.baseEndMinute,
                effectiveStartHour = effStartLocal.hour,
                effectiveStartMinute = effStartLocal.minute,
                effectiveEndHour = effEndLocal.hour,
                effectiveEndMinute = effEndLocal.minute,
                exactStartTriggerMillis = triggerMillis,
                latestDeadlineMillis = deadlineMillis,
                earliestAllowedSignMillis = earliestAllowedMillis,
                previousSignMillis = prevSignForThis,
                completed = completed,
                signTimeMillis = signTs,
                impossibleToday = impossible,
                waitingPreviousSlotName = waitingPrevName
            )
            results += slot

            if (signTs != null) {
                lastActualSignMillis = maxOf(lastActualSignMillis ?: 0L, signTs)
                lastPredictedReferenceMillis = lastActualSignMillis
            } else {
                lastPredictedReferenceMillis = maxOf(nowMillis, triggerMillis)
            }
        }

        return results
    }

    /**
     * 判断当前时刻用户点击某个槽位时是否允许进入确认流程，或返回精确拦截原因
     */
    fun evaluateSignEligibility(
        slot: ResolvedSlot,
        config: CheckInRuleConfig,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SignEligibility {
        val clean = config.sanitized()
        val mode = clean.resolvedMode()
        val nowTime = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalTime()

        if (mode == CheckInRuleMode.FIXED) {
            val endTime = LocalTime.of(slot.baseEndHour, slot.baseEndMinute, 59)
            return if (nowTime.isAfter(endTime)) {
                SignEligibility.PastWindow(slot.name, slot.baseTimeRange())
            } else {
                SignEligibility.Allowed
            }
        }

        if (slot.waitingPreviousSlotName != null) {
            return SignEligibility.WaitingPreviousSlot(slot.waitingPreviousSlotName)
        }

        if (slot.impossibleToday && slot.previousSignMillis != null) {
            return SignEligibility.ImpossibleToday(
                previousSignMillis = slot.previousSignMillis,
                requiredMinutes = clean.effectiveMinIntervalMinutes()
            )
        }

        val unlockAt = slot.earliestAllowedSignMillis
        if (unlockAt != null && nowMillis < unlockAt && slot.previousSignMillis != null) {
            return SignEligibility.CooldownLocked(
                unlockAtMillis = unlockAt,
                previousSignMillis = slot.previousSignMillis,
                requiredMinutes = clean.effectiveMinIntervalMinutes()
            )
        }

        if (mode == CheckInRuleMode.PERIOD_INTERVAL) {
            // 第 2、3 时段（下午/晚上）需到达该时段起始点（如 12:00 / 18:00）才可确认，防止上午连刷两次导致下午缺卡
            if (slot.index > 0 && clean.effectiveMinIntervalMinutes() > 0) {
                val baseStart = LocalTime.of(slot.baseStartHour, slot.baseStartMinute)
                if (nowTime.isBefore(baseStart)) {
                    return SignEligibility.WaitingPeriodStart(
                        periodName = slot.name,
                        startText = String.format("%02d:%02d", slot.baseStartHour, slot.baseStartMinute)
                    )
                }
            }
            if (nowMillis > slot.latestDeadlineMillis) {
                return SignEligibility.PastWindow(slot.name, slot.effectiveTimeRange())
            }
        }

        return SignEligibility.Allowed
    }

    /**
     * 校验补记/校准的实际打卡时间戳是否合法（用于「实际打卡时间」选择与「校准时间」）
     * @return 错误文案；合法则返回 null
     */
    fun validateCustomSignTime(
        targetSlotIndex: Int,
        candidateMillis: Long,
        config: CheckInRuleConfig,
        configuredPeriods: List<TimePeriodSettings.PeriodConfig>,
        existingSignTimesByStableId: Map<String, Long>,
        today: LocalDate = LocalDate.now(),
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? {
        val clean = config.sanitized()
        val startOfDay = LocalDateTime.of(today, LocalTime.MIN).atZone(zoneId).toInstant().toEpochMilli()
        val endOfDay = LocalDateTime.of(today, LocalTime.of(23, 59, 59)).atZone(zoneId).toInstant().toEpochMilli()
        if (candidateMillis < startOfDay || candidateMillis > endOfDay) {
            return "打卡时间必须在今天（00:00-23:59）范围内"
        }
        if (candidateMillis > nowMillis + 60_000L) {
            return "实际打卡时间不能晚于当前时间（${formatMillisHm(nowMillis, zoneId)}）"
        }

        val baseSlots = getBaseSlots(clean, configuredPeriods)
        val targetSpec = baseSlots.firstOrNull { it.index == targetSlotIndex } ?: return "无效的打卡序号"
        val minGapMinutes = clean.effectiveMinIntervalMinutes()
        val minGapMs = minGapMinutes * 60_000L

        if (clean.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL && targetSlotIndex > 0 && minGapMinutes > 0) {
            val candTime = Instant.ofEpochMilli(candidateMillis).atZone(zoneId).toLocalTime()
            val baseStart = LocalTime.of(targetSpec.baseStartHour, targetSpec.baseStartMinute)
            if (candTime.isBefore(baseStart)) {
                return "「${targetSpec.name}」打卡时间不能早于时段起点 ${String.format("%02d:%02d", targetSpec.baseStartHour, targetSpec.baseStartMinute)}"
            }
        }

        if (minGapMs > 0L) {
            // 与前序已完成打卡的间隔校验
            val prevLatest = baseSlots
                .filter { it.index < targetSlotIndex }
                .mapNotNull { existingSignTimesByStableId[it.stableId]?.takeIf { ts -> ts > 0L } }
                .maxOrNull()
            if (prevLatest != null) {
                val earliest = ceilingToWholeMinuteMillis(prevLatest + minGapMs)
                if (candidateMillis < earliest) {
                    return "距上一次打卡（${formatMillisHm(prevLatest, zoneId)}）未满${formatDurationShort(minGapMinutes)}，最早有效时间为 ${formatMillisHm(earliest, zoneId)}"
                }
            }

            // 若修改的是较早时段的打卡时间，还需校验与后续已打卡记录的间隔
            val nextEarliest = baseSlots
                .filter { it.index > targetSlotIndex }
                .mapNotNull { existingSignTimesByStableId[it.stableId]?.takeIf { ts -> ts > 0L } }
                .minOrNull()
            if (nextEarliest != null) {
                val requiredNext = ceilingToWholeMinuteMillis(candidateMillis + minGapMs)
                if (nextEarliest < requiredNext) {
                    return "修改后会导致与下一次已记录打卡（${formatMillisHm(nextEarliest, zoneId)}）间隔不足${formatDurationShort(minGapMinutes)}"
                }
            }
        }

        return null
    }
}
