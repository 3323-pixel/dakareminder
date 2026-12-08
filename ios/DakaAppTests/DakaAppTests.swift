import XCTest
@testable import DakaApp

final class DakaAppTests: XCTestCase {
    private let fifteenMin = 15

    // MARK: - FollowUpTiming Tests (1:1 Android FollowUpTimingTest)

    func testSlightlyEarlyFollowUpIsNotBlockedByInterval() {
        let lastReminded: Int64 = 1_000_000
        let intervalMs = Int64(fifteenMin) * 60 * 1000
        let almostDue = lastReminded + intervalMs - 8_000
        XCTAssertFalse(FollowUpTiming.isStillInInterval(nowMillis: almostDue, lastRemindedAt: lastReminded, intervalMinutes: fifteenMin))
    }

    func testFiveMinutesAfterRemindIsStillBlocked() {
        let lastReminded: Int64 = 1_000_000
        let fiveMinutesLater = lastReminded + 5 * 60 * 1000
        XCTAssertTrue(FollowUpTiming.isStillInInterval(nowMillis: fiveMinutesLater, lastRemindedAt: lastReminded, intervalMinutes: fifteenMin))
    }

    func testNeverRemindedIsNotInInterval() {
        XCTAssertFalse(FollowUpTiming.isStillInInterval(nowMillis: 1_000_000, lastRemindedAt: 0, intervalMinutes: fifteenMin))
    }

    func testNextTriggerFromNowWhenNoLastRemind() {
        let now: Int64 = 5_000_000
        XCTAssertEqual(
            now + Int64(fifteenMin) * 60 * 1000,
            FollowUpTiming.nextTriggerMillis(nowMillis: now, intervalMinutes: fifteenMin, lastRemindedAt: 0)
        )
    }

    func testNextTriggerKeepsOriginalSecondInsteadOfFlooring() {
        let lastReminded: Int64 = 1_000_008_000
        let now = lastReminded + 1_000
        XCTAssertEqual(
            lastReminded + Int64(fifteenMin) * 60 * 1000,
            FollowUpTiming.nextTriggerMillis(nowMillis: now, intervalMinutes: fifteenMin, lastRemindedAt: lastReminded)
        )
    }

    func testRestoreAndMissedFollowUpRetry() {
        let now: Int64 = 1_000_000
        let saved = now + 60_000
        let periodEnd = now + 10 * 60 * 1000
        XCTAssertEqual(saved, FollowUpTiming.restoreTriggerMillis(nowMillis: now, savedTriggerMillis: saved, periodEndMillis: periodEnd))
        XCTAssertEqual(-1, FollowUpTiming.restoreTriggerMillis(nowMillis: now, savedTriggerMillis: now - 1, periodEndMillis: periodEnd))
        XCTAssertEqual(now + 5_000, FollowUpTiming.missedFollowUpRetryMillis(nowMillis: now, savedTriggerMillis: now - 1_000, periodEndMillis: periodEnd))
    }

    // MARK: - ForcedAlarmPolicy Tests (1:1 Android ForcedAlarmPolicyTest)

    func testForcedAlarmPolicyRules() {
        XCTAssertTrue(ForcedAlarmPolicy.shouldShowOverlayFallback(isAlarmRunning: true, activityShownThisSession: false))
        XCTAssertFalse(ForcedAlarmPolicy.shouldShowOverlayFallback(isAlarmRunning: true, activityShownThisSession: true))
        XCTAssertFalse(ForcedAlarmPolicy.shouldShowOverlayFallback(isAlarmRunning: false, activityShownThisSession: false))
        XCTAssertEqual(120_000, ForcedAlarmPolicy.MAX_RING_DURATION_MS)
        XCTAssertFalse(ForcedAlarmPolicy.activityShownThisSession("无"))
        XCTAssertTrue(ForcedAlarmPolicy.activityShownThisSession("2026-11-18 09:30:00"))
    }

    // MARK: - TimePeriodSettings Validation & Overlap Tests

