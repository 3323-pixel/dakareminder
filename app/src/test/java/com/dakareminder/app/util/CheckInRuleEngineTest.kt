package com.dakareminder.app.util

import com.dakareminder.app.data.TimePeriodSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class CheckInRuleEngineTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 12, 7)

    private fun ms(h: Int, m: Int, s: Int = 0): Long =
        LocalDateTime.of(today, LocalTime.of(h, m, s)).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun fixedMode_preservesLegacyWindowsWithoutCooldown() {
        val cfg = CheckInRuleConfig(mode = CheckInRuleMode.FIXED.storageValue)
        val periods = TimePeriodSettings.DEFAULT_PERIODS
        val signMap = mapOf(periods[0].stableId to ms(10, 55))

        val slots = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = signMap,
            today = today,
            nowMillis = ms(14, 25),
            zoneId = zone
        )

        assertEquals(3, slots.size)
        assertTrue(slots[0].completed)
        assertNull(slots[1].earliestAllowedSignMillis)
        assertEquals("14:20-17:00", slots[1].effectiveTimeRange())
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(slots[1], cfg, ms(14, 25), zone)
        )
    }

    @Test
    fun periodInterval_enforcesFourHourCeilingUnlock_andSuppressesAlarmDuringCooldown() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        // 上午在 10:30:20 打卡 -> 满 4 小时精确点为 14:30:20 -> 整分向上取整到 14:31:00
        val morningSign = ms(10, 30, 20)
        val signMap = mapOf(periods[0].stableId to morningSign)

        val slotsAt1300 = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = signMap,
            today = today,
            nowMillis = ms(13, 0),
            zoneId = zone
        )
        val afternoon = slotsAt1300[1]
        assertEquals(ms(14, 31, 0), afternoon.earliestAllowedSignMillis)
        assertEquals("14:31-18:00", afternoon.effectiveTimeRange())

        // 13:00 处于冷却期：提醒必须静默，手动点击必须触发 CooldownLocked
        assertFalse(afternoon.isActiveForReminder(ms(13, 0)))
        val elig1300 = CheckInRuleEngine.evaluateSignEligibility(afternoon, cfg, ms(13, 0), zone)
        assertTrue(elig1300 is CheckInRuleEngine.SignEligibility.CooldownLocked)
        assertEquals(ms(14, 31, 0), (elig1300 as CheckInRuleEngine.SignEligibility.CooldownLocked).unlockAtMillis)

        // 14:30:59 仍差 1 秒未满整分安全阈值：继续锁定
        assertTrue(
            CheckInRuleEngine.evaluateSignEligibility(afternoon, cfg, ms(14, 30, 59), zone)
                is CheckInRuleEngine.SignEligibility.CooldownLocked
        )

        // 14:31:00 正式解锁：提醒激活且允许打卡确认
        assertTrue(afternoon.isActiveForReminder(ms(14, 31, 0)))
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(afternoon, cfg, ms(14, 31, 0), zone)
        )
    }

    @Test
    fun periodInterval_earlyMorningPunch_stillWaitsForAfternoonPeriodStart() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        // 早上 07:10 提前打完上午卡 -> +4h 为 11:10，但下午时段 12:00 才开始，11:20 不能打下午卡
        val signMap = mapOf(periods[0].stableId to ms(7, 10))
        val slots = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = signMap,
            today = today,
            nowMillis = ms(11, 20),
            zoneId = zone
        )
        val afternoon = slots[1]
        assertEquals("12:00-18:00", afternoon.effectiveTimeRange())
        assertFalse(afternoon.isActiveForReminder(ms(11, 20)))

        val elig = CheckInRuleEngine.evaluateSignEligibility(afternoon, cfg, ms(11, 20), zone)
        assertTrue(elig is CheckInRuleEngine.SignEligibility.WaitingPeriodStart)
        assertEquals("12:00", (elig as CheckInRuleEngine.SignEligibility.WaitingPeriodStart).startText)
    }

    @Test
    fun periodInterval_missedMorning_unlocksAfternoonImmediatelyAt1200() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        // 上午漏打（emptyMap），当前已到 12:10 -> 下午必须无冷却立即开放并正常响铃
        val slots = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(12, 10),
            zoneId = zone
        )
        val afternoon = slots[1]
        assertNull(afternoon.earliestAllowedSignMillis)
        assertNull(afternoon.waitingPreviousSlotName)
        assertEquals("12:00-18:00", afternoon.effectiveTimeRange())
        assertTrue(afternoon.isActiveForReminder(ms(12, 10)))
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(afternoon, cfg, ms(12, 10), zone)
        )
    }

    @Test
    fun periodInterval_veryLateAfternoonPunch_marksEveningImpossibleToday() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        // 下午拖到 20:20 才打 -> +4h 为次日 00:20 -> 晚上槽位标记 impossibleToday
        val signMap = mapOf(
            periods[0].stableId to ms(9, 0),
            periods[1].stableId to ms(20, 20)
        )
        val slots = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = signMap,
            today = today,
            nowMillis = ms(21, 0),
            zoneId = zone
        )
        val evening = slots[2]
        assertTrue(evening.impossibleToday)
        assertFalse(evening.isActiveForReminder(ms(21, 0)))
        assertTrue(
            CheckInRuleEngine.evaluateSignEligibility(evening, cfg, ms(21, 0), zone)
                is CheckInRuleEngine.SignEligibility.ImpossibleToday
        )
    }

    @Test
    fun flexibleQuota_supportsSequentialSlots_minMaxInterval_andLateFirstPunchRecovery() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.FLEXIBLE_QUOTA.storageValue,
            dailyTargetCount = 3,
            minIntervalMinutes = 180, // 最短 3 小时
            maxIntervalMinutes = 240, // 最长不超 4 小时
            leadRemindMinutes = 30,
            dayStartHour = 8,
            dayEndHour = 23
        )

        // 16:00 仍未打第 1 次：第 1 次不能死锁过期，仍保持激活；第 2 次必须等待第 1 次
        val slotsLateFirst = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = emptyList(),
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(16, 0),
            zoneId = zone
        )
        assertEquals(3, slotsLateFirst.size)
        assertTrue(slotsLateFirst[0].isActiveForReminder(ms(16, 0)))
        assertFalse(slotsLateFirst[1].isActiveForReminder(ms(16, 0)))
        assertTrue(
            CheckInRuleEngine.evaluateSignEligibility(slotsLateFirst[1], cfg, ms(16, 0), zone)
                is CheckInRuleEngine.SignEligibility.WaitingPreviousSlot
        )

        // 第 1 次在 09:00 完成 -> 第 2 次最短 12:00 解锁，最长 13:00 截止（提前 30 分钟为 12:30，故 max(12:00, 12:30)=12:30 强提醒）
        val slotsAfterFirst = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = emptyList(),
            completedSignTimesByStableId = mapOf("flex_slot_0" to ms(9, 0)),
            today = today,
            nowMillis = ms(12, 10),
            zoneId = zone
        )
        val second = slotsAfterFirst[1]
        assertEquals(ms(12, 0), second.earliestAllowedSignMillis)
        assertEquals(ms(12, 30), second.exactStartTriggerMillis)
        // 12:10 已满 3h 最短间隔，用户主动打卡应当允许
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(second, cfg, ms(12, 10), zone)
        )
    }

    @Test
    fun validateCustomSignTime_validatesPreviousAndNextCompletedGaps() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        val existing = mapOf(
            periods[0].stableId to ms(9, 0),
            periods[1].stableId to ms(13, 30)
        )

        // 1. 不能晚于当前时间
        assertNotNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 1,
                candidateMillis = ms(15, 0),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = existing,
                today = today,
                nowMillis = ms(14, 0),
                zoneId = zone
            )
        )

        // 2. 校准下午打卡时间到 12:30（距上午 09:00 仅 3.5 小时 < 4 小时）-> 拒绝
        assertNotNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 1,
                candidateMillis = ms(12, 30),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = existing,
                today = today,
                nowMillis = ms(14, 0),
                zoneId = zone
            )
        )

        // 3. 校准上午打卡时间到 10:00（会导致与已记录的下午 13:30 间隔仅 3.5 小时 < 4 小时）-> 拒绝
        assertNotNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 0,
                candidateMillis = ms(10, 0),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = existing,
                today = today,
                nowMillis = ms(14, 0),
                zoneId = zone
            )
        )

        // 4. 校准上午打卡时间到 08:30（距下午 13:30 为 5 小时 >= 4 小时）-> 允许
        assertNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 0,
                candidateMillis = ms(8, 30),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = existing,
                today = today,
                nowMillis = ms(14, 0),
                zoneId = zone
            )
        )
    }

    @Test
    fun survivalDeadlines_exact1200Cutoff_dropsMaxAchievableFromThreeToTwo() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS

        // 1. 静态倒推极限时间：上午 12:00、下午 18:00、晚上 23:59
        val fullSurvivals = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(cfg, periods, today, zone)
        assertEquals("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[0].second, zone))
        assertEquals("18:00", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[1].second, zone))
        assertEquals("23:59", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[2].second, zone))

        // 2. 11:59:59 尚未超过 12:00：上午仍可打，今日最多可打满 3 次
        val slotsAt1159 = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(11, 59, 59),
            zoneId = zone
        )
        assertEquals(3, CheckInRuleEngine.computeMaxAchievableCountToday(slotsAt1159, ms(11, 59, 59)))
        assertTrue(slotsAt1159[0].isActiveForReminder(ms(11, 59, 59)))
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(slotsAt1159[0], cfg, ms(11, 59, 59), zone)
        )

        // 3. 到达 12:00:00（超过中午 12 点）：上午已超极限缺卡，今日最多仅剩 2 次，下午立即无缝开启
        val slotsAt1200 = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(12, 0, 0),
            zoneId = zone
        )
        assertEquals(2, CheckInRuleEngine.computeMaxAchievableCountToday(slotsAt1200, ms(12, 0, 0)))
        assertTrue(slotsAt1200[0].missedWindow)
        assertTrue(
            CheckInRuleEngine.evaluateSignEligibility(slotsAt1200[0], cfg, ms(12, 0, 0), zone)
                is CheckInRuleEngine.SignEligibility.PastWindow
        )
        assertTrue(slotsAt1200[1].isActiveForReminder(ms(12, 0, 0)))
        assertEquals(
            CheckInRuleEngine.SignEligibility.Allowed,
            CheckInRuleEngine.evaluateSignEligibility(slotsAt1200[1], cfg, ms(12, 0, 0), zone)
        )
    }

    @Test
    fun survivalDeadlines_backwardTightensWhenEveningEndsEarly_andFlexibleQuotaDegradesAfter1200() {
        // 场景 A：若当地规定晚上 21:00 截止，则下午为了给晚上留足 4 小时间隔，最晚极限自动从 18:00 收紧为 17:00
        val earlyEveningPeriods = listOf(
            CheckInRuleConfig.WIDE_THREE_PERIODS[0], // 08:00-12:00
            CheckInRuleConfig.WIDE_THREE_PERIODS[1], // 12:00-18:00
            CheckInRuleConfig.WIDE_THREE_PERIODS[2].copy(endHour = 21, endMinute = 0) // 18:00-21:00
        )
        val periodCfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val surv = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(periodCfg, earlyEveningPeriods, today, zone)
        assertEquals("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[0].second, zone))
        assertEquals("17:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[1].second, zone))
        assertEquals("21:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[2].second, zone))

        // 场景 B：全天按次（08:00-20:00 打满 3 次，间隔 4 小时）-> 三次极限分别为 12:00、16:00、20:00
        val flexCfg = CheckInRuleConfig(
            mode = CheckInRuleMode.FLEXIBLE_QUOTA.storageValue,
            dailyTargetCount = 3,
            minIntervalMinutes = 240,
            dayStartHour = 8,
            dayStartMinute = 0,
            dayEndHour = 20,
            dayEndMinute = 0
        )
        val flexBefore12 = CheckInRuleEngine.resolveTodaySlots(
            config = flexCfg,
            configuredPeriods = emptyList(),
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(11, 30),
            zoneId = zone
        )
        assertEquals(3, CheckInRuleEngine.computeMaxAchievableCountToday(flexBefore12, ms(11, 30)))
        assertEquals("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[0].survivalDeadlineMillis, zone))
        assertEquals("16:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[1].survivalDeadlineMillis, zone))
        assertEquals("20:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[2].survivalDeadlineMillis, zone))

        // 12:01 仍未打第 1 次：第 3 次立即变为 impossibleToday，最多只能打 2 次，第 1 次保 2 次的极限自动变为 16:00
        val flexAfter12 = CheckInRuleEngine.resolveTodaySlots(
            config = flexCfg,
            configuredPeriods = emptyList(),
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(12, 1),
            zoneId = zone
        )
        assertEquals(2, CheckInRuleEngine.computeMaxAchievableCountToday(flexAfter12, ms(12, 1)))
        assertTrue(flexAfter12[2].impossibleToday)
        assertEquals("16:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexAfter12[0].survivalDeadlineMillis, zone))
    }

    @Test
    fun backdateMorningAfter1200_restoresThreeQuota_andLocksAfternoonCooldown() {
        val cfg = CheckInRuleConfig(
            mode = CheckInRuleMode.PERIOD_INTERVAL.storageValue,
            minIntervalMinutes = 240
        )
        val periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        val now1205 = ms(12, 5)

        // 12:05 尝试把上午时间填为 12:00 或 12:02 -> 必须拒绝（已超上午 12:00 极限）
        assertNotNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 0,
                candidateMillis = ms(12, 0),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = emptyMap(),
                today = today,
                nowMillis = now1205,
                zoneId = zone
            )
        )

        // 12:05 补记实际在 11:50 已打完的上午卡 -> 允许通过，且下午立即进入 4 小时冷却（15:50 解锁），可打次数恢复为 3/3
        assertNull(
            CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = 0,
                candidateMillis = ms(11, 50),
                config = cfg,
                configuredPeriods = periods,
                existingSignTimesByStableId = emptyMap(),
                today = today,
                nowMillis = now1205,
                zoneId = zone
            )
        )

        val resolvedAfterBackdate = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = mapOf(periods[0].stableId to ms(11, 50)),
            today = today,
            nowMillis = now1205,
            zoneId = zone
        )
        assertEquals(3, CheckInRuleEngine.computeMaxAchievableCountToday(resolvedAfterBackdate, now1205))
        assertEquals(ms(15, 50), resolvedAfterBackdate[1].earliestAllowedSignMillis)
        assertFalse(resolvedAfterBackdate[1].isActiveForReminder(now1205))

        // 验证临近极限 15 分钟时的全屏强提醒标题与文案升级
        val slotsAt1145 = CheckInRuleEngine.resolveTodaySlots(
            config = cfg,
            configuredPeriods = periods,
            completedSignTimesByStableId = emptyMap(),
            today = today,
            nowMillis = ms(11, 45),
            zoneId = zone
        ).map { s ->
            SignChecker.TimePeriod(
                stableId = s.stableId,
                name = s.name,
                startHour = s.effectiveStartHour,
                startMinute = s.effectiveStartMinute,
                endHour = s.effectiveEndHour,
                endMinute = s.effectiveEndMinute,
                signIndex = s.index,
                exactStartTriggerMillis = s.exactStartTriggerMillis,
                latestDeadlineMillis = s.latestDeadlineMillis,
                fullTargetSurvivalMillis = s.fullTargetSurvivalMillis,
                survivalDeadlineMillis = s.survivalDeadlineMillis,
                earliestAllowedSignMillis = s.earliestAllowedSignMillis,
                completed = s.completed,
                impossibleToday = s.impossibleToday,
                missedWindow = s.missedWindow
            )
        }
        val (urgentTitle, urgentMsg) = CheckInRuleEngine.buildAlarmTitleAndMessage(
            targetPeriod = slotsAt1145[0],
            allPeriods = slotsAt1145,
            ruleCfg = cfg,
            nowMillis = ms(11, 45)
        )
        assertEquals("极限时间预警", urgentTitle)
        assertTrue(urgentMsg.contains("12:00"))
        assertTrue(urgentMsg.contains("15 分钟"))
    }
}
