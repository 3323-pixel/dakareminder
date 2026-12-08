import BackgroundTasks
import Foundation
import UserNotifications

/// 四重立体防漏调度核心（v1.15 升级版，支持固定时段 / 早中晚+间隔 / 全天按次 + 30/15/5 分钟极限冲刺预警）：
/// 1) iOS 26 AlarmKit 系统级闹钟（突破静音开关与专注模式、锁屏全屏弹窗）；
/// 2) UNUserNotificationCenter 双视界调度：
///    - 永不过期每日循环锚点（repeats: true，智能避让当日 <4 小时冷却期防误响）；
///    - 未来 30 小时全时段高密补提醒网格 + 最晚极限前 30/15/5 分钟三级强预警；
///    - 非 AlarmKit 机型近期关键节点 3 连波（T+0s / T+30s / T+60s）接力响铃；
/// 3) BGAppRefreshTask 后台巡检 + Server酱守护人极限前 15 分钟预警；
/// 4) EventKit 系统“提醒事项”可选同步兜底。
final class NotificationScheduler {
    static let shared = NotificationScheduler()

    static let CATEGORY_PERIOD_ALARM = "DAKA_PERIOD_ALARM"
    static let CATEGORY_TEMP_ALARM = "DAKA_TEMP_ALARM"

    static let ACTION_GO_SIGN = "ACTION_GO_SIGN"
    static let ACTION_DISMISS = "ACTION_DISMISS"
    static let ACTION_TEMP_COMPLETE = "ACTION_TEMP_COMPLETE"
    static let ACTION_TEMP_SNOOZE = "ACTION_TEMP_SNOOZE"

    static let TEST_NOTIFICATION_ID = "daka_test_10s_alarm"
    static let IMMEDIATE_WAKE_ID = "daka_immediate_wake_banner"

    private let center = UNUserNotificationCenter.current()
    private let defaults = UserDefaults.standard

    private init() {}