    func testTimePeriodValidationAndOverlap() {
        let invalidRange = TimePeriodSettings.PeriodConfig(
            stableId: "test_1",
            index: 3,
            name: "测试",
            startHour: 11,
            startMinute: 0,
            endHour: 10,
            endMinute: 0
        )
        XCTAssertEqual("开始时间必须早于结束时间", TimePeriodSettings.validatePeriodStatic(invalidRange))

        let overlapConfig = TimePeriodSettings.PeriodConfig(
            stableId: "test_2",
            index: 3,
            name: "冲突时段",
            startHour: 10,
            startMinute: 0,
            endHour: 11,
            endMinute: 30
        )
        let overlapErr = TimePeriodSettings.validateNoOverlap(overlapConfig, all: TimePeriodSettings.DEFAULT_PERIODS)
        XCTAssertNotNil(overlapErr)
        XCTAssertTrue(overlapErr?.contains("早上") == true)

        let slot = TimePeriodSettings.findFirstAvailableSlot(periods: TimePeriodSettings.DEFAULT_PERIODS)
        XCTAssertEqual(0, slot?.startMinutes)
        XCTAssertEqual(60, slot?.endMinutes)
    }

    // MARK: - ManualSignManager Daily Sign & New Day Reset

    func testManualSignRecordAndDailyReset() throws {
        let suiteName = "test_manual_sign_\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let periodSettings = TimePeriodSettings(defaults: defaults)
        let manager = ManualSignManager(defaults: defaults, timePeriodSettings: periodSettings)

        let day1 = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-18 09:45:00")!
        XCTAssertEqual(0, manager.getTodaySignCount(now: day1))

        let res1 = try manager.recordSign(0, now: day1).get()
        XCTAssertEqual(1, res1.totalCount)
        XCTAssertTrue(manager.isPeriodCompleted(0, now: day1))

        // 同一天重复打卡应报错
        let duplicate = manager.recordSign(0, now: day1)
        XCTAssertThrowsError(try duplicate.get())

        // 跨天自动清零
        let day2 = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-19 08:00:00")!
        XCTAssertEqual(0, manager.getTodaySignCount(now: day2))
        XCTAssertFalse(manager.isPeriodCompleted(0, now: day2))
    }

    // MARK: - ReminderCountdown & Weekly TemporaryReminder

    func testCountdownAndWeeklyReminder() {
        let morningActive = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-18 09:40:00")!
        let textActive = ReminderCountdown.calculateNextReminderText(
            currentDate: morningActive,
            allCount: 3,
            signCount: 0,
            completedIndices: [],
            periods: TimePeriodSettings.DEFAULT_PERIODS,
            checkIntervalMinutes: 15
        )
        XCTAssertEqual("15分0秒后检查", textActive)

        let beforeAfternoon = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-18 14:00:00")!
        let textNext = ReminderCountdown.calculateNextReminderText(
            currentDate: beforeAfternoon,
            allCount: 3,
            signCount: 1,
            completedIndices: [0],
            periods: TimePeriodSettings.DEFAULT_PERIODS,
            checkIntervalMinutes: 15
        )
        XCTAssertEqual("20分0秒后开始", textNext)

        // 2026-11-18 是周三 (isoWeekday = 3)，测试每周五 (5) 的下次发生时间
        let weekly = TemporaryReminder(
            id: "w1",
            title: "周报",
            dateTime: "2026-11-18T10:00",
            advanceMinutes: 30,
            repeatType: TemporaryReminder.REPEAT_WEEKLY,
            weeklyDays: [5]
        )
        let nextFri = weekly.nextOccurrenceFrom(now: morningActive)
        XCTAssertEqual("2026-11-20", DateUtils.todayString(from: nextFri))
        XCTAssertEqual("每周五", weekly.getDisplayRepeatText())
    }

    @MainActor
    func testCapabilityLevelGradingAndKeepAlive() {
        XCTAssertEqual("A+", ReminderCapability.levelFor(notifications: true, sound: true, lockScreen: true, systemAlarmAuthorized: true, keepAliveActive: true))
        XCTAssertEqual("A", ReminderCapability.levelFor(notifications: true, sound: true, lockScreen: true, systemAlarmAuthorized: false, keepAliveActive: true))
        XCTAssertEqual("B", ReminderCapability.levelFor(notifications: true, sound: true, lockScreen: true, systemAlarmAuthorized: false, keepAliveActive: false))
        XCTAssertEqual("D", ReminderCapability.levelFor(notifications: false, sound: false, lockScreen: false, systemAlarmAuthorized: false, keepAliveActive: false))

        SettingsRepository.shared.isRemindersEnabled = true
        SettingsRepository.shared.isBackgroundEnhancementEnabled = true
        KeepAliveAudioService.shared.startIfNeeded()
        XCTAssertTrue(KeepAliveAudioService.shared.isKeepAliveRunning)
    }

