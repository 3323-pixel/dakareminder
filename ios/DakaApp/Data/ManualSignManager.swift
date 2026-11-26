import Foundation

/// 手动打卡记录管理器（1:1 复刻 Android ManualSignManager）
final class ManualSignManager {
    static let shared = ManualSignManager()

    struct SignRecord: Equatable {
        let periodIndex: Int
        let periodStableId: String
        let timestamp: Int64
        let totalCount: Int
    }

    struct PeriodRecord: Identifiable, Equatable {
        let periodStableId: String
        let periodIndex: Int
        let periodName: String
        let timeRange: String
        let completed: Bool
        let signTime: Int64?

        var id: String { periodStableId }
    }

    /// 纯本地历史记录项（仅存设备本地，不上传）
    struct PeriodHistoryItem: Codable, Identifiable, Equatable {
        let periodStableId: String
        let periodName: String
        let timeRange: String
        let completed: Bool
        let signTime: Int64?

        var id: String { periodStableId }
    }

    struct DailyHistoryEntry: Codable, Identifiable, Equatable {
        let date: String // YYYY-MM-DD
        var items: [PeriodHistoryItem]

        var id: String { date }
        var completedCount: Int { items.filter(\.completed).count }
        var totalCount: Int { items.count }
        var isAllCompleted: Bool { totalCount > 0 && completedCount == totalCount }
    }

    enum SignError: LocalizedError {
        case invalidPeriod
        case alreadyCompleted

        var errorDescription: String? {
            switch self {
            case .invalidPeriod: return "无效的时段"
            case .alreadyCompleted: return "该时段已经打过卡了"
            }
        }
    }

    private let defaults: UserDefaults
    private let timePeriodSettings: TimePeriodSettings

    private let signCountKey = "manual_sign_count"
    private let lastResetDateKey = "manual_sign_last_reset_date"
    private let historyStorageKey = "manual_sign_history_v1"
    private let maxHistoryDays = 30

    init(
        defaults: UserDefaults = .standard,
        timePeriodSettings: TimePeriodSettings = .shared
    ) {
        self.defaults = defaults
        self.timePeriodSettings = timePeriodSettings
    }

    private func periodTimeKey(_ stableId: String) -> String {
        "manual_period_\(stableId)_time"
    }

    private func periodCompletedKey(_ stableId: String) -> String {
        "manual_period_\(stableId)_completed"
    }

    @discardableResult
    func checkAndResetIfNewDay(now: Date = Date()) -> Bool {
        let today = DateUtils.todayString(from: now)
        let lastResetDate = defaults.string(forKey: lastResetDateKey)
        if lastResetDate != today {
            if let previousDate = lastResetDate, !previousDate.isEmpty {
                archiveCurrentSnapshot(forDate: previousDate)
            }
            resetDailyData(today: today)
            return true
        }
        return false
    }

    private func resetDailyData(today: String) {
        let periods = timePeriodSettings.getAllPeriods()
        defaults.set(0, forKey: signCountKey)
        defaults.set(today, forKey: lastResetDateKey)
        for period in periods {
            defaults.set(Int64(0), forKey: periodTimeKey(period.stableId))
            defaults.set(false, forKey: periodCompletedKey(period.stableId))
        }
    }

    func resetNow(now: Date = Date()) {
        resetDailyData(today: DateUtils.todayString(from: now))
    }

    func getTodaySignCount(now: Date = Date()) -> Int {
        checkAndResetIfNewDay(now: now)
        return getTodayRecords(now: now).filter(\.completed).count
    }

    func isPeriodCompleted(_ periodIndex: Int, now: Date = Date()) -> Bool {
        checkAndResetIfNewDay(now: now)
        guard let stableId = timePeriodSettings.getAllPeriods().first(where: { $0.index == periodIndex })?.stableId else {
            return false
        }
        return defaults.bool(forKey: periodCompletedKey(stableId))
    }