    func registerCategories() {
        let goSignAction = UNNotificationAction(
            identifier: Self.ACTION_GO_SIGN,
            title: "去打卡",
            options: [.foreground]
        )
        let dismissAction = UNNotificationAction(
            identifier: Self.ACTION_DISMISS,
            title: "我知道了",
            options: [.destructive]
        )
        let periodCategory = UNNotificationCategory(
            identifier: Self.CATEGORY_PERIOD_ALARM,
            actions: [goSignAction, dismissAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )

        let completeAction = UNNotificationAction(
            identifier: Self.ACTION_TEMP_COMPLETE,
            title: "完成本次",
            options: [.foreground]
        )
        let snoozeAction = UNNotificationAction(
            identifier: Self.ACTION_TEMP_SNOOZE,
            title: "10分钟后提醒",
            options: []
        )
        let tempCategory = UNNotificationCategory(
            identifier: Self.CATEGORY_TEMP_ALARM,
            actions: [completeAction, snoozeAction, dismissAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )

        center.setNotificationCategories([periodCategory, tempCategory])
    }

    @discardableResult
    func requestAuthorization() async -> Bool {
        var notifGranted = false
        do {
            notifGranted = try await center.requestAuthorization(options: [.alert, .sound, .badge])
        } catch {
            DiagnosticsStore.shared.recordExactAlarmPermission("请求通知权限异常: \(error.localizedDescription)")
        }
        _ = await SystemAlarmScheduler.shared.requestAuthorizationIfAvailable()
        _ = await ReminderCapability.detect()
        if notifGranted {
            await rescheduleAll()
        }
        return notifGranted
    }

    func notificationSound() -> UNNotificationSound {
        if Bundle.main.url(forResource: "alarm_notification", withExtension: "caf") != nil {
            return UNNotificationSound(named: UNNotificationSoundName("alarm_notification.caf"))
        }
        return .default
    }

    /// 核心全量重调度（严格控制在 iOS 64 条本地通知上限以内，按紧急度优先级分配槽位）
    func rescheduleAll(now: Date = Date()) async {
        let pending = await center.pendingNotificationRequests()
        let idsToRemove = pending.map(\.identifier).filter { !$0.hasPrefix(Self.TEST_NOTIFICATION_ID) }
        if !idsToRemove.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: idsToRemove)
        }

        await MainActor.run {
            KeepAliveAudioService.shared.updateStateFromSettings()
        }

        guard SettingsRepository.shared.isRemindersEnabled else {
            BGTaskScheduler.shared.cancelAllTaskRequests()
            SystemAlarmScheduler.shared.cancelAllScheduledSystemAlarms()
            SystemAlarmScheduler.shared.cancelTenSecondTestAlarm()
            EventKitSyncService.shared.clearSyncedReminders()
            DiagnosticsStore.shared.recordExactAlarmSchedule("提醒总开关已关闭，已清空全部调度")
            DiagnosticsStore.shared.recordFollowUpSchedule("已清空")
            DiagnosticsStore.shared.recordWorkerSchedule("待触发通知数: 0")
            return
        }

        ManualSignManager.shared.checkAndResetIfNewDay(now: now)
        let nowMs = DateUtils.millis(now)
        let ruleConfig = SettingsRepository.shared.checkInRuleConfig
        let mode = ruleConfig.resolvedMode()
        let periods = TimePeriodSettings.shared.getAllPeriods()
        let resolvedToday = ManualSignManager.shared.resolveTodaySlots(now: now)
        let baseSlots = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
        let intervalMinutes = max(SettingsRepository.shared.checkIntervalMinutes, AppConstants.CHECK_INTERVAL_MINUTES)
        let guardianEnabled = SettingsRepository.shared.guardianEnabled
        let tempReminders = TemporaryReminderStore.shared.getAll(now: now)

        // 同步第 1 层：iOS 26 原生系统闹钟 (AlarmKit)
        let alarmKitCount = await SystemAlarmScheduler.shared.syncSystemAlarms(
            resolvedSlots: resolvedToday,
            ruleConfig: ruleConfig,
            intervalMinutes: intervalMinutes,
            tempReminders: tempReminders,
            now: now
        )

        // 同步第 4 层：系统「提醒事项」双保险（若用户已开启）
        EventKitSyncService.shared.syncTodayPeriodsIfEnabled(
            resolvedSlots: resolvedToday,
            ruleConfig: ruleConfig,
            now: now
        )

        // 第 2 层：UNUserNotificationCenter 本地强提醒通知
        let settings = await center.notificationSettings()
        let authorized = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
        if !authorized {
            DiagnosticsStore.shared.recordExactAlarmPermission("通知未授权 | \(SystemAlarmScheduler.shared.authorizationStatusSummary())")
            DiagnosticsStore.shared.recordExactAlarmSchedule(alarmKitCount > 0 ? "系统闹钟已调度 \(alarmKitCount) 个（通知未授权）" : "未调度：通知权限未授权")
            DiagnosticsStore.shared.recordWorkerSchedule("系统待触发通知队列: 0 条 | AlarmKit: \(alarmKitCount) 个")
            return
        }
        DiagnosticsStore.shared.recordExactAlarmPermission("通知已授权 | \(SystemAlarmScheduler.shared.authorizationStatusSummary())")

        var scheduledCount = 0
        let maxBudget = 61 // 严格小于 iOS 系统 64 上限，预留 3 个槽位给即时唤醒和 10 秒测试
        var followUpNotes: [String] = []
        let alarmKitOwnsSound = SystemAlarmScheduler.shared.isAuthorized() && alarmKitCount > 0

        // A. 临时日程提醒（单次固定时间 + 每周循环锚点）
        for (tempIdx, reminder) in tempReminders.prefix(8).enumerated() where scheduledCount < maxBudget {
            if reminder.state == TemporaryReminder.STATE_COMPLETED || reminder.state == TemporaryReminder.STATE_MISSED {
                continue
            }
            let body = Self.buildTempReminderMessage(content: reminder.content, location: reminder.location)
            let tempCoveredByAlarmKit = alarmKitOwnsSound && tempIdx < 4

            if reminder.isWeekly() && !reminder.isSnoozed() && !reminder.isAlerting() {
                let hm = DateUtils.hourMinute(from: reminder.eventDate())
                let totalMin = hm.hour * 60 + hm.minute - (reminder.advanceMinutes % 1440)
                let dayShift = totalMin < 0 ? -1 : 0
                let adjMin = ((totalMin % 1440) + 1440) % 1440
                let trigHour = adjMin / 60
                let trigMinute = adjMin % 60

                for isoDay in reminder.weeklyDays where scheduledCount < maxBudget {
                    let shiftedIso = (((isoDay - 1 + dayShift) % 7) + 7) % 7 + 1
                    let appleWeekday = shiftedIso == 7 ? 1 : (shiftedIso + 1)
                    var comps = DateComponents()
                    comps.weekday = appleWeekday
                    comps.hour = trigHour
                    comps.minute = trigMinute
                    comps.second = 0
                    let content = makeContent(
                        title: reminder.title,
                        body: body,
                        category: Self.CATEGORY_TEMP_ALARM,
                        userInfo: [
                            "type": "TEMP",
                            "reminder_id": reminder.id,
                            "title": reminder.title,
                            "message": body,
                            "can_snooze": true
                        ],
                        silent: tempCoveredByAlarmKit
                    )
                    let trigger = UNCalendarNotificationTrigger(dateMatching: comps, repeats: true)
                    let req = UNNotificationRequest(identifier: "daka_temp_wk_\(reminder.id)_\(isoDay)", content: content, trigger: trigger)
                    try? await center.add(req)
                    scheduledCount += 1
                }
            } else {
                let triggerDate = reminder.state == TemporaryReminder.STATE_ALERTING ? now.addingTimeInterval(15) : reminder.getTriggerDate()
                guard triggerDate > now else { continue }
                let content = makeContent(
                    title: reminder.title,
                    body: body,
                    category: Self.CATEGORY_TEMP_ALARM,
                    userInfo: [
                        "type": "TEMP",
                        "reminder_id": reminder.id,
                        "title": reminder.title,
                        "message": body,
                        "can_snooze": true
                    ],
                    silent: tempCoveredByAlarmKit
                )
                let comps = DateUtils.calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: triggerDate)
                let trigger = UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
                let req = UNNotificationRequest(identifier: "daka_temp_\(reminder.id)", content: content, trigger: trigger)
                try? await center.add(req)
                scheduledCount += 1
            }
        }

        // B. 永不过期每日循环锚点（repeats: true）：
        // 在间隔模式下，若当前尚未到达今日 baseStart，但今日因 4 小时间隔延后/已完成/处于全天按次后续槽位，
        // 则暂不挂载今日会误响的 repeats:true 起点锚点，改由下方滚动网格精确覆盖今日解锁点及未来多日基线！
        var permStartScheduledPeriodIndices: Set<Int> = []
        var permLastCallScheduledPeriodIndices: Set<Int> = []