    // MARK: - iOS UX Helpers & Volume Threshold Tests

    func testTwoDigitInputHelperSanitizeAndZeroPad() {
        // 已有两位 "09" 时直接输入 "1"，应智能替换为 "1" 而不是卡死在 "09"
        XCTAssertEqual("1", TwoDigitInputHelper.sanitize(oldValue: "09", newValue: "091"))
        // 退格后正常保留单数字
        XCTAssertEqual("0", TwoDigitInputHelper.sanitize(oldValue: "09", newValue: "0"))
        // 继续输入补齐两位
        XCTAssertEqual("10", TwoDigitInputHelper.sanitize(oldValue: "1", newValue: "10"))
        // 过滤非数字字符
        XCTAssertEqual("23", TwoDigitInputHelper.sanitize(oldValue: "", newValue: "2a3b"))
        // 失焦自动补零
        XCTAssertEqual("08", TwoDigitInputHelper.zeroPadded("8"))
        XCTAssertEqual("00", TwoDigitInputHelper.zeroPadded("0"))
        XCTAssertEqual("15", TwoDigitInputHelper.zeroPadded("15"))
        XCTAssertEqual("", TwoDigitInputHelper.zeroPadded(""))
    }

    @MainActor
    func testLowVolumeThresholdDetection() {
        XCTAssertTrue(AlarmManagerService.isVolumeTooLow(0.0))
        XCTAssertTrue(AlarmManagerService.isVolumeTooLow(0.14))
        XCTAssertFalse(AlarmManagerService.isVolumeTooLow(0.15))
        XCTAssertFalse(AlarmManagerService.isVolumeTooLow(0.5))
        XCTAssertFalse(AlarmManagerService.isVolumeTooLow(1.0))
    }

    // MARK: - 方案 A 全国打卡平台模式 & 纯本地 30 天历史记录单测

    func testSignAppOptionUniversalModes() {
        let manual = SignAppOption.manualOnlyOption
        XCTAssertTrue(manual.isManualOnly)
        XCTAssertEqual("去官方平台", manual.goSignButtonTitle)

        XCTAssertNil(SignAppOption.shortcutOption(name: "   "))
        let shortcut = SignAppOption.shortcutOption(name: "打开本地打卡")
        XCTAssertNotNil(shortcut)
        XCTAssertTrue(shortcut?.isShortcut == true)
        XCTAssertEqual("打开本地打卡", shortcut?.shortcutName)
        XCTAssertTrue(shortcut?.urlScheme.hasPrefix("shortcuts://run-shortcut?name=") == true)

        XCTAssertNil(SignAppOption.webOption(urlString: ""))
        XCTAssertNil(SignAppOption.webOption(urlString: "not a url"))
        let webAuto = SignAppOption.webOption(urlString: "example.gov.cn/checkin", customLabel: "地方平台")
        XCTAssertEqual("https://example.gov.cn/checkin", webAuto?.urlScheme)
        XCTAssertEqual("地方平台", webAuto?.label)
        XCTAssertTrue(webAuto?.isWebURL == true)
    }

    func testManualSignThirtyDayHistoryArchiving() throws {
        let suiteName = "test_history_\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let periodSettings = TimePeriodSettings(defaults: defaults)
        let manager = ManualSignManager(defaults: defaults, timePeriodSettings: periodSettings)

        let day1 = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-24 09:40:00")!
        _ = try manager.recordSign(0, now: day1).get()

        // 跨到第 2 天后，第 1 天的完成与未完成记录应完整归档在本地历史里
        let day2 = DateUtils.dateTimeSecondsFormatter.date(from: "2026-11-25 10:00:00")!
        let history = manager.getHistoryEntries(limit: 30, now: day2)
        XCTAssertEqual(2, history.count)
        XCTAssertEqual("2026-11-25", history[0].date)
        XCTAssertEqual(0, history[0].completedCount)
        XCTAssertEqual("2026-11-24", history[1].date)
        XCTAssertEqual(1, history[1].completedCount)
        XCTAssertTrue(history[1].items.first?.completed == true)
        XCTAssertNotNil(history[1].items.first?.signTime)
    }

