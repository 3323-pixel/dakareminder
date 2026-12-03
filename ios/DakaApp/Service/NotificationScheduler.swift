import BackgroundTasks
import Foundation
import UserNotifications

/// 四重立体防漏调度核心（升级版）：
/// 1) iOS 26 AlarmKit 系统级闹钟（突破静音开关与专注模式、锁屏全屏弹窗）；
/// 2) UNUserNotificationCenter 双视界调度：
///    - 永不过期每日循环锚点（repeats: true，即使数周不打开 App 也每天准点响）；
///    - 未来 30 小时全时段每 N 分钟高密补提醒网格（跨夜睡觉错过首响也会在次日每 15 分钟持续追呼）；
///    - 近期关键节点 3 连波（T+0s / T+30s / T+60s）接力响铃，突破 iOS 单条通知 30 秒声音上限，实现锁屏连续响铃 90 秒；
/// 3) KeepAliveAudioService 后台静音混音保活守卫（秒级触发完整 alarm.mp3 外放 + 准点发送 Server酱）；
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
        let periods = TimePeriodSettings.shared.getAllPeriods()
        let records = ManualSignManager.shared.getTodayRecords(now: now)
        let completedStableIds = Set(records.filter(\.completed).map(\.periodStableId))
        let intervalMinutes = max(SettingsRepository.shared.checkIntervalMinutes, AppConstants.CHECK_INTERVAL_MINUTES)
        let guardianEnabled = SettingsRepository.shared.guardianEnabled
        let tempReminders = TemporaryReminderStore.shared.getAll(now: now)

        // 同步第 1 层：iOS 26 原生系统闹钟 (AlarmKit)
        let alarmKitCount = await SystemAlarmScheduler.shared.syncSystemAlarms(
            periods: periods,
            completedStableIds: completedStableIds,
            intervalMinutes: intervalMinutes,
            tempReminders: tempReminders,
            now: now
        )

        // 同步第 4 层：系统「提醒事项」双保险（若用户已开启）
        EventKitSyncService.shared.syncTodayPeriodsIfEnabled(
            periods: periods,
            completedStableIds: completedStableIds,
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
        // 当 iOS 26 AlarmKit 已授权且成功注册系统闹钟时，由 AlarmKit 独占锁屏响铃声，
        // 本地通知转为无声横幅卡并关闭 30s/60s 接力波，避免滑动关闭闹钟后通知铃声继续响！
        let alarmKitOwnsSound = SystemAlarmScheduler.shared.isAuthorized() && alarmKitCount > 0

        // A. 临时日程提醒（单次固定时间 + 每周循环锚点，最多占 10 个槽位）
        for (tempIdx, reminder) in tempReminders.prefix(8).enumerated() where scheduledCount < maxBudget {
            if reminder.state == TemporaryReminder.STATE_COMPLETED || reminder.state == TemporaryReminder.STATE_MISSED {
                continue
            }
            let body = Self.buildTempReminderMessage(content: reminder.content, location: reminder.location)
            // 前 4 条未来日程已由 AlarmKit 接管发声，避免双响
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
                    // Apple Calendar weekday: 1=Sun, 2=Mon...7=Sat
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

        // B. 永不过期每日循环锚点（repeats: true）：每个时段仅占 2 个槽位（起点 + 结束前15分钟），确保哪怕一个月不打开 App 也每天准点响！
        // 注意：若某时段今日已“提前确认”且今日尚未结束，则跳过今日的循环触发器，改由下方滚动网格从明天开始调度，避免今日误响！
        var permStartScheduledPeriodIndices: Set<Int> = []
        for period in periods where scheduledCount < (maxBudget - 4) {
            let isCompletedToday = completedStableIds.contains(period.stableId)
            let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)

            if !(isCompletedToday && now < endToday) {
                // 每日时段起点永久循环提醒
                var startComps = DateComponents()
                startComps.hour = period.startHour
                startComps.minute = period.startMinute
                startComps.second = 0
                let startMsg = "\(period.name)打卡时段（\(period.getTimeRange())）已开始，请去官方平台打卡后回到本 App 确认"
                let startContent = makeContent(
                    title: "打卡提醒 · \(period.name)",
                    body: startMsg,
                    category: Self.CATEGORY_PERIOD_ALARM,
                    userInfo: [
                        "type": "PERIOD_START",
                        "period_index": period.index,
                        "period_name": period.name,
                        "title": "打卡提醒",
                        "message": startMsg
                    ],
                    silent: alarmKitOwnsSound
                )
                let startReq = UNNotificationRequest(
                    identifier: "daka_perm_start_p\(period.index)",
                    content: startContent,
                    trigger: UNCalendarNotificationTrigger(dateMatching: startComps, repeats: true)
                )
                try? await center.add(startReq)
                permStartScheduledPeriodIndices.insert(period.index)
                scheduledCount += 1

                // 每日结束前 15 分钟兜底永久循环提醒
                let durationMin = period.endTotalMinutes - period.startTotalMinutes
                if durationMin > 15 && scheduledCount < maxBudget {
                    let lastCallTotal = period.endTotalMinutes - 15
                    var lcComps = DateComponents()
                    lcComps.hour = lastCallTotal / 60
                    lcComps.minute = lastCallTotal % 60
                    lcComps.second = 0
                    let lcMsg = guardianEnabled
                        ? "\(period.name)仅剩15分钟结束！若未完成确认将通知家属"
                        : "\(period.name)打卡时段仅剩15分钟结束，请立即完成打卡确认！"
                    let lcContent = makeContent(
                        title: "紧急提醒 · \(period.name)即将结束",
                        body: lcMsg,
                        category: Self.CATEGORY_PERIOD_ALARM,
                        userInfo: [
                            "type": guardianEnabled ? "GUARDIAN_CHECK" : "FOLLOW_UP",
                            "period_index": period.index,
                            "period_name": period.name,
                            "title": "打卡提醒",
                            "message": lcMsg
                        ],
                        silent: alarmKitOwnsSound
                    )
                    let lcReq = UNNotificationRequest(
                        identifier: "daka_perm_lastcall_p\(period.index)",
                        content: lcContent,
                        trigger: UNCalendarNotificationTrigger(dateMatching: lcComps, repeats: true)
                    )
                    try? await center.add(lcReq)
                    scheduledCount += 1
                }
            }
        }

        // C. 收集未来 30 小时（含今天剩余时段 + 明天全天时段）的所有精确触发点，按时间先后排序分配剩余槽位
        struct CandidateTrigger {
            let date: Date
            let dayOffset: Int
            let period: TimePeriodSettings.PeriodConfig
            let isStart: Bool
            let allowBurstWaves: Bool
        }

        var candidates: [CandidateTrigger] = []
        let horizonEnd = now.addingTimeInterval(30 * 3600)

        for dayOffset in 0...1 {
            guard let baseDay = DateUtils.calendar.date(byAdding: .day, value: dayOffset, to: now) else { continue }
            for period in periods {
                let isCompletedToday = (dayOffset == 0) && completedStableIds.contains(period.stableId)
                if isCompletedToday {
                    if dayOffset == 0 {
                        ReminderStateRepository.shared.clearNextFollowUp(periodIndex: period.index, now: now)
                    }
                    continue
                }

                let pStart = DateUtils.combine(date: baseDay, hour: period.startHour, minute: period.startMinute, second: 0)
                let pEnd = DateUtils.combine(date: baseDay, hour: period.endHour, minute: period.endMinute, second: 0)
                guard pEnd > now && pStart < horizonEnd else { continue }

                var slotDate = pStart
                if dayOffset == 0 && now >= pStart && now < pEnd {
                    let state = ReminderStateRepository.shared.getPeriodState(periodIndex: period.index, date: now)
                    let nowMs = DateUtils.millis(now)
                    let endMs = DateUtils.millis(pEnd)
                    let restoredMs = FollowUpTiming.restoreTriggerMillis(
                        nowMillis: nowMs,
                        savedTriggerMillis: state.nextFollowUpAt,
                        periodEndMillis: endMs
                    )
                    let nextMs = restoredMs > 0
                        ? restoredMs
                        : FollowUpTiming.nextTriggerMillis(
                            nowMillis: nowMs,
                            intervalMinutes: intervalMinutes,
                            lastRemindedAt: state.lastRemindedAt
                        )
                    slotDate = DateUtils.dateFromMillis(nextMs)
                }

                while slotDate < pEnd && slotDate < horizonEnd {
                    if slotDate > now.addingTimeInterval(2) {
                        let isStart = abs(slotDate.timeIntervalSince(pStart)) < 1.0
                        candidates.append(
                            CandidateTrigger(
                                date: slotDate,
                                dayOffset: dayOffset,
                                period: period,
                                isStart: isStart,
                                allowBurstWaves: dayOffset == 0
                            )
                        )
                    }
                    slotDate = slotDate.addingTimeInterval(TimeInterval(intervalMinutes * 60))
                }
            }
        }

        // 若某时段今日已“提前确认”，单独为未来 2~5 天补齐起点通知
        for period in periods where completedStableIds.contains(period.stableId) {
            let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)
            if now < endToday {
                for dayOffset in 1...4 {
                    if let d = DateUtils.calendar.date(byAdding: .day, value: dayOffset, to: now) {
                        let pStart = DateUtils.combine(date: d, hour: period.startHour, minute: period.startMinute, second: 0)
                        candidates.append(
                            CandidateTrigger(date: pStart, dayOffset: dayOffset, period: period, isStart: true, allowBurstWaves: false)
                        )
                    }
                }
            }
        }

        candidates.sort { $0.date < $1.date }

        var recordedFirstFollowUpByPeriod: Set<Int> = []
        for (idx, item) in candidates.enumerated() {
            if scheduledCount >= maxBudget { break }

            let dayTag = item.dayOffset == 0 ? "today" : "d\(item.dayOffset)"
            let hasPermStartDuplicate = item.isStart && permStartScheduledPeriodIndices.contains(item.period.index)

            // 若该时间点已有永久循环锚点覆盖起点，则不重复发 T+0s，只为最近即将到来的时段补 T+30s / T+60s 接力响铃波！
            if !hasPermStartDuplicate {
                let msg = item.isStart
                    ? "\(item.period.name)打卡时段（\(item.period.getTimeRange())）已开始，请去官方平台打卡后回到本 App 确认"
                    : "\(item.period.name)时段尚未在本 App 确认打卡，请及时完成并确认"
                let content = makeContent(
                    title: "打卡提醒 · \(item.period.name)",
                    body: msg,
                    category: Self.CATEGORY_PERIOD_ALARM,
                    userInfo: [
                        "type": item.isStart ? "PERIOD_START" : "FOLLOW_UP",
                        "period_index": item.period.index,
                        "period_name": item.period.name,
                        "title": "打卡提醒",
                        "message": msg
                    ],
                    silent: alarmKitOwnsSound && item.dayOffset == 0
                )
                let comps = DateUtils.calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: item.date)
                let req = UNNotificationRequest(
                    identifier: "daka_\(dayTag)_p\(item.period.index)_c\(idx)_w0",
                    content: content,
                    trigger: UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
                )
                try? await center.add(req)
                scheduledCount += 1

                if item.dayOffset == 0 && !item.isStart && !recordedFirstFollowUpByPeriod.contains(item.period.index) {
                    recordedFirstFollowUpByPeriod.insert(item.period.index)
                    ReminderStateRepository.shared.recordNextFollowUp(
                        periodIndex: item.period.index,
                        triggerAtMillis: DateUtils.millis(item.date),
                        now: now
                    )
                    followUpNotes.append("p\(item.period.index)@\(DateUtils.timeFormatter.string(from: item.date))")
                }
            }

            // 仅在非 AlarmKit 模式（iOS 16~25 或未授权 AlarmKit）下追加 T+30s、T+60s 接力波；
            // AlarmKit 已开启时由系统闹钟持续响铃，禁止叠加波次防止滑动关闭后 30 秒再响！
            if !alarmKitOwnsSound && idx < 3 && item.allowBurstWaves {
                for wave in [1, 2] where scheduledCount < (maxBudget - 10) {
                    let waveDate = item.date.addingTimeInterval(TimeInterval(wave * 30))
                    guard waveDate > now.addingTimeInterval(2) else { continue }
                    let waveMsg = "【持续响铃第\(wave + 1)轮】\(item.period.name)尚未确认打卡，请立即处理！"
                    let waveContent = makeContent(
                        title: "🔔 强提醒 · \(item.period.name)",
                        body: waveMsg,
                        category: Self.CATEGORY_PERIOD_ALARM,
                        userInfo: [
                            "type": "BURST_WAVE",
                            "period_index": item.period.index,
                            "period_name": item.period.name,
                            "title": "打卡提醒",
                            "message": waveMsg
                        ]
                    )
                    let waveComps = DateUtils.calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: waveDate)
                    let waveReq = UNNotificationRequest(
                        identifier: "daka_\(dayTag)_p\(item.period.index)_c\(idx)_burst_w\(wave)",
                        content: waveContent,
                        trigger: UNCalendarNotificationTrigger(dateMatching: waveComps, repeats: false)
                    )
                    try? await center.add(waveReq)
                    scheduledCount += 1
                }
            }
        }

        // D. 调度 iOS BGAppRefreshTask 后台任务
        scheduleBackgroundTasks(periods: periods, completedStableIds: completedStableIds, now: now)

        let periodSummary = periods.map { "\($0.name)=\($0.getStartTime())" }.joined(separator: " | ")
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
        // 清理未来 2 分钟内即将接力的同轮 burst_w1 / burst_w2，确保用户点“我知道了”或进入 App 后不再多响残余波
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

        // 同步清理通知中心/锁屏已送达的该时段历史提醒，确认打卡后立即清爽消失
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
        // 若 iOS 26 AlarmKit 已授权，10 秒锁屏测试由 AlarmKit 独家负责，不叠加 40s 通知波次避免关闭后重响
        if SystemAlarmScheduler.shared.isAuthorized() {
            return
        }
        // 非 AlarmKit 机型：发 T+12.5s 与 T+42.5s 两波测试通知（留出 2.5s 裕量，避免与前台 10s 倒计时撞车）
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

    /// 评估某时段是否需要响铃（与 Android AlarmReceiver.checkAndNotify 一致）
    @MainActor
    func checkAndNotifyPeriod(periodIndex: Int, source: String, bypassCooldown: Bool = false) async {
        guard SettingsRepository.shared.isRemindersEnabled else { return }
        DiagnosticsStore.shared.recordAlarmReceiver(periodIndex: periodIndex)

        let interval = SettingsRepository.shared.checkIntervalMinutes
        let isCompleted = ManualSignManager.shared.isPeriodCompleted(periodIndex)
        if isCompleted {
            DiagnosticsStore.shared.recordAlarmDecision("已完成 -> 不提醒")
            await cancelTodayNotificationsForPeriod(periodIndex: periodIndex)
            return
        }

        if !bypassCooldown {
            let decision = ReminderCoordinator.evaluate(
                source: source,
                periodIndex: periodIndex,
                intervalMinutes: interval
            )
            if !decision.shouldNotify {
                DiagnosticsStore.shared.recordAlarmDecision(decision.reason)
                return
            }
        }

        let period = TimePeriodSettings.shared.getAllPeriods().first(where: { $0.index == periodIndex })
        let msg = period.map { "\($0.name)时段（\($0.getTimeRange())）尚未打卡确认，请及时完成" } ?? "请及时完成今日打卡"
        DiagnosticsStore.shared.recordAlarmDecision("未完成 -> 提醒 (\(source))")
        ReminderCoordinator.markTriggered(periodIndex: periodIndex, source: source)
        AlarmManagerService.shared.startAlarm(
            title: "打卡提醒",
            message: msg,
            periodIndex: periodIndex
        )
        await rescheduleAll()
    }

    /// 巡检当前活跃时段与逾期补提醒（前台、静音保活守卫每5~15秒、或 BGTask 唤醒时调用）
    @MainActor
    func performPeriodicInspection(source: String) async -> String {
        guard SettingsRepository.shared.isRemindersEnabled else {
            let msg = "\(source): 提醒已关闭"
            DiagnosticsStore.shared.recordWorkerCheck(msg)
            return msg
        }

        ManualSignManager.shared.checkAndResetIfNewDay()
        await checkAndNotifyGuardianIfNeeded(now: Date())

        let now = Date()
        let alarmKitAuthorized = SystemAlarmScheduler.shared.isAuthorized()
        let isAutomaticSource = (source == "KeepAliveGuard" || source == "OnActive" || source == "ForegroundTimer" || source == "BGAppRefresh")

        // iOS 26 AlarmKit 已授权时，定时/补提醒响铃完全交给系统级 AlarmKit 独占，
        // 避免后台 KeepAliveGuard 抢响导致滑动关闭后声音不停、或解锁进 App 时 OnActive 二次弹出 AlarmScreen！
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

        guard let currentPeriod = TimePeriodSettings.shared.getCurrentPeriod(at: now) else {
            let note = "\(source): 当前不在打卡时段"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }

        if ManualSignManager.shared.isPeriodCompleted(currentPeriod.index, now: now) {
            let note = "\(source): 当前时段(\(currentPeriod.name))已完成"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }

        let interval = SettingsRepository.shared.checkIntervalMinutes
        let decision = ReminderCoordinator.evaluate(
            source: source,
            periodIndex: currentPeriod.index,
            intervalMinutes: interval,
            now: now
        )
        if decision.shouldNotify && !AlarmManagerService.shared.isRinging {
            DiagnosticsStore.shared.recordAlarmDecision(decision.reason)
            ReminderCoordinator.markTriggered(periodIndex: currentPeriod.index, source: source, now: now)
            AlarmManagerService.shared.startAlarm(
                title: "打卡提醒",
                message: "\(currentPeriod.name)时段（\(currentPeriod.getTimeRange())）尚未确认打卡，请及时完成",
                periodIndex: currentPeriod.index
            )
            await rescheduleAll(now: now)
            let note = "\(source): 发现未打卡，已拉起强提醒(\(currentPeriod.name))"
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        } else {
            let note = decision.reason
            DiagnosticsStore.shared.recordWorkerCheck(note)
            return note
        }
    }

    /// 检查并发送家属通知（时段结束前 15 分钟内且未打卡时，每个时段每天仅推送一次）
    func checkAndNotifyGuardianIfNeeded(now: Date = Date()) async {
        let repo = SettingsRepository.shared
        guard repo.isRemindersEnabled, repo.guardianEnabled else { return }
        let sendKey = repo.guardianSendKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !sendKey.isEmpty else { return }

        let periods = TimePeriodSettings.shared.getAllPeriods()
        let records = ManualSignManager.shared.getTodayRecords(now: now)
        let today = DateUtils.todayString(from: now)

        for period in periods {
            let durationMinutes = period.endTotalMinutes - period.startTotalMinutes
            guard durationMinutes >= 15 else { continue }

            let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)
            let guardianWindowStart = endToday.addingTimeInterval(-15 * 60)

            if now >= guardianWindowStart && now <= endToday.addingTimeInterval(10 * 60) {
                let isCompleted = records.first(where: { $0.periodStableId == period.stableId })?.completed ?? false
                if isCompleted { continue }

                let sentKey = "guardian_sent_\(today)_\(period.stableId)"
                if defaults.bool(forKey: sentKey) { continue }

                let displayName = repo.guardianName.isEmpty ? "被监护人" : repo.guardianName
                let title = "\(displayName)\(period.name)还未打卡"
                let desp = "\(displayName)的\(period.name)打卡时段即将结束（剩余15分钟），目前尚未完成打卡，请提醒。"

                let result = await ServerChanApi.send(sendKey: sendKey, title: title, desp: desp)
                if case .success = result {
                    defaults.set(true, forKey: sentKey)
                    repo.lastGuardianPushSummary = "\(DateUtils.nowDateTimeString()) 推送成功 · \(period.name)未打卡预警"
                    DiagnosticsStore.shared.recordJobCheck("家属通知发送成功: \(title)")
                } else if case let .failure(err) = result {
                    repo.lastGuardianPushSummary = "\(DateUtils.nowDateTimeString()) 推送失败 · \(err.localizedDescription)"
                    DiagnosticsStore.shared.recordJobCheck("家属通知发送失败: \(err.localizedDescription)")
                }
            }
        }
    }

    func scheduleBackgroundTasks(
        periods: [TimePeriodSettings.PeriodConfig],
        completedStableIds: Set<String>,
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
            let upcomingGuardianDates = periods.compactMap { period -> Date? in
                guard !completedStableIds.contains(period.stableId) else { return nil }
                guard (period.endTotalMinutes - period.startTotalMinutes) >= 15 else { return nil }
                let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)
                let gDate = endToday.addingTimeInterval(-15 * 60)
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
