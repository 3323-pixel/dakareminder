import Foundation

/// 提醒状态存储、防抖闸门与提醒协调器（1:1 复刻 ReminderStateRepository + ReminderGate + ReminderCoordinator）
final class ReminderStateRepository {
    static let shared = ReminderStateRepository()

    struct ActiveSession: Equatable {
        let id: String
        let type: String
        let periodKey: String
        let reminderId: String
        let source: String
        let startedAt: Int64
    }

    struct PeriodState: Equatable {
        let periodKey: String
        let lastRemindedAt: Int64
        let lastDismissedAt: Int64
        let lastCompletedAt: Int64
        let nextFollowUpAt: Int64
    }

    private let defaults: UserDefaults

    private enum Keys {
        static let lastAlarmTime = "state_global_last_alarm_time"
        static let lastAlarmMinute = "state_global_last_alarm_minute"
        static let lastDismissTime = "state_global_last_dismiss_time"
        static let lastDismissMinute = "state_global_last_dismiss_minute"

        static let activeSessionId = "state_active_session_id"
        static let activeSessionType = "state_active_session_type"
        static let activePeriodKey = "state_active_period_key"
        static let activeReminderId = "state_active_reminder_id"
        static let activeSource = "state_active_source"
        static let activeStartedAt = "state_active_started_at"
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func periodKey(periodIndex: Int, date: Date = Date()) -> String {
        "\(DateUtils.todayString(from: date))_\(periodIndex)"
    }

    private func lastRemindedKey(_ periodKey: String) -> String { "state_period_\(periodKey)_last_reminded" }
    private func lastDismissedKey(_ periodKey: String) -> String { "state_period_\(periodKey)_last_dismissed" }
    private func lastCompletedKey(_ periodKey: String) -> String { "state_period_\(periodKey)_last_completed" }
    private func nextFollowUpKey(_ periodKey: String) -> String { "state_period_\(periodKey)_next_follow_up" }

    var lastAlarmTime: Int64 { defaults.object(forKey: Keys.lastAlarmTime) as? Int64 ?? 0 }
    var lastAlarmMinuteKey: Int64 { defaults.object(forKey: Keys.lastAlarmMinute) as? Int64 ?? 0 }
    var lastDismissTime: Int64 { defaults.object(forKey: Keys.lastDismissTime) as? Int64 ?? 0 }
    var lastDismissMinuteKey: Int64 { defaults.object(forKey: Keys.lastDismissMinute) as? Int64 ?? 0 }

    func getPeriodState(periodIndex: Int, date: Date = Date()) -> PeriodState {
        let key = periodKey(periodIndex: periodIndex, date: date)
        return PeriodState(
            periodKey: key,
            lastRemindedAt: defaults.object(forKey: lastRemindedKey(key)) as? Int64 ?? 0,
            lastDismissedAt: defaults.object(forKey: lastDismissedKey(key)) as? Int64 ?? 0,
            lastCompletedAt: defaults.object(forKey: lastCompletedKey(key)) as? Int64 ?? 0,
            nextFollowUpAt: defaults.object(forKey: nextFollowUpKey(key)) as? Int64 ?? 0
        )
    }

    func getActiveSession() -> ActiveSession? {
        guard let id = defaults.string(forKey: Keys.activeSessionId), !id.isEmpty else {
            return nil
        }
        return ActiveSession(
            id: id,
            type: defaults.string(forKey: Keys.activeSessionType) ?? "PERIOD",
            periodKey: defaults.string(forKey: Keys.activePeriodKey) ?? "",
            reminderId: defaults.string(forKey: Keys.activeReminderId) ?? "",
            source: defaults.string(forKey: Keys.activeSource) ?? "",
            startedAt: defaults.object(forKey: Keys.activeStartedAt) as? Int64 ?? 0
        )
    }