        for slot in resolvedToday where scheduledCount < (maxBudget - 6) {
            let baseStartToday = DateUtils.combine(date: now, hour: slot.baseStartHour, minute: slot.baseStartMinute, second: 0)
            let baseStartMs = DateUtils.millis(baseStartToday)
            let endToday = DateUtils.dateFromMillis(slot.latestDeadlineMillis)
            let isInactiveToday = slot.completed || slot.impossibleToday || slot.missedWindow

            let canInstallPermStart: Bool = {
                if mode == .fixed {
                    return !(slot.completed && now < endToday)
                }
                if now >= baseStartToday {
                    return true
                }
                if isInactiveToday { return false }
                if mode == .flexibleQuota && slot.index > 0 { return false }
                return slot.exactStartTriggerMillis <= baseStartMs
            }()

            if canInstallPermStart {
                var startComps = DateComponents()
                startComps.hour = slot.baseStartHour
                startComps.minute = slot.baseStartMinute
                startComps.second = 0

                let startMsg: String
                if mode != .fixed && slot.fullTargetSurvivalMillis > 0 {
                    let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(slot.fullTargetSurvivalMillis)
                    startMsg = "请及时完成「\(slot.name)」（最晚极限 \(limHm)），完成后回本应用验证确认"
                } else {
                    startMsg = "\(slot.name)打卡时段（\(slot.baseTimeRange())）已开始，请去官方平台打卡后回到本 App 确认"
                }

                let startContent = makeContent(
                    title: "打卡提醒 · \(slot.name)",
                    body: startMsg,
                    category: Self.CATEGORY_PERIOD_ALARM,
                    userInfo: [
                        "type": "PERIOD_START",
                        "period_index": slot.index,
                        "period_name": slot.name,
                        "title": "打卡提醒",
                        "message": startMsg
                    ],
                    silent: alarmKitOwnsSound
                )
                let startReq = UNNotificationRequest(
                    identifier: "daka_perm_start_p\(slot.index)",
                    content: startContent,
                    trigger: UNCalendarNotificationTrigger(dateMatching: startComps, repeats: true)
                )
                try? await center.add(startReq)
                permStartScheduledPeriodIndices.insert(slot.index)
                scheduledCount += 1
            }

            // 每日极限前 / 结束前 15 分钟永久循环兜底提醒
            let fullSurvHm = CheckInRuleEngine.hourMinute(fromMillis: slot.fullTargetSurvivalMillis)
            let fullSurvTotalMin = fullSurvHm.hour * 60 + fullSurvHm.minute
            let baseStartTotalMin = slot.baseStartHour * 60 + slot.baseStartMinute
            if fullSurvTotalMin - baseStartTotalMin > 15 && scheduledCount < (maxBudget - 4) {
                let lastCallTotal = fullSurvTotalMin - 15
                let lcToday = DateUtils.combine(date: now, hour: lastCallTotal / 60, minute: lastCallTotal % 60, second: 0)
                let lcTodayMs = DateUtils.millis(lcToday)

                let canInstallPermLastCall: Bool = {
                    if mode == .fixed {
                        return canInstallPermStart
                    }
                    if !ruleConfig.urgentDeadlineAlertEnabled && !guardianEnabled {
                        return false
                    }
                    if now >= lcToday {
                        return true
                    }
                    if isInactiveToday { return false }
                    if mode == .flexibleQuota && slot.waitingPreviousSlotName != nil { return false }
                    return slot.survivalDeadlineMillis == slot.fullTargetSurvivalMillis && lcTodayMs >= slot.exactStartTriggerMillis
                }()

                if canInstallPermLastCall {
                    var lcComps = DateComponents()
                    lcComps.hour = lastCallTotal / 60
                    lcComps.minute = lastCallTotal % 60
                    lcComps.second = 0

                    let lcTitle: String
                    let lcMsg: String
                    if mode != .fixed {
                        let built = CheckInRuleEngine.buildBaselineUrgentWarningMessage(
                            slotName: slot.name,
                            survivalDeadlineMillis: slot.fullTargetSurvivalMillis,
                            leadMinutes: 15,
                            totalSlots: baseSlots.count
                        )
                        lcTitle = built.title
                        lcMsg = guardianEnabled ? "\(built.message)（若仍未完成将通知守护人）" : built.message
                    } else {
                        lcTitle = "紧急提醒 · \(slot.name)即将结束"
                        lcMsg = guardianEnabled
                            ? "\(slot.name)仅剩15分钟结束！若未完成确认将通知守护人"
                            : "\(slot.name)打卡时段仅剩15分钟结束，请立即完成打卡确认！"
                    }

                    let lcContent = makeContent(
                        title: lcTitle,
                        body: lcMsg,
                        category: Self.CATEGORY_PERIOD_ALARM,
                        userInfo: [
                            "type": guardianEnabled ? "GUARDIAN_CHECK" : "URGENT_DEADLINE",
                            "period_index": slot.index,
                            "period_name": slot.name,
                            "title": lcTitle,
                            "message": lcMsg
                        ],
                        silent: alarmKitOwnsSound
                    )
                    let lcReq = UNNotificationRequest(
                        identifier: "daka_perm_lastcall_p\(slot.index)",
                        content: lcContent,
                        trigger: UNCalendarNotificationTrigger(dateMatching: lcComps, repeats: true)
                    )
                    try? await center.add(lcReq)
                    permLastCallScheduledPeriodIndices.insert(slot.index)
                    scheduledCount += 1
                }
            }
        }

        // C. 收集未来 30 小时（含今天动态冷却后窗口 + 30/15/5 分钟极限冲刺预警 + 明天基线）的所有精确触发点
        enum CandidateKind {
            case start
            case followUp
            case urgentDeadline(leadMinutes: Int)
        }

        struct CandidateTrigger {
            let date: Date
            let dayOffset: Int
            let slotIndex: Int
            let slotName: String
            let kind: CandidateKind
            let allowBurstWaves: Bool
            let title: String
            let message: String
        }

        var candidates: [CandidateTrigger] = []
        let horizonEnd = now.addingTimeInterval(30 * 3600)
        let intervalSec = TimeInterval(intervalMinutes * 60)