    @MainActor
    func testRemindersToggleTwoStepConfirmationFlow() {
        let vm = DakaViewModel()
        let original = vm.remindersEnabled
        defer { vm.setRemindersEnabled(original) }

        vm.setRemindersEnabled(true)
        let token0 = vm.remindersToggleResetToken

        // Step 1: 点击关闭总开关 -> 不直接关闭，进入原生 Alert 二次确认，并刷新开关重置 token
        vm.requestRemindersToggle(false)
        XCTAssertTrue(vm.remindersEnabled)
        XCTAssertTrue(vm.showRemindersToggleAlert)
        XCTAssertEqual(vm.pendingRemindersToggleTarget, false)
        XCTAssertNil(vm.pendingRemindersToggleCaptcha)
        XCTAssertNotEqual(vm.remindersToggleResetToken, token0)

        // 取消后保持开启
        vm.cancelRemindersToggleFlow()
        XCTAssertTrue(vm.remindersEnabled)
        XCTAssertFalse(vm.showRemindersToggleAlert)
        XCTAssertNil(vm.pendingRemindersToggleCaptcha)

        // 模拟 SwiftUI 顺序 A：按钮回调先执行，随后 Alert 绑定置 false -> 验证码不能被清空
        vm.requestRemindersToggle(false)
        vm.proceedRemindersToggleToCaptcha()
        vm.showRemindersToggleAlert = false
        XCTAssertTrue(vm.remindersEnabled)
        XCTAssertEqual(vm.pendingRemindersToggleCaptcha, false)

        // 模拟 SwiftUI 顺序 B：Alert 绑定先置 false，随后按钮回调执行 -> 验证码依然正常弹出
        vm.cancelRemindersToggleFlow()
        vm.requestRemindersToggle(false)
        vm.showRemindersToggleAlert = false
        vm.proceedRemindersToggleToCaptcha()
        XCTAssertTrue(vm.remindersEnabled)
        XCTAssertEqual(vm.pendingRemindersToggleCaptcha, false)

        vm.confirmRemindersToggleCaptcha()
        XCTAssertFalse(vm.remindersEnabled)
        XCTAssertNil(vm.pendingRemindersToggleCaptcha)
    }

    @MainActor
    func testAlarmStartAndStopClearsActiveAlarmImmediately() {
        SettingsRepository.shared.isRemindersEnabled = true
        let svc = AlarmManagerService.shared
        svc.stopAlarm(recordDismiss: false)

        svc.startAlarm(title: "测试提醒", message: "10秒测试")
        XCTAssertTrue(svc.isRinging)
        XCTAssertNotNil(svc.activeAlarm)

        svc.stopAlarm(recordDismiss: false)
        XCTAssertFalse(svc.isRinging)
        XCTAssertNil(svc.activeAlarm)
    }

    // MARK: - CheckInRuleEngine & ManualSignManager v1.15 Parity Tests

    private func testCalendar() -> Calendar {
        var cal = Calendar(identifier: .gregorian)
        cal.locale = Locale(identifier: "zh_CN")
        cal.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        return cal
    }

    private func testDay() -> Date {
        let cal = testCalendar()
        return cal.date(from: DateComponents(year: 2026, month: 12, day: 7, hour: 0, minute: 0, second: 0))!
    }

    private func ms(_ h: Int, _ m: Int, _ s: Int = 0) -> Int64 {
        CheckInRuleEngine.combineMillis(day: testDay(), hour: h, minute: m, second: s, calendar: testCalendar())
    }

    func testFixedModePreservesLegacyWindowsWithoutCooldown() {
        let cal = testCalendar()
        let day = testDay()
        let cfg = CheckInRuleConfig(mode: CheckInRuleMode.fixed.storageValue)
        let periods = TimePeriodSettings.DEFAULT_PERIODS
        let signMap = [periods[0].stableId: ms(10, 55)]

        let slots = CheckInRuleEngine.resolveTodaySlots(
            config: cfg,
            configuredPeriods: periods,
            completedSignTimesByStableId: signMap,
            day: day,
            nowMillis: ms(14, 25),
            calendar: cal
        )

        XCTAssertEqual(3, slots.count)
        XCTAssertTrue(slots[0].completed)
        XCTAssertNil(slots[1].earliestAllowedSignMillis)
        XCTAssertEqual("14:20-17:00", slots[1].effectiveTimeRange())
        XCTAssertEqual(.allowed, CheckInRuleEngine.evaluateSignEligibility(slot: slots[1], config: cfg, nowMillis: ms(14, 25), calendar: cal))
    }