    func markPeriodTriggered(periodIndex: Int, source: String, now: Date = Date()) {
        let nowMs = DateUtils.millis(now)
        let key = periodKey(periodIndex: periodIndex, date: now)
        defaults.set(nowMs, forKey: Keys.lastAlarmTime)
        defaults.set(nowMs / 60_000, forKey: Keys.lastAlarmMinute)
        defaults.set(nowMs, forKey: lastRemindedKey(key))
        defaults.set(UUID().uuidString.lowercased(), forKey: Keys.activeSessionId)
        defaults.set("PERIOD", forKey: Keys.activeSessionType)
        defaults.set(key, forKey: Keys.activePeriodKey)
        defaults.set("", forKey: Keys.activeReminderId)
        defaults.set(source, forKey: Keys.activeSource)
        defaults.set(nowMs, forKey: Keys.activeStartedAt)
    }

    func markPeriodDismissed(explicitPeriodKey: String? = nil, now: Date = Date()) {
        let nowMs = DateUtils.millis(now)
        let targetKey = explicitPeriodKey ?? getActiveSession()?.periodKey ?? ""
        defaults.set(nowMs, forKey: Keys.lastDismissTime)
        defaults.set(nowMs / 60_000, forKey: Keys.lastDismissMinute)
        if !targetKey.isEmpty {
            defaults.set(nowMs, forKey: lastDismissedKey(targetKey))
        }
        clearActiveSession()
    }

    func clearActiveSession() {
        defaults.removeObject(forKey: Keys.activeSessionId)
        defaults.removeObject(forKey: Keys.activeSessionType)
        defaults.removeObject(forKey: Keys.activePeriodKey)
        defaults.removeObject(forKey: Keys.activeReminderId)
        defaults.removeObject(forKey: Keys.activeSource)
        defaults.removeObject(forKey: Keys.activeStartedAt)
    }

    func markPeriodCompleted(periodIndex: Int, now: Date = Date()) {
        let nowMs = DateUtils.millis(now)
        let key = periodKey(periodIndex: periodIndex, date: now)
        defaults.set(nowMs, forKey: lastCompletedKey(key))
        if (defaults.string(forKey: Keys.activePeriodKey) ?? "") == key {
            clearActiveSession()
        }
    }

    func recordNextFollowUp(periodIndex: Int, triggerAtMillis: Int64, now: Date = Date()) {
        let key = periodKey(periodIndex: periodIndex, date: now)
        defaults.set(triggerAtMillis, forKey: nextFollowUpKey(key))
    }

    func clearNextFollowUp(periodIndex: Int, now: Date = Date()) {
        let key = periodKey(periodIndex: periodIndex, date: now)
        defaults.removeObject(forKey: nextFollowUpKey(key))
    }

    func markScheduleTriggered(reminderId: String, source: String = "Schedule", now: Date = Date()) {
        let nowMs = DateUtils.millis(now)
        defaults.set(nowMs, forKey: Keys.lastAlarmTime)
        defaults.set(nowMs / 60_000, forKey: Keys.lastAlarmMinute)
        defaults.set(UUID().uuidString.lowercased(), forKey: Keys.activeSessionId)
        defaults.set("SCHEDULE", forKey: Keys.activeSessionType)
        defaults.set("", forKey: Keys.activePeriodKey)
        defaults.set(reminderId, forKey: Keys.activeReminderId)
        defaults.set(source, forKey: Keys.activeSource)
        defaults.set(nowMs, forKey: Keys.activeStartedAt)
    }

    func markScheduleSnoozed(reminderId: String, snoozeUntilMillis: Int64) {
        if (defaults.string(forKey: Keys.activeReminderId) ?? "") == reminderId {
            clearActiveSession()
        }
    }

    func markScheduleCompleted(reminderId: String) {
        if (defaults.string(forKey: Keys.activeReminderId) ?? "") == reminderId {
            clearActiveSession()
        }
    }

    func getActiveSessionSummary() -> String {
        guard let active = getActiveSession() else { return "无" }
        switch active.type {
        case "PERIOD": return "\(active.type) \(active.periodKey) source=\(active.source)"
        case "SCHEDULE": return "\(active.type) \(active.reminderId) source=\(active.source)"
        default: return "\(active.type) source=\(active.source)"
        }
    }