        // C1. 今日（dayOffset == 0）：严格遵循 CheckInRuleEngine 动态解锁时刻与实时倒推极限
        for slot in resolvedToday {
            if slot.completed || slot.impossibleToday || slot.missedWindow {
                ReminderStateRepository.shared.clearNextFollowUp(periodIndex: slot.index, now: now)
                continue
            }
            if mode == .flexibleQuota && slot.waitingPreviousSlotName != nil {
                continue
            }

            let pStart = DateUtils.dateFromMillis(slot.exactStartTriggerMillis)
            let pEnd = DateUtils.dateFromMillis(slot.latestDeadlineMillis)
            guard pEnd > now && pStart < horizonEnd else { continue }

            var urgentDatesToday: [Date] = []
            if mode != .fixed && ruleConfig.urgentDeadlineAlertEnabled && slot.survivalDeadlineMillis > nowMs {
                for leadMin in CheckInRuleEngine.DEADLINE_WARNING_LEAD_MINUTES {
                    let warnMs = slot.survivalDeadlineMillis - Int64(leadMin) * 60_000
                    guard warnMs >= slot.exactStartTriggerMillis,
                          warnMs < slot.latestDeadlineMillis,
                          warnMs > nowMs + 2_000 else { continue }

                    let isDuplicatePerm15 = (leadMin == 15) &&
                        permLastCallScheduledPeriodIndices.contains(slot.index) &&
                        slot.survivalDeadlineMillis == slot.fullTargetSurvivalMillis
                    let warnDate = DateUtils.dateFromMillis(warnMs)
                    urgentDatesToday.append(warnDate)
                    if isDuplicatePerm15 { continue }

                    let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
                        targetSlot: slot,
                        allSlots: resolvedToday,
                        ruleCfg: ruleConfig,
                        nowMillis: warnMs
                    )
                    candidates.append(
                        CandidateTrigger(
                            date: warnDate,
                            dayOffset: 0,
                            slotIndex: slot.index,
                            slotName: slot.name,
                            kind: .urgentDeadline(leadMinutes: leadMin),
                            allowBurstWaves: true,
                            title: "\(built.title) · \(slot.name)",
                            message: built.message
                        )
                    )
                }
            }

            var slotDate = pStart
            if now >= pStart && now < pEnd {
                let state = ReminderStateRepository.shared.getPeriodState(periodIndex: slot.index, date: now)
                let endMs = slot.latestDeadlineMillis
                let restoredMs = FollowUpTiming.restoreTriggerMillis(
                    nowMillis: nowMs,
                    savedTriggerMillis: state.nextFollowUpAt,
                    periodEndMillis: endMs
                )
                var nextMs = restoredMs > 0
                    ? restoredMs
                    : FollowUpTiming.nextTriggerMillis(
                        nowMillis: nowMs,
                        intervalMinutes: intervalMinutes,
                        lastRemindedAt: state.lastRemindedAt
                    )
                if nextMs >= endMs && (endMs - nowMs) > 45_000 {
                    nextMs = max(nowMs + 15_000, endMs - 90_000)
                }
                slotDate = DateUtils.dateFromMillis(nextMs)
            }