    func testPeriodIntervalFourHourCeilingUnlockAndCooldownSuppression() {
        let cal = testCalendar()
        let day = testDay()
        let cfg = CheckInRuleConfig(mode: CheckInRuleMode.periodInterval.storageValue, minIntervalMinutes: 240)
        let periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        // 上午 10:30:20 打卡 -> +4h = 14:30:20 -> 整分向上取整为 14:31:00
        let signMap = [periods[0].stableId: ms(10, 30, 20)]

        let slotsAt1300 = CheckInRuleEngine.resolveTodaySlots(
            config: cfg,
            configuredPeriods: periods,
            completedSignTimesByStableId: signMap,
            day: day,
            nowMillis: ms(13, 0),
            calendar: cal
        )
        let afternoon = slotsAt1300[1]
        XCTAssertEqual(ms(14, 31, 0), afternoon.earliestAllowedSignMillis)
        XCTAssertEqual("14:31-18:00", afternoon.effectiveTimeRange())
        XCTAssertFalse(afternoon.isActiveForReminder(nowMillis: ms(13, 0)))

        let elig1300 = CheckInRuleEngine.evaluateSignEligibility(slot: afternoon, config: cfg, nowMillis: ms(13, 0), calendar: cal)
        if case let .cooldownLocked(unlockAt, _, _) = elig1300 {
            XCTAssertEqual(ms(14, 31, 0), unlockAt)
        } else {
            XCTFail("Expected cooldownLocked at 13:00")
        }

        // 14:30:59 仍差 1 秒：继续锁定
        if case .cooldownLocked = CheckInRuleEngine.evaluateSignEligibility(slot: afternoon, config: cfg, nowMillis: ms(14, 30, 59), calendar: cal) {
            // expected
        } else {
            XCTFail("Expected cooldownLocked at 14:30:59")
        }

        // 14:31:00 正式解锁
        XCTAssertTrue(afternoon.isActiveForReminder(nowMillis: ms(14, 31, 0)))
        XCTAssertEqual(.allowed, CheckInRuleEngine.evaluateSignEligibility(slot: afternoon, config: cfg, nowMillis: ms(14, 31, 0), calendar: cal))
    }

    func testPeriodIntervalEarlyMorningPunchStillWaitsForAfternoonStart() {
        let cal = testCalendar()
        let day = testDay()
        let cfg = CheckInRuleConfig(mode: CheckInRuleMode.periodInterval.storageValue, minIntervalMinutes: 240)
        let periods = CheckInRuleConfig.WIDE_THREE_PERIODS
        let signMap = [periods[0].stableId: ms(7, 10)]

        let slots = CheckInRuleEngine.resolveTodaySlots(
            config: cfg,
            configuredPeriods: periods,
            completedSignTimesByStableId: signMap,
            day: day,
            nowMillis: ms(11, 20),
            calendar: cal
        )
        let afternoon = slots[1]
        XCTAssertEqual("12:00-18:00", afternoon.effectiveTimeRange())
        XCTAssertFalse(afternoon.isActiveForReminder(nowMillis: ms(11, 20)))
        XCTAssertEqual(
            .waitingPeriodStart(periodName: "下午", startText: "12:00"),
            CheckInRuleEngine.evaluateSignEligibility(slot: afternoon, config: cfg, nowMillis: ms(11, 20), calendar: cal)
        )
    }

