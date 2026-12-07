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
    val dayEndMinute: Int = 59,
    val leadRemindMinutes: Int = 30,
    val urgentDeadlineAlertEnabled: Boolean = true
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
                endHour = 12,
                endMinute = 0
            ),
            TimePeriodSettings.PeriodConfig(
                stableId = TimePeriodSettings.DEFAULT_PERIODS[1].stableId,
                index = 1,
                name = "下午",
                startHour = 12,
                startMinute = 0,
                endHour = 18,
                endMinute = 0
            ),
            TimePeriodSettings.PeriodConfig(
                stableId = TimePeriodSettings.DEFAULT_PERIODS[2].stableId,
                index = 2,
                name = "晚上",
                startHour = 18,
                startMinute = 0,
                endHour = 23,
                endMinute = 59
            )
        )

        val LEGACY_V113_WIDE_THREE_PERIODS: List<TimePeriodSettings.PeriodConfig> = listOf(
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

        fun isDefaultOrLegacyWidePeriods(periods: List<TimePeriodSettings.PeriodConfig>): Boolean =
            periods == TimePeriodSettings.DEFAULT_PERIODS || periods == LEGACY_V113_WIDE_THREE_PERIODS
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
        val fullTargetSurvivalMillis: Long,
        val survivalDeadlineMillis: Long,
        val earliestAllowedSignMillis: Long?,
        val previousSignMillis: Long?,
        val completed: Boolean,
        val signTimeMillis: Long?,
        val impossibleToday: Boolean,
        val missedWindow: Boolean = false,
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
            if (completed || impossibleToday || missedWindow) return false
            if (waitingPreviousSlotName != null) return false
            if (earliestAllowedSignMillis != null && nowMillis < earliestAllowedSignMillis) return false
            return nowMillis >= exactStartTriggerMillis && nowMillis < latestDeadlineMillis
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

    fun formatSurvivalDeadlineHm(millis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(millis).atZone(zoneId).toLocalTime().format(hmFormatter)

    /**
     * 计算某个时段结束点对应的精确截止毫秒时间戳：
     * - 固定时段模式：兼容历史行为，取 HH:mm:59.999
     * - 间隔模式（早中晚+间隔 / 全天按次）：23:59 取 23:59:59.999；其余如 12:00 / 18:00 / 20:00 取整点 HH:mm:00.000（到达 12:00:00 即视为超过 12:00 并无缝切入下午）
     */
    fun computeRawWindowEndMillis(
        today: LocalDate,
        endHour: Int,
        endMinute: Int,
        mode: CheckInRuleMode,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        if (mode == CheckInRuleMode.FIXED) {
            return LocalDateTime.of(today, LocalTime.of(endHour, endMinute, 59))
                .atZone(zoneId).toInstant().toEpochMilli() + 999L
        }
        return if (endHour == 23 && endMinute == 59) {
            LocalDateTime.of(today, LocalTime.of(23, 59, 59))
                .atZone(zoneId).toInstant().toEpochMilli() + 999L
        } else {
            LocalDateTime.of(today, LocalTime.of(endHour, endMinute, 0))
                .atZone(zoneId).toInstant().toEpochMilli()
        }
    }

    /**
     * 静态倒推打满今日全部目标次数时，每一档的「理论最晚极限打卡时间」（供设置页预览与首页对比）
     * 公式：L_{N-1} = H_{N-1}，L_i = min(H_i, L_{i+1} - minGap)
     */
    fun computeFullTargetSurvivalDeadlines(
        config: CheckInRuleConfig,
        configuredPeriods: List<TimePeriodSettings.PeriodConfig>,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<Pair<BaseSlotSpec, Long>> {
        val clean = config.sanitized()
        val mode = clean.resolvedMode()
        val baseSlots = getBaseSlots(clean, configuredPeriods)
        if (baseSlots.isEmpty()) return emptyList()
        val minGapMs = clean.effectiveMinIntervalMinutes() * 60_000L
        val rawEnds = baseSlots.map { spec ->
            if (mode == CheckInRuleMode.FLEXIBLE_QUOTA) {
                computeRawWindowEndMillis(today, clean.dayEndHour, clean.dayEndMinute, mode, zoneId)
            } else {
                computeRawWindowEndMillis(today, spec.baseEndHour, spec.baseEndMinute, mode, zoneId)
            }
        }
        val survivals = LongArray(baseSlots.size)
        survivals[baseSlots.lastIndex] = rawEnds.last()
        for (i in baseSlots.lastIndex - 1 downTo 0) {
            survivals[i] = if (minGapMs > 0L) {
                minOf(rawEnds[i], survivals[i + 1] - minGapMs)
            } else {
                rawEnds[i]
            }
        }
        return baseSlots.mapIndexed { idx, spec -> spec to survivals[idx] }
    }

    /**
     * 统一生成全屏强提醒 / 后台兜底唤醒的标题与提示文案（含最晚极限时间与 30 分钟内紧急倒计时警示）
     */
    fun buildAlarmTitleAndMessage(
        targetPeriod: SignChecker.TimePeriod?,
        allPeriods: List<SignChecker.TimePeriod>,
        ruleCfg: CheckInRuleConfig,
        nowMillis: Long = System.currentTimeMillis()
    ): Pair<String, String> {
        val isIntervalMode = ruleCfg.resolvedMode() != CheckInRuleMode.FIXED
        val isUrgentSurvival = isIntervalMode &&
            targetPeriod != null &&
            targetPeriod.survivalDeadlineMillis > nowMillis &&
            (targetPeriod.survivalDeadlineMillis - nowMillis) <= 35 * 60_000L

        val title = if (isUrgentSurvival) "极限时间预警" else "打卡提醒"
        val msg = if (isUrgentSurvival && targetPeriod != null) {
            val limitText = formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)
            val remainMins = ((targetPeriod.survivalDeadlineMillis - nowMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
            val totalSlots = allPeriods.size
            val maxAchievable = allPeriods.count {
                it.completed || (!it.impossibleToday && !it.missedWindow && nowMillis < it.latestDeadlineMillis)
            }
            val consequence = if (maxAchievable >= totalSlots) {
                "超过 $limitText 今日将无法打满 ${totalSlots} 次"
            } else {
                "超过 $limitText 将再缺一次（今日最多仅剩 ${maxAchievable} 次）"
            }
            "紧急！「${targetPeriod.name}」最晚极限 $limitText（仅剩 ${remainMins} 分钟），$consequence！"
        } else if (targetPeriod != null && ruleCfg.effectiveMinIntervalMinutes() > 0 && targetPeriod.signIndex > 0) {
            val limitHint = if (targetPeriod.survivalDeadlineMillis > 0L) {
                "（最晚极限 ${formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)}）"
            } else ""
            "「${targetPeriod.name}」间隔已满足$limitHint，请前往官方平台打卡并回本应用确认"
        } else if (targetPeriod != null) {
            val limitHint = if (isIntervalMode && targetPeriod.survivalDeadlineMillis > 0L) {
                "（最晚极限 ${formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)}）"
            } else ""
            "请及时完成「${targetPeriod.name}」$limitHint，完成后回本应用验证确认"
        } else {
            "请及时完成今日打卡"
        }
        return title to msg
    }

    /**
     * 计算当前时刻今日最多还能完成几次打卡（含已完成次数）
     */
    fun computeMaxAchievableCountToday(
        slots: List<ResolvedSlot>,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        return slots.count { slot ->
            slot.completed || (!slot.impossibleToday && !slot.missedWindow && nowMillis < slot.latestDeadlineMillis)
        }
    }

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
                val endMillis = computeRawWindowEndMillis(today, spec.baseEndHour, spec.baseEndMinute, mode, zoneId)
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
                    fullTargetSurvivalMillis = endMillis,
                    survivalDeadlineMillis = endMillis,
                    earliestAllowedSignMillis = null,
                    previousSignMillis = null,
                    completed = signTs != null,
                    signTimeMillis = signTs,
                    impossibleToday = false,
                    missedWindow = signTs == null && nowMillis >= endMillis,
                    waitingPreviousSlotName = null
                )
            }
        }

        val minGapMs = clean.effectiveMinIntervalMinutes() * 60_000L
        val maxGapMs = clean.effectiveMaxIntervalMinutes() * 60_000L
        val leadMs = clean.leadRemindMinutes * 60_000L
        val fullSurvivals = computeFullTargetSurvivalDeadlines(clean, configuredPeriods, today, zoneId).map { it.second }

        if (mode == CheckInRuleMode.PERIOD_INTERVAL) {
            val results = mutableListOf<ResolvedSlot>()
            var lastActualSignMillis: Long? = null

            for ((pos, spec) in baseSlots.withIndex()) {
                val signTs = completedSignTimesByStableId[spec.stableId]?.takeIf { it > 0L }
                val completed = signTs != null
                val baseStartMillis = LocalDateTime.of(today, LocalTime.of(spec.baseStartHour, spec.baseStartMinute))
                    .atZone(zoneId).toInstant().toEpochMilli()
                val rawEndMillis = computeRawWindowEndMillis(today, spec.baseEndHour, spec.baseEndMinute, mode, zoneId)

                val activeUncompletedPrev: ResolvedSlot? = results.firstOrNull { prev ->
                    !prev.completed && !prev.impossibleToday && !prev.missedWindow && nowMillis < prev.latestDeadlineMillis
                }

                val prevSignForThis = lastActualSignMillis
                val earliestAllowedMillis: Long? = if (minGapMs > 0L && prevSignForThis != null) {
                    ceilingToWholeMinuteMillis(prevSignForThis + minGapMs)
                } else {
                    null
                }

                val deadlineMillis = if (maxGapMs > 0L && prevSignForThis != null) {
                    minOf(rawEndMillis, prevSignForThis + maxGapMs)
                } else {
                    rawEndMillis
                }

                val impossible = !completed && earliestAllowedMillis != null && earliestAllowedMillis >= deadlineMillis
                val missed = !completed && !impossible && nowMillis >= deadlineMillis

                val triggerMillis = if (!impossible) {
                    val rawTrigger = if (earliestAllowedMillis != null) {
                        maxOf(baseStartMillis, earliestAllowedMillis)
                    } else {
                        baseStartMillis
                    }
                    rawTrigger.coerceAtMost(deadlineMillis)
                } else {
                    deadlineMillis
                }

                val fullSurv = fullSurvivals.getOrElse(pos) { rawEndMillis }
                val survivalMillis = if (!impossible && nowMillis < fullSurv && triggerMillis < fullSurv) {
                    minOf(deadlineMillis, fullSurv)
                } else {
                    deadlineMillis
                }

                val effStartLocal = Instant.ofEpochMilli(triggerMillis).atZone(zoneId).toLocalTime()
                val effEndLocal = Instant.ofEpochMilli(deadlineMillis).atZone(zoneId).toLocalTime()
                val waitingPrevName = if (!completed && activeUncompletedPrev != null) activeUncompletedPrev.name else null

                results += ResolvedSlot(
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
                    fullTargetSurvivalMillis = fullSurv,
                    survivalDeadlineMillis = survivalMillis,
                    earliestAllowedSignMillis = earliestAllowedMillis,
                    previousSignMillis = prevSignForThis,
                    completed = completed,
                    signTimeMillis = signTs,
                    impossibleToday = impossible,
                    missedWindow = missed,
                    waitingPreviousSlotName = waitingPrevName
                )

                if (signTs != null) {
                    lastActualSignMillis = maxOf(lastActualSignMillis ?: 0L, signTs)
                }
            }
            return results
        }

        // CheckInRuleMode.FLEXIBLE_QUOTA
        val dayStartMillis = LocalDateTime.of(today, LocalTime.of(clean.dayStartHour, clean.dayStartMinute))
            .atZone(zoneId).toInstant().toEpochMilli()
        val dayHardEndMillis = computeRawWindowEndMillis(today, clean.dayEndHour, clean.dayEndMinute, mode, zoneId)

        data class FlexDraft(
            val spec: BaseSlotSpec,
            val signTs: Long?,
            val completed: Boolean,
            val prevSignForThis: Long?,
            val earliestAllowedMillis: Long?,
            val impossible: Boolean
        )

        val drafts = mutableListOf<FlexDraft>()
        var lastActualSignMillis: Long? = null
        var predictedChainMillis: Long? = null

        for (spec in baseSlots) {
            val signTs = completedSignTimesByStableId[spec.stableId]?.takeIf { it > 0L }
            val completed = signTs != null
            val prevSignForThis = lastActualSignMillis
            val earliestAllowedMillis = if (minGapMs > 0L && prevSignForThis != null) {
                ceilingToWholeMinuteMillis(prevSignForThis + minGapMs)
            } else {
                null
            }
            val earliestPossible = if (completed) {
                signTs!!
            } else {
                val fromPred = if (predictedChainMillis != null && minGapMs > 0L) {
                    ceilingToWholeMinuteMillis(predictedChainMillis + minGapMs)
                } else {
                    0L
                }
                maxOf(dayStartMillis, nowMillis, earliestAllowedMillis ?: 0L, fromPred)
            }
            val impossible = !completed && earliestPossible >= dayHardEndMillis
            drafts += FlexDraft(
                spec = spec,
                signTs = signTs,
                completed = completed,
                prevSignForThis = prevSignForThis,
                earliestAllowedMillis = earliestAllowedMillis,
                impossible = impossible
            )
            if (signTs != null) {
                lastActualSignMillis = maxOf(lastActualSignMillis ?: 0L, signTs)
                predictedChainMillis = lastActualSignMillis
            } else {
                predictedChainMillis = earliestPossible
            }
        }

        val lastAchievableIdx = drafts.indexOfLast { it.completed || !it.impossible }
        val results = mutableListOf<ResolvedSlot>()

        for ((pos, draft) in drafts.withIndex()) {
            val spec = draft.spec
            val specStartMillis = LocalDateTime.of(today, LocalTime.of(spec.baseStartHour, spec.baseStartMinute))
                .atZone(zoneId).toInstant().toEpochMilli()
            val activeUncompletedPrev = results.firstOrNull { prev ->
                !prev.completed && !prev.impossibleToday && !prev.missedWindow
            }
            val missed = !draft.completed && !draft.impossible && nowMillis >= dayHardEndMillis
            val remainingAchievableAfter = if (lastAchievableIdx >= pos) (lastAchievableIdx - pos) else 0
            val dynamicSurv = (dayHardEndMillis - remainingAchievableAfter * minGapMs)
                .coerceAtLeast(dayStartMillis + 15 * 60_000L)
                .coerceAtMost(dayHardEndMillis)
            val survivalMillis = if (maxGapMs > 0L && draft.prevSignForThis != null) {
                minOf(dynamicSurv, draft.prevSignForThis + maxGapMs)
            } else {
                dynamicSurv
            }
            val deadlineMillis = if (maxGapMs > 0L && draft.prevSignForThis != null && nowMillis < draft.prevSignForThis + maxGapMs) {
                minOf(dayHardEndMillis, draft.prevSignForThis + maxGapMs)
            } else {
                dayHardEndMillis
            }

            val triggerMillis = when {
                draft.impossible -> dayHardEndMillis
                pos == 0 -> dayStartMillis
                draft.prevSignForThis != null -> {
                    if (maxGapMs > 0L) {
                        val remindBeforeMax = draft.prevSignForThis + maxGapMs - leadMs
                        maxOf(draft.earliestAllowedMillis ?: dayStartMillis, remindBeforeMax)
                    } else {
                        draft.earliestAllowedMillis ?: dayStartMillis
                    }
                }
                else -> specStartMillis
            }.coerceAtMost(dayHardEndMillis)

            val effStartLocal = Instant.ofEpochMilli(triggerMillis).atZone(zoneId).toLocalTime()
            val effEndLocal = Instant.ofEpochMilli(survivalMillis).atZone(zoneId).toLocalTime()
            val waitingPrevName = if (!draft.completed && activeUncompletedPrev != null) activeUncompletedPrev.name else null
            val fullSurv = fullSurvivals.getOrElse(pos) { dayHardEndMillis }

            results += ResolvedSlot(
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
                fullTargetSurvivalMillis = fullSurv,
                survivalDeadlineMillis = survivalMillis,
                earliestAllowedSignMillis = draft.earliestAllowedMillis,
                previousSignMillis = draft.prevSignForThis,
                completed = draft.completed,
                signTimeMillis = draft.signTs,
                impossibleToday = draft.impossible,
                missedWindow = missed,
                waitingPreviousSlotName = waitingPrevName
            )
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

        if (slot.impossibleToday) {
            return if (slot.previousSignMillis != null) {
                SignEligibility.ImpossibleToday(
                    previousSignMillis = slot.previousSignMillis,
                    requiredMinutes = clean.effectiveMinIntervalMinutes()
                )
            } else {
                SignEligibility.PastWindow(slot.name, slot.effectiveTimeRange())
            }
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
            if (nowMillis >= slot.latestDeadlineMillis) {
                return SignEligibility.PastWindow(slot.name, slot.effectiveTimeRange())
            }
        } else if (mode == CheckInRuleMode.FLEXIBLE_QUOTA) {
            if (nowMillis >= slot.latestDeadlineMillis) {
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

        if (clean.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL) {
            if (targetSlotIndex > 0 && minGapMinutes > 0) {
                val candTime = Instant.ofEpochMilli(candidateMillis).atZone(zoneId).toLocalTime()
                val baseStart = LocalTime.of(targetSpec.baseStartHour, targetSpec.baseStartMinute)
                if (candTime.isBefore(baseStart)) {
                    return "「${targetSpec.name}」打卡时间不能早于时段起点 ${String.format("%02d:%02d", targetSpec.baseStartHour, targetSpec.baseStartMinute)}"
                }
            }
            val rawEndMs = computeRawWindowEndMillis(
                today = today,
                endHour = targetSpec.baseEndHour,
                endMinute = targetSpec.baseEndMinute,
                mode = clean.resolvedMode(),
                zoneId = zoneId
            )
            if (candidateMillis >= rawEndMs) {
                return "「${targetSpec.name}」打卡时间不能超过最晚极限 ${formatSurvivalDeadlineHm(rawEndMs, zoneId)}"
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