            var lastScheduledFollowUp: Date? = nil
            while slotDate < pEnd && slotDate < horizonEnd {
                if slotDate > now.addingTimeInterval(2) {
                    let isStart = abs(slotDate.timeIntervalSince(pStart)) < 1.0
                    let collidesUrgent = !isStart && urgentDatesToday.contains { abs($0.timeIntervalSince(slotDate)) <= 45 }
                    if !collidesUrgent {
                        let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
                            targetSlot: slot,
                            allSlots: resolvedToday,
                            ruleCfg: ruleConfig,
                            nowMillis: DateUtils.millis(slotDate)
                        )
                        let titleText = "\(built.title) · \(slot.name)"
                        let bodyText: String
                        if isStart && mode == .fixed {
                            bodyText = "\(slot.name)打卡时段（\(slot.effectiveTimeRange())）已开始，请去官方平台打卡后回到本 App 确认"
                        } else {
                            bodyText = built.message
                        }
                        candidates.append(
                            CandidateTrigger(
                                date: slotDate,
                                dayOffset: 0,
                                slotIndex: slot.index,
                                slotName: slot.name,
                                kind: isStart ? .start : .followUp,
                                allowBurstWaves: true,
                                title: titleText,
                                message: bodyText
                            )
                        )
                        lastScheduledFollowUp = slotDate
                    }
                }
                slotDate = slotDate.addingTimeInterval(intervalSec)
            }

            // 截止前 90 秒最后机会兜底补提醒（防止最后一段间隔跨过 12:00 / 18:00 截止线）
            let clampedFinalDate = pEnd.addingTimeInterval(-90)
            if clampedFinalDate > now.addingTimeInterval(20),
               clampedFinalDate > pStart.addingTimeInterval(60),
               clampedFinalDate < horizonEnd {
                let nearLast = lastScheduledFollowUp.map { abs($0.timeIntervalSince(clampedFinalDate)) <= 75 } ?? false
                let nearUrgent = urgentDatesToday.contains { abs($0.timeIntervalSince(clampedFinalDate)) <= 75 }
                if !nearLast && !nearUrgent {
                    let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
                        targetSlot: slot,
                        allSlots: resolvedToday,
                        ruleCfg: ruleConfig,
                        nowMillis: DateUtils.millis(clampedFinalDate)
                    )
                    candidates.append(
                        CandidateTrigger(
                            date: clampedFinalDate,
                            dayOffset: 0,
                            slotIndex: slot.index,
                            slotName: slot.name,
                            kind: .followUp,
                            allowBurstWaves: true,
                            title: "\(built.title) · \(slot.name)",
                            message: built.message
                        )
                    )
                }
            }
        }

        // C2. 明日（dayOffset == 1）：跨夜冷启动基线网格 + 次日 30/15/5 分钟极限预警
        if let tomorrowDay = DateUtils.calendar.date(byAdding: .day, value: 1, to: now) {
            let tomorrowSurvivals = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(
                config: ruleConfig,
                configuredPeriods: periods,
                day: tomorrowDay
            )
            for (spec, survMs) in tomorrowSurvivals {
                let pStart = DateUtils.combine(date: tomorrowDay, hour: spec.baseStartHour, minute: spec.baseStartMinute, second: 0)
                let pEndMs: Int64 = (mode == .flexibleQuota)
                    ? CheckInRuleEngine.computeRawWindowEndMillis(day: tomorrowDay, endHour: ruleConfig.dayEndHour, endMinute: ruleConfig.dayEndMinute, mode: mode)
                    : CheckInRuleEngine.computeRawWindowEndMillis(day: tomorrowDay, endHour: spec.baseEndHour, endMinute: spec.baseEndMinute, mode: mode)
                let pEnd = DateUtils.dateFromMillis(pEndMs)
                guard pStart < horizonEnd && pEnd > pStart else { continue }

                var tomorrowUrgentDates: [Date] = []
                if mode != .fixed && ruleConfig.urgentDeadlineAlertEnabled {
                    if mode != .flexibleQuota || spec.index == 0 {
                        for leadMin in CheckInRuleEngine.DEADLINE_WARNING_LEAD_MINUTES {
                            let warnMs = survMs - Int64(leadMin) * 60_000
                            let warnDate = DateUtils.dateFromMillis(warnMs)
                            guard warnDate >= pStart && warnDate < pEnd && warnDate < horizonEnd else { continue }
                            let isDupPerm15 = (leadMin == 15) && permLastCallScheduledPeriodIndices.contains(spec.index)
                            tomorrowUrgentDates.append(warnDate)
                            if isDupPerm15 { continue }

                            let built = CheckInRuleEngine.buildBaselineUrgentWarningMessage(
                                slotName: spec.name,
                                survivalDeadlineMillis: survMs,
                                leadMinutes: leadMin,
                                totalSlots: tomorrowSurvivals.count
                            )
                            candidates.append(
                                CandidateTrigger(
                                    date: warnDate,
                                    dayOffset: 1,
                                    slotIndex: spec.index,
                                    slotName: spec.name,
                                    kind: .urgentDeadline(leadMinutes: leadMin),
                                    allowBurstWaves: false,
                                    title: "\(built.title) · \(spec.name)",
                                    message: built.message
                                )
                            )
                        }
                    }
                }

                // 全天按次模式下明日只预铺第 1 次的高密追呼网格，避免多槽位重叠占满 61 条配额
                if mode == .flexibleQuota && spec.index > 0 {
                    if !permStartScheduledPeriodIndices.contains(spec.index) {
                        let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survMs)
                        candidates.append(
                            CandidateTrigger(
                                date: pStart,
                                dayOffset: 1,
                                slotIndex: spec.index,
                                slotName: spec.name,
                                kind: .start,
                                allowBurstWaves: false,
                                title: "打卡提醒 · \(spec.name)",
                                message: "请及时完成「\(spec.name)」（最晚极限 \(limHm)），完成后回本应用验证确认"
                            )
                        )
                    }
                    continue
                }

                var slotDate = pStart
                while slotDate < pEnd && slotDate < horizonEnd {
                    let isStart = abs(slotDate.timeIntervalSince(pStart)) < 1.0
                    let collidesUrgent = !isStart && tomorrowUrgentDates.contains { abs($0.timeIntervalSince(slotDate)) <= 45 }
                    if !collidesUrgent {
                        let limHint = (mode != .fixed) ? "（最晚极限 \(CheckInRuleEngine.formatSurvivalDeadlineHm(survMs))）" : ""
                        let msg = isStart
                            ? "请及时完成「\(spec.name)」\(limHint)，完成后回本应用验证确认"
                            : "\(spec.name)尚未在本 App 确认打卡\(limHint)，请及时完成"
                        candidates.append(
                            CandidateTrigger(
                                date: slotDate,
                                dayOffset: 1,
                                slotIndex: spec.index,
                                slotName: spec.name,
                                kind: isStart ? .start : .followUp,
                                allowBurstWaves: false,
                                title: "打卡提醒 · \(spec.name)",
                                message: msg
                            )
                        )
                    }
                    slotDate = slotDate.addingTimeInterval(intervalSec)
                }
            }
        }

        // C3. 若某槽位因今日已完成或 4 小时冷却期暂未安装永久循环起点，额外补齐未来 2~4 天起点锚点
        for spec in baseSlots where !permStartScheduledPeriodIndices.contains(spec.index) {
            for dayOffset in 2...4 {
                if let d = DateUtils.calendar.date(byAdding: .day, value: dayOffset, to: now) {
                    let pStart = DateUtils.combine(date: d, hour: spec.baseStartHour, minute: spec.baseStartMinute, second: 0)
                    candidates.append(
                        CandidateTrigger(
                            date: pStart,
                            dayOffset: dayOffset,
                            slotIndex: spec.index,
                            slotName: spec.name,
                            kind: .start,
                            allowBurstWaves: false,
                            title: "打卡提醒 · \(spec.name)",
                            message: "请及时完成「\(spec.name)」（\(spec.baseTimeRange())），完成后回本应用验证确认"
                        )
                    )
                }
            }
        }

        candidates.sort { $0.date < $1.date }

        var recordedFirstFollowUpByPeriod: Set<Int> = []
        for (idx, item) in candidates.enumerated() {
            if scheduledCount >= maxBudget { break }

            let dayTag = item.dayOffset == 0 ? "today" : "d\(item.dayOffset)"
            let isStartItem: Bool = {
                if case .start = item.kind { return true }
                return false
            }()
            let isBaselineStart = isStartItem && ({
                guard let slot = baseSlots.first(where: { $0.index == item.slotIndex }) else { return false }
                let hm = DateUtils.hourMinute(from: item.date)
                return hm.hour == slot.baseStartHour && hm.minute == slot.baseStartMinute
            })()
            let hasPermStartDuplicate = isBaselineStart && permStartScheduledPeriodIndices.contains(item.slotIndex)

            if !hasPermStartDuplicate {
                let typeTag: String = {
                    switch item.kind {
                    case .start: return "PERIOD_START"
                    case .followUp: return "FOLLOW_UP"
                    case .urgentDeadline: return "URGENT_DEADLINE"
                    }
                }()
                let content = makeContent(
                    title: item.title,
                    body: item.message,
                    category: Self.CATEGORY_PERIOD_ALARM,
                    userInfo: [
                        "type": typeTag,
                        "period_index": item.slotIndex,
                        "period_name": item.slotName,
                        "title": item.title,
                        "message": item.message
                    ],
                    silent: alarmKitOwnsSound && item.dayOffset == 0
                )
                let comps = DateUtils.calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: item.date)
                let req = UNNotificationRequest(
                    identifier: "daka_\(dayTag)_p\(item.slotIndex)_c\(idx)_w0",
                    content: content,
                    trigger: UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
                )
                try? await center.add(req)
                scheduledCount += 1

                if item.dayOffset == 0 && !isStartItem && !recordedFirstFollowUpByPeriod.contains(item.slotIndex) {
                    recordedFirstFollowUpByPeriod.insert(item.slotIndex)
                    ReminderStateRepository.shared.recordNextFollowUp(
                        periodIndex: item.slotIndex,
                        triggerAtMillis: DateUtils.millis(item.date),
                        now: now
                    )
                    followUpNotes.append("p\(item.slotIndex)@\(DateUtils.timeFormatter.string(from: item.date))")
                }
            }

            if !alarmKitOwnsSound && idx < 3 && item.allowBurstWaves {
                for wave in [1, 2] where scheduledCount < (maxBudget - 10) {
                    let waveDate = item.date.addingTimeInterval(TimeInterval(wave * 30))
                    guard waveDate > now.addingTimeInterval(2) else { continue }
                    let waveMsg = "【持续响铃第\(wave + 1)轮】\(item.message)"
                    let waveContent = makeContent(
                        title: "🔔 \(item.title)",
                        body: waveMsg,
                        category: Self.CATEGORY_PERIOD_ALARM,
                        userInfo: [
                            "type": "BURST_WAVE",
                            "period_index": item.slotIndex,
                            "period_name": item.slotName,
                            "title": item.title,
                            "message": waveMsg
                        ]
                    )
                    let waveComps = DateUtils.calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: waveDate)
                    let waveReq = UNNotificationRequest(
                        identifier: "daka_\(dayTag)_p\(item.slotIndex)_c\(idx)_burst_w\(wave)",
                        content: waveContent,
                        trigger: UNCalendarNotificationTrigger(dateMatching: waveComps, repeats: false)
                    )
                    try? await center.add(waveReq)
                    scheduledCount += 1
                }
            }
        }

        // D. 调度 iOS BGAppRefreshTask 后台任务
        scheduleBackgroundTasks(resolvedSlots: resolvedToday, now: now)

        let periodSummary = resolvedToday.map { slot in
            let startHm = String(format: "%02d:%02d", slot.effectiveStartHour, slot.effectiveStartMinute)
            let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(slot.survivalDeadlineMillis)
            return "\(slot.name)=\(startHm)(极限\(limHm))"
        }.joined(separator: " | ")
        DiagnosticsStore.shared.recordExactAlarmSchedule(
            periodSummary.isEmpty ? "无时段" : "\(periodSummary) (AlarmKit:\(alarmKitCount))"
        )
        DiagnosticsStore.shared.recordFollowUpSchedule(
            followUpNotes.isEmpty ? "30h滚动网格就绪" : "已调度：\(followUpNotes.joined(separator: ", "))"
        )
        let finalPendingCount = await center.pendingNotificationRequests().count
        let keepAliveTag = await MainActor.run { KeepAliveAudioService.shared.isKeepAliveRunning ? "开启" : "关闭" }
        DiagnosticsStore.shared.recordWorkerSchedule("通知队列:\(finalPendingCount)条 | 系统闹钟:\(alarmKitCount)个 | 静音保活:\(keepAliveTag)")
    }

    func clearBurstWaveNotifications() async {
        let pending = await center.pendingNotificationRequests()
        let now = Date()
        let toCancel = pending.compactMap { req -> String? in
            guard req.identifier.contains("_burst_w"),
                  let calTrig = req.trigger as? UNCalendarNotificationTrigger,
                  let nextDate = calTrig.nextTriggerDate(),
                  nextDate.timeIntervalSince(now) <= 120 else {
                return nil
            }
            return req.identifier
        }
        if !toCancel.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: toCancel)
        }
        center.removeDeliveredNotifications(withIdentifiers: [Self.IMMEDIATE_WAKE_ID])
    }

    func postImmediateWakeBanner(title: String, body: String, periodIndex: Int, reminderId: String) async {
        let content = makeContent(
            title: title,
            body: body,
            category: reminderId.isEmpty ? Self.CATEGORY_PERIOD_ALARM : Self.CATEGORY_TEMP_ALARM,
            userInfo: [
                "type": reminderId.isEmpty ? "FOLLOW_UP" : "TEMP",
                "period_index": periodIndex,
                "reminder_id": reminderId,
                "title": title,
                "message": body,
                "can_snooze": !reminderId.isEmpty
            ]
        )
        let req = UNNotificationRequest(identifier: Self.IMMEDIATE_WAKE_ID, content: content, trigger: nil)
        try? await center.add(req)
    }

    func cancelTodayNotificationsForPeriod(periodIndex: Int) async {
        let pending = await center.pendingNotificationRequests()
        let prefixToday = "daka_today_p\(periodIndex)_"
        let permStart = "daka_perm_start_p\(periodIndex)"
        let permLast = "daka_perm_lastcall_p\(periodIndex)"
        let toRemovePending = pending.map(\.identifier).filter {
            $0.hasPrefix(prefixToday) || $0 == permStart || $0 == permLast
        }
        if !toRemovePending.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: toRemovePending)
        }

        let delivered = await center.deliveredNotifications()
        var toRemoveDelivered = delivered.map { $0.request.identifier }.filter {
            $0.hasPrefix(prefixToday) || $0 == permStart || $0 == permLast || $0 == Self.IMMEDIATE_WAKE_ID
        }
        toRemoveDelivered.append(Self.IMMEDIATE_WAKE_ID)
        center.removeDeliveredNotifications(withIdentifiers: Array(Set(toRemoveDelivered)))

        ReminderStateRepository.shared.clearNextFollowUp(periodIndex: periodIndex)
        DiagnosticsStore.shared.recordFollowUpSchedule("已完成打卡，撤回今日提醒: period=\(periodIndex)")
    }

    func scheduleTenSecondTestNotification() async {
        guard SettingsRepository.shared.isRemindersEnabled else { return }
        if SystemAlarmScheduler.shared.isAuthorized() {
            return
        }
        for (idx, sec) in [12.5, 42.5].enumerated() {
            let content = makeContent(
                title: "打卡提醒",
                body: idx == 0 ? "请及时完成今日打卡（10秒测试提醒）" : "【持续响铃】请解锁完成打卡确认",
                category: Self.CATEGORY_PERIOD_ALARM,
                userInfo: [
                    "type": "TEST",
                    "period_index": -1,
                    "title": "打卡提醒",
                    "message": "请及时完成今日打卡"
                ]
            )
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: sec, repeats: false)
            let req = UNNotificationRequest(identifier: "\(Self.TEST_NOTIFICATION_ID)_\(idx)", content: content, trigger: trigger)
            try? await center.add(req)
        }
    }

    func cancelTenSecondTestNotification() {
        center.removePendingNotificationRequests(withIdentifiers: [
            "\(Self.TEST_NOTIFICATION_ID)_0",
            "\(Self.TEST_NOTIFICATION_ID)_1"
        ])
    }

    /// 评估某时段是否需要响铃（与 Android AlarmReceiver.checkAndNotify 严格一致，含 4 小时冷却期与极限预警拦截）
    @MainActor
    func checkAndNotifyPeriod(periodIndex: Int, source: String, bypassCooldown: Bool = false) async {
        guard SettingsRepository.shared.isRemindersEnabled else { return }
        DiagnosticsStore.shared.recordAlarmReceiver(periodIndex: periodIndex)

        let now = Date()
        let nowMs = DateUtils.millis(now)
        let ruleConfig = SettingsRepository.shared.checkInRuleConfig
        let slots = ManualSignManager.shared.resolveTodaySlots(now: now)
        let targetSlot = slots.first(where: { $0.index == periodIndex })

        if targetSlot?.completed == true || ManualSignManager.shared.isPeriodCompleted(periodIndex, now: now) {
            DiagnosticsStore.shared.recordAlarmDecision("已完成 -> 不提醒")
            await cancelTodayNotificationsForPeriod(periodIndex: periodIndex)
            return
        }

        if let targetSlot {
            if targetSlot.impossibleToday || targetSlot.missedWindow {
                DiagnosticsStore.shared.recordAlarmDecision("已过极限或今日不可达 -> 不提醒")
                return
            }
            if targetSlot.waitingPreviousSlotName != nil {
                DiagnosticsStore.shared.recordAlarmDecision("等待前序打卡 -> 暂不提醒")
                return
            }
            if let earliest = targetSlot.earliestAllowedSignMillis, nowMs < earliest {
                let unlockHm = CheckInRuleEngine.formatMillisHm(earliest)
                DiagnosticsStore.shared.recordAlarmDecision("间隔冷却中 -> 延后至 \(unlockHm)")
                await rescheduleAll(now: now)
                return
            }
        }

        let interval = SettingsRepository.shared.checkIntervalMinutes
        if !bypassCooldown {
            let decision = ReminderCoordinator.evaluate(
                source: source,
                periodIndex: periodIndex,
                intervalMinutes: interval,
                now: now
            )
            if !decision.shouldNotify {
                DiagnosticsStore.shared.recordAlarmDecision(decision.reason)
                return
            }
        }

        let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
            targetSlot: targetSlot,
            allSlots: slots,
            ruleCfg: ruleConfig,
            nowMillis: nowMs
        )
        DiagnosticsStore.shared.recordAlarmDecision("未完成 -> 提醒 (\(source))")
        ReminderCoordinator.markTriggered(periodIndex: periodIndex, source: source, now: now)
        AlarmManagerService.shared.startAlarm(
            title: built.title,
            message: built.message,
            periodIndex: periodIndex
        )
        await rescheduleAll(now: now)
    }

    /// 巡检当前活跃时段与逾期补提醒（前台、BGTask 唤醒时调用）
    @MainActor
    func performPeriodicInspection(source: String) async -> String {
        guard SettingsRepository.shared.isRemindersEnabled else {
            let msg = "\(source): 提醒已关闭"
            DiagnosticsStore.shared.recordWorkerCheck(msg)
            return msg
        }

        let now = Date()
        ManualSignManager.shared.checkAndResetIfNewDay(now: now)
        await checkAndNotifyGuardianIfNeeded(now: now)

        let alarmKitAuthorized = SystemAlarmScheduler.shared.isAuthorized()
        let isAutomaticSource = (source == "KeepAliveGuard" || source == "OnActive" || source == "ForegroundTimer" || source == "BGAppRefresh")

        if alarmKitAuthorized && isAutomaticSource {
            let note = "\(source): 已由系统闹钟(AlarmKit)统一接管响铃，后台仅执行跨天与家属预警巡检"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }

        let tempReminders = TemporaryReminderStore.shared.getAll(now: now)
        for reminder in tempReminders where reminder.state == TemporaryReminder.STATE_SCHEDULED || reminder.state == TemporaryReminder.STATE_SNOOZED {
            let trigger = reminder.getTriggerDate()
            if trigger <= now && now.timeIntervalSince(trigger) <= 180 {
                TemporaryReminderStore.shared.onReminderTriggered(id: reminder.id, now: now)
                ReminderStateRepository.shared.markScheduleTriggered(reminderId: reminder.id, source: source, now: now)
                let msg = Self.buildTempReminderMessage(content: reminder.content, location: reminder.location)
                AlarmManagerService.shared.startAlarm(
                    title: reminder.title,
                    message: msg,
                    reminderId: reminder.id,
                    canSnooze: true
                )
                await rescheduleAll(now: now)
                let note = "\(source): 触发到期日程 \(reminder.title)"
                DiagnosticsStore.shared.recordWorkerCheck(note)
                return note
            }
        }

        let nowMs = DateUtils.millis(now)
        let ruleConfig = SettingsRepository.shared.checkInRuleConfig
        let slots = ManualSignManager.shared.resolveTodaySlots(now: now)
        guard let activeSlot = slots.first(where: { $0.isActiveForReminder(nowMillis: nowMs) }) else {
            let note = "\(source): 当前不在有效可打时段或处于间隔冷却中"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }

        let interval = SettingsRepository.shared.checkIntervalMinutes
        let decision = ReminderCoordinator.evaluate(
            source: source,
            periodIndex: activeSlot.index,
            intervalMinutes: interval,
            now: now
        )
        if decision.shouldNotify && !AlarmManagerService.shared.isRinging {
            let built = CheckInRuleEngine.buildAlarmTitleAndMessage(
                targetSlot: activeSlot,
                allSlots: slots,
                ruleCfg: ruleConfig,
                nowMillis: nowMs
            )
            DiagnosticsStore.shared.recordAlarmDecision(decision.reason)
            ReminderCoordinator.markTriggered(periodIndex: activeSlot.index, source: source, now: now)
            AlarmManagerService.shared.startAlarm(
                title: built.title,
                message: built.message,
                periodIndex: activeSlot.index
            )
            await rescheduleAll(now: now)
            let note = "\(source): 发现未打卡，已拉起强提醒(\(activeSlot.name))"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        } else {
            let note = decision.reason
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }
    }

    /// 检查并发送守护人通知（最晚极限前 15 分钟内且当前可打但未打卡时，每槽位每天仅推送一次；严格跳过冷却锁定期与已失效槽位）
    func checkAndNotifyGuardianIfNeeded(now: Date = Date()) async {
        let repo = SettingsRepository.shared
        guard repo.isRemindersEnabled, repo.guardianEnabled else { return }
        let sendKey = repo.guardianSendKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !sendKey.isEmpty else { return }

        let nowMs = DateUtils.millis(now)
        let slots = ManualSignManager.shared.resolveTodaySlots(now: now)
        let today = DateUtils.todayString(from: now)

        for slot in slots {
            if slot.completed || slot.impossibleToday || slot.missedWindow { continue }
            if slot.waitingPreviousSlotName != nil { continue }
            if let earliest = slot.earliestAllowedSignMillis, nowMs < earliest { continue }

            let effectiveDeadlineMs = slot.survivalDeadlineMillis > 0 ? slot.survivalDeadlineMillis : slot.latestDeadlineMillis
            guard effectiveDeadlineMs - slot.exactStartTriggerMillis >= 15 * 60_000 else { continue }

            let deadlineDate = DateUtils.dateFromMillis(effectiveDeadlineMs)
            let guardianWindowStart = deadlineDate.addingTimeInterval(-15 * 60)

            if now >= guardianWindowStart && now <= deadlineDate.addingTimeInterval(10 * 60) {
                let sentKey = "guardian_sent_\(today)_\(slot.stableId)"
                if defaults.bool(forKey: sentKey) { continue }

                let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(effectiveDeadlineMs)
                let displayName = repo.guardianName.isEmpty ? "被监护人" : repo.guardianName
                let title = "\(displayName)\(slot.name)还未打卡"
                let desp = "\(displayName)的「\(slot.name)」即将到达最晚极限时间 \(limHm)（剩余不足15分钟），目前尚未完成打卡确认，请及时提醒。"

                let result = await ServerChanApi.send(sendKey: sendKey, title: title, desp: desp)
                if case .success = result {
                    defaults.set(true, forKey: sentKey)
                    repo.lastGuardianPushSummary = "\(DateUtils.nowDateTimeString()) 推送成功 · \(slot.name)极限预警"
                    DiagnosticsStore.shared.recordJobCheck("家属通知发送成功: \(title)")
                } else if case let .failure(err) = result {
                    repo.lastGuardianPushSummary = "\(DateUtils.nowDateTimeString()) 推送失败 · \(err.localizedDescription)"
                    DiagnosticsStore.shared.recordJobCheck("家属通知发送失败: \(err.localizedDescription)")
                }
            }
        }
    }

    func scheduleBackgroundTasks(
        resolvedSlots: [CheckInRuleEngine.ResolvedSlot],
        now: Date = Date()
    ) {
        guard SettingsRepository.shared.isBackgroundEnhancementEnabled else {
            BGTaskScheduler.shared.cancelAllTaskRequests()
            return
        }

        let refreshReq = BGAppRefreshTaskRequest(identifier: AppConstants.BG_REFRESH_TASK_ID)
        let intervalSec = TimeInterval(max(SettingsRepository.shared.checkIntervalMinutes, 15) * 60)
        refreshReq.earliestBeginDate = now.addingTimeInterval(intervalSec)
        try? BGTaskScheduler.shared.submit(refreshReq)

        if SettingsRepository.shared.guardianEnabled {
            let upcomingGuardianDates = resolvedSlots.compactMap { slot -> Date? in
                if slot.completed || slot.impossibleToday || slot.missedWindow || slot.waitingPreviousSlotName != nil {
                    return nil
                }
                let effectiveDeadlineMs = slot.survivalDeadlineMillis > 0 ? slot.survivalDeadlineMillis : slot.latestDeadlineMillis
                guard effectiveDeadlineMs - slot.exactStartTriggerMillis >= 15 * 60_000 else { return nil }
                let gDate = DateUtils.dateFromMillis(effectiveDeadlineMs).addingTimeInterval(-15 * 60)
                return gDate > now ? gDate : nil
            }.sorted()

            if let nextGuardian = upcomingGuardianDates.first {
                let gReq = BGAppRefreshTaskRequest(identifier: AppConstants.BG_GUARDIAN_TASK_ID)
                gReq.earliestBeginDate = nextGuardian
                try? BGTaskScheduler.shared.submit(gReq)
            }
        }
    }

    static func buildTempReminderMessage(content: String, location: String) -> String {
        let detail = content.trimmingCharacters(in: .whitespacesAndNewlines)
        let loc = location.trimmingCharacters(in: .whitespacesAndNewlines)
        var result = detail.isEmpty ? "请按安排完成该事项" : detail
        if !loc.isEmpty {
            result += "\n地点：\(loc)"
        }
        return result
    }

    private func makeContent(
        title: String,
        body: String,
        category: String,
        userInfo: [AnyHashable: Any],
        silent: Bool = false
    ) -> UNMutableNotificationContent {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.categoryIdentifier = category
        content.sound = silent ? nil : notificationSound()
        content.userInfo = userInfo
        content.interruptionLevel = .timeSensitive
        content.relevanceScore = 1.0
        return content
    }
}