    func testSurvivalDeadlinesExact1200CutoffDropsMaxAchievableFromThreeToTwo() {
        let cal = testCalendar()
        let day = testDay()
        let cfg = CheckInRuleConfig(mode: CheckInRuleMode.periodInterval.storageValue, minIntervalMinutes: 240)
        let periods = CheckInRuleConfig.WIDE_THREE_PERIODS

        let fullSurvivals = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(
            config: cfg,
            configuredPeriods: periods,
            day: day,
            calendar: cal
        )
        XCTAssertEqual("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[0].deadlineMillis, calendar: cal))
        XCTAssertEqual("18:00", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[1].deadlineMillis, calendar: cal))
        XCTAssertEqual("23:59", CheckInRuleEngine.formatSurvivalDeadlineHm(fullSurvivals[2].deadlineMillis, calendar: cal))

        // 11:59:59 仍可打满 3 次
        let slots1159 = CheckInRuleEngine.resolveTodaySlots(
            config: cfg,
            configuredPeriods: periods,
            completedSignTimesByStableId: [:],
            day: day,
            nowMillis: ms(11, 59, 59),
            calendar: cal
        )
        XCTAssertEqual(3, CheckInRuleEngine.computeMaxAchievableCountToday(slots: slots1159, nowMillis: ms(11, 59, 59)))
        XCTAssertTrue(slots1159[0].isActiveForReminder(nowMillis: ms(11, 59, 59)))

        // 12:00:00 超过上午极限：可打上限立即降为 2 次，下午无缝开启
        let slots1200 = CheckInRuleEngine.resolveTodaySlots(
            config: cfg,
            configuredPeriods: periods,
            completedSignTimesByStableId: [:],
            day: day,
            nowMillis: ms(12, 0, 0),
            calendar: cal
        )
        XCTAssertEqual(2, CheckInRuleEngine.computeMaxAchievableCountToday(slots: slots1200, nowMillis: ms(12, 0, 0)))
        XCTAssertTrue(slots1200[0].missedWindow)
        XCTAssertTrue(slots1200[1].isActiveForReminder(nowMillis: ms(12, 0, 0)))
        XCTAssertEqual(.allowed, CheckInRuleEngine.evaluateSignEligibility(slot: slots1200[1], config: cfg, nowMillis: ms(12, 0, 0), calendar: cal))
    }