    func recordSign(_ periodIndex: Int, now: Date = Date()) -> Result<SignRecord, Error> {
        checkAndResetIfNewDay(now: now)
        guard let stableId = timePeriodSettings.getAllPeriods().first(where: { $0.index == periodIndex })?.stableId else {
            return .failure(SignError.invalidPeriod)
        }
        if isPeriodCompleted(periodIndex, now: now) {
            return .failure(SignError.alreadyCompleted)
        }

        let timestamp = DateUtils.millis(now)
        defaults.set(timestamp, forKey: periodTimeKey(stableId))
        defaults.set(true, forKey: periodCompletedKey(stableId))
        let newCount = getTodayRecords(now: now).filter(\.completed).count
        defaults.set(newCount, forKey: signCountKey)
        archiveCurrentSnapshot(forDate: DateUtils.todayString(from: now))
        return .success(SignRecord(periodIndex: periodIndex, periodStableId: stableId, timestamp: timestamp, totalCount: newCount))
    }

    func getPeriodSignTime(_ periodIndex: Int, now: Date = Date()) -> Int64? {
        checkAndResetIfNewDay(now: now)
        guard let stableId = timePeriodSettings.getAllPeriods().first(where: { $0.index == periodIndex })?.stableId else {
            return nil
        }
        let val = defaults.object(forKey: periodTimeKey(stableId)) as? Int64 ?? 0
        return val > 0 ? val : nil
    }

    func getTodayRecords(now: Date = Date()) -> [PeriodRecord] {
        checkAndResetIfNewDay(now: now)
        let periods = timePeriodSettings.getAllPeriods()
        return periods.map { period in
            let completed = defaults.bool(forKey: periodCompletedKey(period.stableId))
            let rawTime = defaults.object(forKey: periodTimeKey(period.stableId)) as? Int64 ?? 0
            let signTime: Int64? = rawTime > 0 ? rawTime : nil
            return PeriodRecord(
                periodStableId: period.stableId,
                periodIndex: period.index,
                periodName: period.name,
                timeRange: period.getTimeRange(),
                completed: completed,
                signTime: signTime
            )
        }
    }

    /// 获取近 30 天纯本地打卡记录（含今天实时状态，按日期倒序）
    func getHistoryEntries(limit: Int = 30, now: Date = Date()) -> [DailyHistoryEntry] {
        checkAndResetIfNewDay(now: now)
        let todayStr = DateUtils.todayString(from: now)
        let todayItems = getTodayRecords(now: now).map {
            PeriodHistoryItem(
                periodStableId: $0.periodStableId,
                periodName: $0.periodName,
                timeRange: $0.timeRange,
                completed: $0.completed,
                signTime: $0.signTime
            )
        }

        var map: [String: DailyHistoryEntry] = [:]
        for entry in loadStoredHistory() {
            map[entry.date] = entry
        }
        map[todayStr] = DailyHistoryEntry(date: todayStr, items: todayItems)

        return map.values
            .sorted { $0.date > $1.date }
            .prefix(max(limit, 1))
            .map { $0 }
    }

    private func archiveCurrentSnapshot(forDate dateStr: String) {
        let periods = timePeriodSettings.getAllPeriods()
        guard !periods.isEmpty else { return }
        let items = periods.map { period -> PeriodHistoryItem in
            let completed = defaults.bool(forKey: periodCompletedKey(period.stableId))
            let rawTime = defaults.object(forKey: periodTimeKey(period.stableId)) as? Int64 ?? 0
            return PeriodHistoryItem(
                periodStableId: period.stableId,
                periodName: period.name,
                timeRange: period.getTimeRange(),
                completed: completed,
                signTime: rawTime > 0 ? rawTime : nil
            )
        }
        var stored = loadStoredHistory().filter { $0.date != dateStr }
        stored.append(DailyHistoryEntry(date: dateStr, items: items))
        stored.sort { $0.date > $1.date }
        let trimmed = Array(stored.prefix(maxHistoryDays))
        if let data = try? JSONEncoder().encode(trimmed) {
            defaults.set(data, forKey: historyStorageKey)
        }
    }

    private func loadStoredHistory() -> [DailyHistoryEntry] {
        guard let data = defaults.data(forKey: historyStorageKey),
              let decoded = try? JSONDecoder().decode([DailyHistoryEntry].self, from: data) else {
            return []
        }
        return decoded
    }
}
