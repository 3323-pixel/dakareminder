import Foundation
import SwiftUI
#if canImport(AlarmKit)
import ActivityKit
import AlarmKit
import AppIntents
#endif

#if canImport(AlarmKit)
/// 锁屏「滑动关闭」系统闹钟回调：立即静音、写入冷却记录、清理残余通知，不强制弹出应用内闹钟页
@available(iOS 26.0, *)
struct DakaStopAlarmIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "关闭打卡提醒闹钟"
    static var description = IntentDescription("关闭当前系统打卡闹钟并记录已读冷却，避免解锁后重复弹窗")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "闹钟ID")
    var alarmID: String

    @Parameter(title: "时段序号")
    var periodIndex: Int

    @Parameter(title: "日程ID")
    var reminderId: String

    init() {
        self.alarmID = ""
        self.periodIndex = -1
        self.reminderId = ""
    }

    init(alarmID: String, periodIndex: Int, reminderId: String = "") {
        self.alarmID = alarmID
        self.periodIndex = periodIndex
        self.reminderId = reminderId
    }

    func perform() async throws -> some IntentResult {
        if let uuid = UUID(uuidString: alarmID) {
            try? AlarmManager.shared.stop(id: uuid)
        }
        await SystemAlarmScheduler.shared.handleUserStoppedSystemAlarm(
            alarmID: alarmID,
            periodIndex: periodIndex,
            reminderId: reminderId,
            isSnooze: false
        )
        return .result()
    }
}

/// 锁屏「N分钟后重响」系统闹钟回调：写入冷却状态并保留 AlarmKit 原生倒计时，避免解锁进 App 二次弹窗
@available(iOS 26.0, *)
struct DakaSnoozeAlarmIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "稍后重响打卡闹钟"
    static var description = IntentDescription("将当前系统打卡闹钟延后重响并记录冷却状态")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "闹钟ID")
    var alarmID: String

    @Parameter(title: "时段序号")
    var periodIndex: Int

    @Parameter(title: "日程ID")
    var reminderId: String

    init() {
        self.alarmID = ""
        self.periodIndex = -1
        self.reminderId = ""
    }

    init(alarmID: String, periodIndex: Int, reminderId: String = "") {
        self.alarmID = alarmID
        self.periodIndex = periodIndex
        self.reminderId = reminderId
    }

    func perform() async throws -> some IntentResult {
        await SystemAlarmScheduler.shared.handleUserStoppedSystemAlarm(
            alarmID: alarmID,
            periodIndex: periodIndex,
            reminderId: reminderId,
            isSnooze: true
        )
        return .result()
    }
}
#endif

/// iOS 26+ 原生 AlarmKit 系统级闹钟调度器（突破硬件静音开关、勿扰/专注模式，弹出系统级全屏锁屏闹钟）
/// 当 AlarmKit 已授权时，由 AlarmKit 作为锁屏/定时响铃的唯一权威发声源，杜绝与后台 AVAudioPlayer 及本地通知撞车。
final class SystemAlarmScheduler {
    static let shared = SystemAlarmScheduler()

    private struct TrackedAlarmMeta: Codable {
        let alarmId: String
        let periodIndex: Int
        let reminderId: String
        let isRepeatingDaily: Bool
    }

    private let defaults = UserDefaults.standard
    private let trackedIdsKey = "system_alarm_kit_tracked_ids_v1"
    private let trackedMetaKey = "system_alarm_kit_tracked_meta_v2"
    private let testAlarmIdKey = "system_alarm_kit_test_id_v1"

    private var observerTask: Task<Void, Never>?
    private var previouslyAlertingIds: Set<UUID> = []
    private var recentlyCancelledTestAlarmId: String?

    private init() {}