    func getPeriodStateSummary(periodIndex: Int) -> String {
        let state = getPeriodState(periodIndex: periodIndex)
        return "lastReminded=\(state.lastRemindedAt), lastDismissed=\(state.lastDismissedAt), lastCompleted=\(state.lastCompletedAt), nextFollowUp=\(state.nextFollowUpAt)"
    }
}

enum ReminderGate {
    private static let MIN_INTERVAL_MS: Int64 = 60_000

    static func shouldBlock(
        source: String,
        repo: ReminderStateRepository = .shared,
        now: Date = Date()
    ) -> (blocked: Bool, reason: String?) {
        let nowMs = DateUtils.millis(now)
        let lastAlarm = repo.lastAlarmTime
        let lastAlarmMinute = repo.lastAlarmMinuteKey
        let nowMinute = nowMs / 60_000
        let sec = DateUtils.hourMinute(from: now).second

        if lastAlarmMinute > 0 && lastAlarmMinute == nowMinute {
            let remain = 60 - sec
            return (true, "同分钟锁定(\(source)): 剩余\(remain)秒")
        }
        if lastAlarm > 0 && (nowMs - lastAlarm) < MIN_INTERVAL_MS {
            let remain = max(0, (MIN_INTERVAL_MS - (nowMs - lastAlarm)) / 1000)
            return (true, "60秒锁定(\(source)): 剩余\(remain)秒")
        }
        return (false, nil)
    }
}

enum ReminderCoordinator {
    struct Decision: Equatable {
        let shouldNotify: Bool
        let reason: String
    }

    static func evaluate(
        source: String,
        periodIndex: Int,
        intervalMinutes: Int,
        repo: ReminderStateRepository = .shared,
        now: Date = Date()
    ) -> Decision {
        let nowMs = DateUtils.millis(now)
        let nowMinuteKey = nowMs / 60_000
        let lockMillis: Int64 = 2 * 60 * 1000

        let periodState = repo.getPeriodState(periodIndex: periodIndex, date: now)
        let lastDismiss = repo.lastDismissTime
        let lastDismissMinute = repo.lastDismissMinuteKey
        let sec = DateUtils.hourMinute(from: now).second

        if lastDismissMinute > 0 && lastDismissMinute == nowMinuteKey {
            let remain = 60 - sec
            DiagnosticsStore.shared.recordLockRemaining("同分钟锁定: 剩余\(remain)秒")
            return Decision(shouldNotify: false, reason: "\(source)：同分钟内锁定 -> 跳过")
        }
        if lastDismiss > 0 && (nowMs - lastDismiss) < lockMillis {
            let remain = max(0, (lockMillis - (nowMs - lastDismiss)) / 1000)
            DiagnosticsStore.shared.recordLockRemaining("2分钟锁定: 剩余\(remain)秒")
            return Decision(shouldNotify: false, reason: "\(source)：关闭弹窗后2分钟内 -> 跳过")
        }

        let currentKey = repo.periodKey(periodIndex: periodIndex, date: now)
        if periodState.periodKey == currentKey &&
            FollowUpTiming.isStillInInterval(
                nowMillis: nowMs,
                lastRemindedAt: periodState.lastRemindedAt,
                intervalMinutes: intervalMinutes
            ) {
            return Decision(shouldNotify: false, reason: "\(source)：\(intervalMinutes)分钟内已提醒过 -> 跳过")
        }

        let gate = ReminderGate.shouldBlock(source: source, repo: repo, now: now)
        if gate.blocked {
            return Decision(shouldNotify: false, reason: gate.reason ?? "\(source)锁定")
        }

        return Decision(shouldNotify: true, reason: "\(source)：允许提醒")
    }

    static func markTriggered(periodIndex: Int, source: String = "unknown", now: Date = Date()) {
        ReminderStateRepository.shared.markPeriodTriggered(periodIndex: periodIndex, source: source, now: now)
    }
}