    func testBackwardSurvivalTighteningAndFlexibleQuotaDegradation() {
        let cal = testCalendar()
        let day = testDay()

        // 晚上 21:00 截止 -> 下午最晚极限自动从 18:00 倒推收紧至 17:00
        var earlyEvening = CheckInRuleConfig.WIDE_THREE_PERIODS[2]
        earlyEvening.endHour = 21
        earlyEvening.endMinute = 0
        let customPeriods = [
            CheckInRuleConfig.WIDE_THREE_PERIODS[0],
            CheckInRuleConfig.WIDE_THREE_PERIODS[1],
            earlyEvening
        ]
        let periodCfg = CheckInRuleConfig(mode: CheckInRuleMode.periodInterval.storageValue, minIntervalMinutes: 240)
        let surv = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(config: periodCfg, configuredPeriods: customPeriods, day: day, calendar: cal)
        XCTAssertEqual("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[0].deadlineMillis, calendar: cal))
        XCTAssertEqual("17:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[1].deadlineMillis, calendar: cal))
        XCTAssertEqual("21:00", CheckInRuleEngine.formatSurvivalDeadlineHm(surv[2].deadlineMillis, calendar: cal))

        // 全天按次（08:00-20:00 打满 3 次，间隔 4 小时）-> 12:00 / 16:00 / 20:00
        let flexCfg = CheckInRuleConfig(
            mode: CheckInRuleMode.flexibleQuota.storageValue,
            minIntervalMinutes: 240,
            dailyTargetCount: 3,
            dayStartHour: 8,
            dayStartMinute: 0,
            dayEndHour: 20,
            dayEndMinute: 0
        )
        let flexBefore12 = CheckInRuleEngine.resolveTodaySlots(
            config: flexCfg,
            configuredPeriods: [],
            completedSignTimesByStableId: [:],
            day: day,
            nowMillis: ms(11, 30),
            calendar: cal
        )
        XCTAssertEqual(3, CheckInRuleEngine.computeMaxAchievableCountToday(slots: flexBefore12, nowMillis: ms(11, 30)))
        XCTAssertEqual("12:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[0].survivalDeadlineMillis, calendar: cal))
        XCTAssertEqual("16:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[1].survivalDeadlineMillis, calendar: cal))
        XCTAssertEqual("20:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexBefore12[2].survivalDeadlineMillis, calendar: cal))

        // 12:01 未打第 1 次 -> 第 3 次变为 impossibleToday，最多剩 2 次，第 1 次保 2 次的极限自动变为 16:00
        let flexAfter12 = CheckInRuleEngine.resolveTodaySlots(
            config: flexCfg,
            configuredPeriods: [],
            completedSignTimesByStableId: [:],
            day: day,
            nowMillis: ms(12, 1),
            calendar: cal
        )
        XCTAssertEqual(2, CheckInRuleEngine.computeMaxAchievableCountToday(slots: flexAfter12, nowMillis: ms(12, 1)))
        XCTAssertTrue(flexAfter12[2].impossibleToday)
        XCTAssertEqual("16:00", CheckInRuleEngine.formatSurvivalDeadlineHm(flexAfter12[0].survivalDeadlineMillis, calendar: cal))
    }

    func testBackdateAfter1200CalibrationAndUrgentAlarmCopy() throws {
        let suiteName = "test_interval_backdate_\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let periodSettings = TimePeriodSettings(defaults: defaults)
        periodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
        let settingsRepo = SettingsRepository(defaults: defaults)
        settingsRepo.checkInRuleConfig = CheckInRuleConfig(
            mode: CheckInRuleMode.periodInterval.storageValue,
            minIntervalMinutes: 240
        )
        let manager = ManualSignManager(defaults: defaults, timePeriodSettings: periodSettings, settingsRepository: settingsRepo)

        let now1205 = DateUtils.dateTimeSecondsFormatter.date(from: "2026-12-07 12:05:00")!
        let bad1200 = DateUtils.millis(DateUtils.dateTimeSecondsFormatter.date(from: "2026-12-07 12:00:00")!)
        let good1150 = DateUtils.millis(DateUtils.dateTimeSecondsFormatter.date(from: "2026-12-07 11:50:00")!)
        let cal1130 = DateUtils.millis(DateUtils.dateTimeSecondsFormatter.date(from: "2026-12-07 11:30:00")!)

        // 12:05 补记 12:00 -> 超过上午最晚极限，必须报错拦截
        XCTAssertThrowsError(try manager.recordSign(0, customSignTimeMillis: bad1200, now: now1205).get())

        // 12:05 补记真实 11:50 已打的早卡 -> 成功恢复 3/3 名额，且下午自动锁定至 15:50
        _ = try manager.recordSign(0, customSignTimeMillis: good1150, now: now1205).get()
        let records1 = manager.getTodayRecords(now: now1205)
        XCTAssertTrue(records1[0].completed)
        XCTAssertEqual("15:50", CheckInRuleEngine.formatMillisHm(records1[1].earliestAllowedSignMillis!))

        // 倒计时在冷却期应提示“满间隔可打”
        let cdText = ReminderCountdown.calculateNextReminderText(
            currentDate: now1205,
            allCount: 3,
            signCount: 1,
            records: records1,
            checkIntervalMinutes: 15
        )
        XCTAssertTrue(cdText.contains("后满间隔可打"))

        // 校准早卡时间为 11:30 -> 下午解锁时间自动前移至 15:30
        _ = try manager.updateCompletedSignTime(0, newSignTimeMillis: cal1130, now: now1205).get()
        let records2 = manager.getTodayRecords(now: now1205)
        XCTAssertEqual("15:30", CheckInRuleEngine.formatMillisHm(records2[1].earliestAllowedSignMillis!))

        // 临近极限 15 分钟强提醒标题与文案验证
        let cal = testCalendar()
        let slots1145 = CheckInRuleEngine.resolveTodaySlots(
            config: settingsRepo.checkInRuleConfig,
            configuredPeriods: CheckInRuleConfig.WIDE_THREE_PERIODS,
            completedSignTimesByStableId: [:],
            day: testDay(),
            nowMillis: ms(11, 45),
            calendar: cal
        )
        let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
            targetSlot: slots1145[0],
            allSlots: slots1145,
            ruleCfg: settingsRepo.checkInRuleConfig,
            nowMillis: ms(11, 45),
            calendar: cal
        )
        XCTAssertEqual("极限时间预警", built.title)
        XCTAssertTrue(built.message.contains("12:00"))
        XCTAssertTrue(built.message.contains("15 分钟"))
    }
}