    var isSupportedOnCurrentOS: Bool {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) { return true }
        #endif
        return false
    }

    func authorizationStatusSummary() -> String {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            switch AlarmManager.shared.authorizationState {
            case .authorized: return "系统闹钟(AlarmKit)已授权"
            case .denied: return "系统闹钟(AlarmKit)被拒绝"
            case .notDetermined: return "系统闹钟(AlarmKit)待授权"
            @unknown default: return "系统闹钟(AlarmKit)未知状态"
            }
        }
        #endif
        return "iOS<26（使用通知+后台增强）"
    }

    func isAuthorized() -> Bool {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            return AlarmManager.shared.authorizationState == .authorized
        }
        #endif
        return false
    }

    @discardableResult
    func requestAuthorizationIfAvailable() async -> Bool {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            do {
                let state = try await AlarmManager.shared.requestAuthorization()
                if state == .authorized {
                    startObservingAlarmUpdates()
                }
                return state == .authorized
            } catch {
                print("[SystemAlarmScheduler] 请求 AlarmKit 权限失败: \(error.localizedDescription)")
                return false
            }
        }
        #endif
        return false
    }

    /// 监听 iOS 26 AlarmKit 实时状态流（响铃/倒计时/关闭），与 App 内部状态强同步
    func startObservingAlarmUpdates() {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            guard observerTask == nil else { return }
            observerTask = Task { [weak self] in
                for await alarms in AlarmManager.shared.alarmUpdates {
                    guard let self else { break }
                    await self.processAlarmStateSnapshot(alarms)
                }
            }
        }
        #endif
    }

    #if canImport(AlarmKit)
    @available(iOS 26.0, *)
    private func processAlarmStateSnapshot(_ alarms: [Alarm]) async {
        let metaMap = loadTrackedMetaMap()
        let currentAlerting = Set(alarms.filter { $0.state == .alerting }.map(\.id))
        let currentCountdown = Set(alarms.filter { $0.state == .countdown }.map(\.id))

        // 1. 新进入响铃态的系统闹钟 -> 标记冷却；仅当非刚启动的前台测试闹钟时才清理残余音频，避免竞态误杀前台铃声
        let newlyAlerting = currentAlerting.subtracting(previouslyAlertingIds)
        for id in newlyAlerting {
            let isCancelledTest = (id.uuidString == recentlyCancelledTestAlarmId)
            if isCancelledTest {
                try? AlarmManager.shared.stop(id: id)
                try? AlarmManager.shared.cancel(id: id)
                continue
            }
            if let meta = metaMap[id.uuidString] {
                await MainActor.run {
                    if !AlarmManagerService.shared.isRecentlyStartedInForeground() {
                        AlarmManagerService.shared.stopAlarm(recordDismiss: false)
                    }
                    if meta.periodIndex >= 0 {
                        ReminderCoordinator.markTriggered(periodIndex: meta.periodIndex, source: "AlarmKitAlert")
                    }
                    DiagnosticsStore.shared.recordAlarmReceiver(periodIndex: meta.periodIndex)
                    DiagnosticsStore.shared.recordAlarmDecision("系统闹钟(AlarmKit)响铃触发")
                }
            } else {
                await MainActor.run {
                    if !AlarmManagerService.shared.isRecentlyStartedInForeground() {
                        AlarmManagerService.shared.stopAlarm(recordDismiss: false)
                    }
                }
            }
            await NotificationScheduler.shared.clearBurstWaveNotifications()
        }

        // 2. 从响铃态退出（用户滑动关闭或点稍后重响）-> 立即标记已处理冷却，防止解锁进 App 又弹 AlarmScreen
        let endedAlerting = previouslyAlertingIds.subtracting(currentAlerting)
        for id in endedAlerting {
            let isSnooze = currentCountdown.contains(id)
            if let meta = metaMap[id.uuidString] {
                await handleUserStoppedSystemAlarm(
                    alarmID: id.uuidString,
                    periodIndex: meta.periodIndex,
                    reminderId: meta.reminderId,
                    isSnooze: isSnooze
                )
            } else {
                await handleUserStoppedSystemAlarm(
                    alarmID: id.uuidString,
                    periodIndex: -1,
                    reminderId: "",
                    isSnooze: isSnooze
                )
            }
        }

        previouslyAlertingIds = currentAlerting
    }
    #endif

    /// 统一处理用户通过锁屏「滑动关闭」或「N分钟后重响」操作结束系统闹钟
    func handleUserStoppedSystemAlarm(
        alarmID: String,
        periodIndex: Int,
        reminderId: String,
        isSnooze: Bool
    ) async {
        let now = Date()
        let effectivePeriodIndex: Int = {
            if periodIndex >= 0 { return periodIndex }
            return TimePeriodSettings.shared.getCurrentPeriod(at: now)?.index ?? -1
        }()

        await MainActor.run {
            // 彻底停掉任何可能残留的应用内响铃，且不再弹出全屏页
            AlarmManagerService.shared.stopAlarm(recordDismiss: false)
            DiagnosticsStore.shared.recordAlarmDismissTime()
            DiagnosticsStore.shared.recordAlarmDecision(
                isSnooze
                    ? "锁屏点击稍后重响 (AlarmKit, period=\(effectivePeriodIndex))"
                    : "锁屏滑动关闭闹钟 (AlarmKit, period=\(effectivePeriodIndex))"
            )
            if effectivePeriodIndex >= 0 {
                ReminderCoordinator.markTriggered(
                    periodIndex: effectivePeriodIndex,
                    source: isSnooze ? "AlarmKitSnooze" : "AlarmKitDismiss",
                    now: now
                )
                let key = ReminderStateRepository.shared.periodKey(periodIndex: effectivePeriodIndex, date: now)
                ReminderStateRepository.shared.markPeriodDismissed(explicitPeriodKey: key, now: now)
                let nextMs = FollowUpTiming.nextTriggerMillis(
                    nowMillis: DateUtils.millis(now),
                    intervalMinutes: SettingsRepository.shared.checkIntervalMinutes
                )
                ReminderStateRepository.shared.recordNextFollowUp(
                    periodIndex: effectivePeriodIndex,
                    triggerAtMillis: nextMs,
                    now: now
                )
            } else if !reminderId.isEmpty && isSnooze {
                TemporaryReminderStore.shared.snoozeReminder(id: reminderId, minutes: 10, now: now)
            }
        }
        await NotificationScheduler.shared.clearBurstWaveNotifications()
    }

    func cancelAllScheduledSystemAlarms(preservingCountdownForUncompleted completedPeriodIndices: Set<Int>? = nil) {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            let testIdStr = defaults.string(forKey: testAlarmIdKey)
            let metaMap = loadTrackedMetaMap()
            var keptMeta: [TrackedAlarmMeta] = []

            if let existing = try? AlarmManager.shared.alarms {
                for alarm in existing {
                    let idStr = alarm.id.uuidString
                    if idStr == testIdStr { continue }
                    if let completedSet = completedPeriodIndices,
                       (alarm.state == .countdown || alarm.state == .alerting),
                       let meta = metaMap[idStr],
                       (meta.periodIndex < 0 || !completedSet.contains(meta.periodIndex)) {
                        // 保留用户正在倒计时/响铃中的未完成时段闹钟，不因切回前台刷新而被意外取消
                        keptMeta.append(meta)
                        continue
                    }
                    try? AlarmManager.shared.cancel(id: alarm.id)
                }
            } else {
                let storedStrings = defaults.stringArray(forKey: trackedIdsKey) ?? []
                for str in storedStrings {
                    if let uuid = UUID(uuidString: str) {
                        try? AlarmManager.shared.cancel(id: uuid)
                    }
                }
            }

            if keptMeta.isEmpty {
                defaults.removeObject(forKey: trackedIdsKey)
                defaults.removeObject(forKey: trackedMetaKey)
            } else {
                saveTrackedMetas(keptMeta)
            }
        }
        #endif
    }

    /// 调度一次 10 秒测试系统闹钟（iOS 26 真机锁屏实测 AlarmKit 突破静音/专注模式）
    func scheduleTenSecondTestAlarm(seconds: TimeInterval = 10) async {
        cancelTenSecondTestAlarm()
        guard SettingsRepository.shared.isRemindersEnabled else { return }
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            guard AlarmManager.shared.authorizationState == .authorized else { return }
            let fireDate = Date().addingTimeInterval(max(seconds, 5))
            if let id = await scheduleSingleSystemAlarm(
                title: "打卡提醒 · 10秒测试",
                schedule: .fixed(fireDate),
                snoozeMinutes: 1,
                periodIndex: -1,
                reminderId: ""
            ) {
                defaults.set(id.uuidString, forKey: testAlarmIdKey)
            }
        }
        #endif
    }

    func cancelTenSecondTestAlarm() {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            if let str = defaults.string(forKey: testAlarmIdKey), let uuid = UUID(uuidString: str) {
                recentlyCancelledTestAlarmId = str
                try? AlarmManager.shared.stop(id: uuid)
                try? AlarmManager.shared.cancel(id: uuid)
            }
            defaults.removeObject(forKey: testAlarmIdKey)
        }
        #endif
    }

    /// 立即停止所有正在响铃中的 AlarmKit 系统闹钟（防止从应用内点关闭后系统闹钟仍在后台响铃）
    func stopAllAlertingSystemAlarms() {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            if let existing = try? AlarmManager.shared.alarms {
                for alarm in existing where alarm.state == .alerting {
                    try? AlarmManager.shared.stop(id: alarm.id)
                }
            }
        }
        #endif
    }

    /// 同步调度 iOS 26 系统级闹钟（含时段起点、当日未完成时段的间隔补提醒及近期日程）
    func syncSystemAlarms(
        periods: [TimePeriodSettings.PeriodConfig],
        completedStableIds: Set<String>,
        intervalMinutes: Int,
        tempReminders: [TemporaryReminder],
        now: Date = Date()
    ) async -> Int {
        let completedPeriodIndices = Set(
            periods.filter { completedStableIds.contains($0.stableId) }.map(\.index)
        )
        cancelAllScheduledSystemAlarms(
            preservingCountdownForUncompleted: SettingsRepository.shared.isRemindersEnabled ? completedPeriodIndices : nil
        )

        guard SettingsRepository.shared.isRemindersEnabled else { return 0 }

        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            if AlarmManager.shared.authorizationState == .notDetermined {
                _ = try? await AlarmManager.shared.requestAuthorization()
            }
            guard AlarmManager.shared.authorizationState == .authorized else {
                return 0
            }

            startObservingAlarmUpdates()

            var trackedMetas = loadTrackedMetas()
            let activeCountdownPeriodIndices = Set(trackedMetas.map(\.periodIndex))
            let allWeekdays: [Locale.Weekday] = [.monday, .tuesday, .wednesday, .thursday, .friday, .saturday, .sunday]

            // 1. 每个打卡时段的系统闹钟
            for period in periods {
                let isCompletedToday = completedStableIds.contains(period.stableId)
                let startToday = DateUtils.combine(date: now, hour: period.startHour, minute: period.startMinute, second: 0)
                let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)

                if isCompletedToday && now < startToday {
                    // 今日已“提前确认”且尚未到点：跳过今日，调度明日固定时间闹钟
                    if let tomorrow = DateUtils.calendar.date(byAdding: .day, value: 1, to: startToday) {
                        if let id = await scheduleSingleSystemAlarm(
                            title: "打卡提醒 · \(period.name)",
                            schedule: .fixed(tomorrow),
                            snoozeMinutes: intervalMinutes,
                            periodIndex: period.index
                        ) {
                            trackedMetas.append(TrackedAlarmMeta(alarmId: id.uuidString, periodIndex: period.index, reminderId: "", isRepeatingDaily: false))
                        }
                    }
                } else {
                    // 每日循环系统闹钟（永不过期）
                    let relTime = Alarm.Schedule.Relative.Time(hour: period.startHour, minute: period.startMinute)
                    let relSchedule = Alarm.Schedule.relative(.init(time: relTime, repeats: .weekly(allWeekdays)))
                    if let id = await scheduleSingleSystemAlarm(
                        title: "打卡提醒 · \(period.name)",
                        schedule: relSchedule,
                        snoozeMinutes: intervalMinutes,
                        periodIndex: period.index
                    ) {
                        trackedMetas.append(TrackedAlarmMeta(alarmId: id.uuidString, periodIndex: period.index, reminderId: "", isRepeatingDaily: true))
                    }

                    // 若当前正处于该未完成时段内（或即将进入），补充后续每 N 分钟追呼与结束前15分钟兜底系统闹钟
                    if !isCompletedToday && endToday > now && !activeCountdownPeriodIndices.contains(period.index) {
                        var nextFollowUpDate: Date
                        if now >= startToday {
                            let state = ReminderStateRepository.shared.getPeriodState(periodIndex: period.index, date: now)
                            let nextMs = FollowUpTiming.nextTriggerMillis(
                                nowMillis: DateUtils.millis(now),
                                intervalMinutes: intervalMinutes,
                                lastRemindedAt: state.lastRemindedAt
                            )
                            nextFollowUpDate = DateUtils.dateFromMillis(nextMs)
                        } else {
                            nextFollowUpDate = startToday.addingTimeInterval(TimeInterval(intervalMinutes * 60))
                        }

                        // 最多为每个未完成时段安排后续 2 个间隔补提醒（防止触碰 AlarmKit 数量上限）
                        var scheduledFollowUps: [Date] = []
                        while scheduledFollowUps.count < 2 && nextFollowUpDate < endToday {
                            if nextFollowUpDate > now.addingTimeInterval(5) {
                                if let id = await scheduleSingleSystemAlarm(
                                    title: "\(period.name)未确认打卡",
                                    schedule: .fixed(nextFollowUpDate),
                                    snoozeMinutes: intervalMinutes,
                                    periodIndex: period.index
                                ) {
                                    trackedMetas.append(TrackedAlarmMeta(alarmId: id.uuidString, periodIndex: period.index, reminderId: "", isRepeatingDaily: false))
                                    scheduledFollowUps.append(nextFollowUpDate)
                                }
                            }
                            nextFollowUpDate = nextFollowUpDate.addingTimeInterval(TimeInterval(intervalMinutes * 60))
                        }

                        let lastCallDate = endToday.addingTimeInterval(-15 * 60)
                        let collidesExisting = scheduledFollowUps.contains { abs($0.timeIntervalSince(lastCallDate)) <= 60 }
                        if (period.endTotalMinutes - period.startTotalMinutes) >= 15 &&
                            lastCallDate > now.addingTimeInterval(5) &&
                            !collidesExisting {
                            if let id = await scheduleSingleSystemAlarm(
                                title: "\(period.name)剩15分钟结束",
                                schedule: .fixed(lastCallDate),
                                snoozeMinutes: 5,
                                periodIndex: period.index
                            ) {
                                trackedMetas.append(TrackedAlarmMeta(alarmId: id.uuidString, periodIndex: period.index, reminderId: "", isRepeatingDaily: false))
                            }
                        }
                    }
                }
            }

            // 2. 近期临时日程的系统闹钟（最多前 4 条未来日程）
            for rem in tempReminders.prefix(4) {
                guard rem.state != TemporaryReminder.STATE_COMPLETED && rem.state != TemporaryReminder.STATE_MISSED else { continue }
                let trigger = rem.getTriggerDate()
                guard trigger > now.addingTimeInterval(5) else { continue }
                if let id = await scheduleSingleSystemAlarm(
                    title: rem.title,
                    schedule: .fixed(trigger),
                    snoozeMinutes: 10,
                    periodIndex: -1,
                    reminderId: rem.id
                ) {
                    trackedMetas.append(TrackedAlarmMeta(alarmId: id.uuidString, periodIndex: -1, reminderId: rem.id, isRepeatingDaily: false))
                }
            }

            saveTrackedMetas(trackedMetas)
            return trackedMetas.count
        }
        #endif
        return 0
    }

    private func saveTrackedMetas(_ metas: [TrackedAlarmMeta]) {
        defaults.set(metas.map(\.alarmId), forKey: trackedIdsKey)
        if let data = try? JSONEncoder().encode(metas) {
            defaults.set(data, forKey: trackedMetaKey)
        }
    }

    private func loadTrackedMetas() -> [TrackedAlarmMeta] {
        guard let data = defaults.data(forKey: trackedMetaKey),
              let decoded = try? JSONDecoder().decode([TrackedAlarmMeta].self, from: data) else {
            return []
        }
        return decoded
    }

    private func loadTrackedMetaMap() -> [String: TrackedAlarmMeta] {
        var map: [String: TrackedAlarmMeta] = [:]
        for item in loadTrackedMetas() {
            map[item.alarmId] = item
        }
        return map
    }

    #if canImport(AlarmKit)
    @available(iOS 26.0, *)
    private struct DakaAlarmMetadata: AlarmMetadata {}

    @available(iOS 26.0, *)
    private func scheduleSingleSystemAlarm(
        title: String,
        schedule: Alarm.Schedule,
        snoozeMinutes: Int,
        periodIndex: Int,
        reminderId: String = ""
    ) async -> UUID? {
        let alarmId = UUID()
        let stopBtn = AlarmButton(
            text: LocalizedStringResource(stringLiteral: "停止"),
            textColor: .white,
            systemImageName: "xmark.circle.fill"
        )

        // 只保留系统原生停止按钮（✕），不展示无文字的 ↻ 稍后重响按钮，避免误点进入倒计时条；
        // 未完成时段的后续提醒由调度器按间隔自动排期。
        let alertPresentation: AlarmPresentation.Alert
        if #available(iOS 26.1, *) {
            alertPresentation = AlarmPresentation.Alert(
                title: LocalizedStringResource(stringLiteral: title)
            )
        } else {
            alertPresentation = AlarmPresentation.Alert(
                title: LocalizedStringResource(stringLiteral: title),
                stopButton: stopBtn
            )
        }

        let presentation = AlarmPresentation(alert: alertPresentation)
        let attributes = AlarmAttributes(
            presentation: presentation,
            metadata: DakaAlarmMetadata(),
            tintColor: Color(red: 0x4C/255, green: 0xAF/255, blue: 0x50/255)
        )

        let stopIntent = DakaStopAlarmIntent(
            alarmID: alarmId.uuidString,
            periodIndex: periodIndex,
            reminderId: reminderId
        )

        // 使用苹果系统原生默认闹钟铃声（.default），100% 稳定响铃且突破静音/勿扰，避免早期 iOS 26 自定义 .named 静音坑
        let config = AlarmManager.AlarmConfiguration(
            countdownDuration: nil,
            schedule: schedule,
            attributes: attributes,
            stopIntent: stopIntent,
            secondaryIntent: nil,
            sound: .default
        )

        do {
            _ = try await AlarmManager.shared.schedule(id: alarmId, configuration: config)
            return alarmId
        } catch {
            print("[SystemAlarmScheduler] AlarmKit 调度跳过/回退: \(error.localizedDescription)")
            return nil
        }
    }
    #endif
}
