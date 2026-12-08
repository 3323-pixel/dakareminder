import Foundation

/// 手动打卡记录管理器（1:1 复刻 Android ManualSignManager，支持固定时段、早中晚+间隔、全天按次）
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
        let baseTimeRange: String
        let earliestAllowedSignMillis: Int64?
        let previousSignMillis: Int64?
        let latestDeadlineMillis: Int64?
        let exactStartTriggerMillis: Int64
        let fullTargetSurvivalMillis: Int64?
        let survivalDeadlineMillis: Int64?
        let impossibleToday: Bool
        let missedWindow: Bool
        let waitingPreviousName: String?
        let baseStartHour: Int
        let baseStartMinute: Int

        var id: String { periodStableId }

        init(
            periodStableId: String,
            periodIndex: Int,
            periodName: String,
            timeRange: String,
            completed: Bool,
            signTime: Int64?,
            baseTimeRange: String? = nil,
            earliestAllowedSignMillis: Int64? = nil,
            previousSignMillis: Int64? = nil,
            latestDeadlineMillis: Int64? = nil,
            exactStartTriggerMillis: Int64 = 0,
            fullTargetSurvivalMillis: Int64? = nil,
            survivalDeadlineMillis: Int64? = nil,
            impossibleToday: Bool = false,
            missedWindow: Bool = false,
            waitingPreviousName: String? = nil,
            baseStartHour: Int = 0,
            baseStartMinute: Int = 0
        ) {
            self.periodStableId = periodStableId
            self.periodIndex = periodIndex
            self.periodName = periodName
            self.timeRange = timeRange
            self.completed = completed
            self.signTime = signTime
            self.baseTimeRange = baseTimeRange ?? timeRange
            self.earliestAllowedSignMillis = earliestAllowedSignMillis
            self.previousSignMillis = previousSignMillis
            self.latestDeadlineMillis = latestDeadlineMillis
            self.exactStartTriggerMillis = exactStartTriggerMillis
            self.fullTargetSurvivalMillis = fullTargetSurvivalMillis
            self.survivalDeadlineMillis = survivalDeadlineMillis
            self.impossibleToday = impossibleToday
            self.missedWindow = missedWindow
            self.waitingPreviousName = waitingPreviousName
            self.baseStartHour = baseStartHour
            self.baseStartMinute = baseStartMinute
        }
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

    enum SignError: LocalizedError, Equatable {
        case invalidPeriod
        case alreadyCompleted
        case notCompletedYet
        case validationFailed(String)

        var errorDescription: String? {
            switch self {
            case .invalidPeriod: return "无效的时段"
            case .alreadyCompleted: return "该时段已经打过卡了"
            case .notCompletedYet: return "该时段尚未打卡，无法校准时间"
            case .validationFailed(let reason): return reason
            }
        }
    }

    private let defaults: UserDefaults
    private let timePeriodSettings: TimePeriodSettings
    private let settingsRepository: SettingsRepository

    private let signCountKey = "manual_sign_count"
    private let lastResetDateKey = "manual_sign_last_reset_date"
    private let historyStorageKey = "manual_sign_history_v1"
    private let maxHistoryDays = 30

    init(
        defaults: UserDefaults = .standard,
        timePeriodSettings: TimePeriodSettings = .shared,
        settingsRepository: SettingsRepository? = nil
    ) {
        self.defaults = defaults
        self.timePeriodSettings = timePeriodSettings
        if let settingsRepository {
            self.settingsRepository = settingsRepository
        } else if defaults === UserDefaults.standard {
            self.settingsRepository = .shared
        } else {
            self.settingsRepository = SettingsRepository(defaults: defaults)
        }
    }

    private func periodTimeKey(_ stableId: String) -> String {
        "manual_period_\(stableId)_time"
    }

    private func periodCompletedKey(_ stableId: String) -> String {
        "manual_period_\(stableId)_completed"
    }

    private func readStoredTimestamp(for stableId: String) -> Int64 {
        if let num = defaults.object(forKey: periodTimeKey(stableId)) as? NSNumber {
            return num.int64Value
        }
        return 0
    }

    func extractSignTimesMap(for baseSlots: [CheckInRuleEngine.BaseSlotSpec]) -> [String: Int64] {
        var map: [String: Int64] = [:]
        for slot in baseSlots {
            let completed = defaults.bool(forKey: periodCompletedKey(slot.stableId))
            let ts = readStoredTimestamp(for: slot.stableId)
            if completed && ts > 0 {
                map[slot.stableId] = ts
            }
        }
        return map
    }

    func resolveTodaySlots(now: Date = Date()) -> [CheckInRuleEngine.ResolvedSlot] {
        checkAndResetIfNewDay(now: now)
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        let baseSlots = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
        let signMap = extractSignTimesMap(for: baseSlots)
        return CheckInRuleEngine.resolveTodaySlots(
            config: ruleConfig,
            configuredPeriods: periods,
            completedSignTimesByStableId: signMap,
            day: now,
            nowMillis: DateUtils.millis(now)
        )
    }

    /// 获取当前时刻处于有效可打且无需等待冷却的未完成槽位
    func getActiveSlotForReminder(at now: Date = Date()) -> CheckInRuleEngine.ResolvedSlot? {
        let nowMillis = DateUtils.millis(now)
        return resolveTodaySlots(now: now).first { $0.isActiveForReminder(nowMillis: nowMillis) }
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
        for preset in CheckInRuleConfig.WIDE_THREE_PERIODS {
            defaults.set(Int64(0), forKey: periodTimeKey(preset.stableId))
            defaults.set(false, forKey: periodCompletedKey(preset.stableId))
        }
        for idx in 0..<CheckInRuleConfig.MAX_FLEXIBLE_COUNT {
            let flexId = "flex_slot_\(idx)"
            defaults.set(Int64(0), forKey: periodTimeKey(flexId))
            defaults.set(false, forKey: periodCompletedKey(flexId))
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
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        guard let stableId = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
            .first(where: { $0.index == periodIndex })?.stableId else {
            return false
        }
        return defaults.bool(forKey: periodCompletedKey(stableId))
    }

    func recordSign(
        _ periodIndex: Int,
        customSignTimeMillis: Int64? = nil,
        now: Date = Date()
    ) -> Result<SignRecord, Error> {
        checkAndResetIfNewDay(now: now)
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        let baseSlots = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
        guard let targetSpec = baseSlots.first(where: { $0.index == periodIndex }) else {
            return .failure(SignError.invalidPeriod)
        }
        if defaults.bool(forKey: periodCompletedKey(targetSpec.stableId)) {
            return .failure(SignError.alreadyCompleted)
        }

        let existingMap = extractSignTimesMap(for: baseSlots)
        let nowMillis = DateUtils.millis(now)
        let recordTimestamp = customSignTimeMillis ?? nowMillis

        if customSignTimeMillis != nil || ruleConfig.resolvedMode() != .fixed {
            if let validationErr = CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex: periodIndex,
                candidateMillis: recordTimestamp,
                config: ruleConfig,
                configuredPeriods: periods,
                existingSignTimesByStableId: existingMap,
                day: now,
                nowMillis: nowMillis
            ) {
                return .failure(SignError.validationFailed(validationErr))
            }
        }

        defaults.set(recordTimestamp, forKey: periodTimeKey(targetSpec.stableId))
        defaults.set(true, forKey: periodCompletedKey(targetSpec.stableId))
        var updatedMap = existingMap
        updatedMap[targetSpec.stableId] = recordTimestamp
        let newCount = updatedMap.count
        defaults.set(newCount, forKey: signCountKey)
        archiveCurrentSnapshot(forDate: DateUtils.todayString(from: now))
        return .success(
            SignRecord(
                periodIndex: periodIndex,
                periodStableId: targetSpec.stableId,
                timestamp: recordTimestamp,
                totalCount: newCount
            )
        )
    }

    /// 校准今日已完成打卡项的实际打卡时间（双向校验前后间隔并更新存档）
    func updateCompletedSignTime(
        _ periodIndex: Int,
        newSignTimeMillis: Int64,
        now: Date = Date()
    ) -> Result<SignRecord, Error> {
        checkAndResetIfNewDay(now: now)
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        let baseSlots = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
        guard let targetSpec = baseSlots.first(where: { $0.index == periodIndex }) else {
            return .failure(SignError.invalidPeriod)
        }
        guard defaults.bool(forKey: periodCompletedKey(targetSpec.stableId)) else {
            return .failure(SignError.notCompletedYet)
        }

        var existingWithoutSelf = extractSignTimesMap(for: baseSlots)
        existingWithoutSelf.removeValue(forKey: targetSpec.stableId)

        let nowMillis = DateUtils.millis(now)
        if let validationErr = CheckInRuleEngine.validateCustomSignTime(
            targetSlotIndex: periodIndex,
            candidateMillis: newSignTimeMillis,
            config: ruleConfig,
            configuredPeriods: periods,
            existingSignTimesByStableId: existingWithoutSelf,
            day: now,
            nowMillis: nowMillis
        ) {
            return .failure(SignError.validationFailed(validationErr))
        }

        existingWithoutSelf[targetSpec.stableId] = newSignTimeMillis
        let newCount = existingWithoutSelf.count
        defaults.set(newSignTimeMillis, forKey: periodTimeKey(targetSpec.stableId))
        defaults.set(newCount, forKey: signCountKey)
        archiveCurrentSnapshot(forDate: DateUtils.todayString(from: now))
        return .success(
            SignRecord(
                periodIndex: periodIndex,
                periodStableId: targetSpec.stableId,
                timestamp: newSignTimeMillis,
                totalCount: newCount
            )
        )
    }

    func getPeriodSignTime(_ periodIndex: Int, now: Date = Date()) -> Int64? {
        checkAndResetIfNewDay(now: now)
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        guard let stableId = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
            .first(where: { $0.index == periodIndex })?.stableId else {
            return nil
        }
        let val = readStoredTimestamp(for: stableId)
        return val > 0 ? val : nil
    }

    func getTodayRecords(now: Date = Date()) -> [PeriodRecord] {
        let resolved = resolveTodaySlots(now: now)
        return resolved.map { slot in
            PeriodRecord(
                periodStableId: slot.stableId,
                periodIndex: slot.index,
                periodName: slot.name,
                timeRange: slot.effectiveTimeRange(),
                completed: slot.completed,
                signTime: slot.signTimeMillis,
                baseTimeRange: slot.baseTimeRange(),
                earliestAllowedSignMillis: slot.earliestAllowedSignMillis,
                previousSignMillis: slot.previousSignMillis,
                latestDeadlineMillis: slot.latestDeadlineMillis,
                exactStartTriggerMillis: slot.exactStartTriggerMillis,
                fullTargetSurvivalMillis: slot.fullTargetSurvivalMillis,
                survivalDeadlineMillis: slot.survivalDeadlineMillis,
                impossibleToday: slot.impossibleToday,
                missedWindow: slot.missedWindow,
                waitingPreviousName: slot.waitingPreviousSlotName,
                baseStartHour: slot.baseStartHour,
                baseStartMinute: slot.baseStartMinute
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
        let ruleConfig = settingsRepository.checkInRuleConfig
        let periods = timePeriodSettings.getAllPeriods()
        let baseSlots = CheckInRuleEngine.getBaseSlots(config: ruleConfig, configuredPeriods: periods)
        guard !baseSlots.isEmpty else { return }
        let items = baseSlots.map { slot -> PeriodHistoryItem in
            let completed = defaults.bool(forKey: periodCompletedKey(slot.stableId))
            let rawTime = readStoredTimestamp(for: slot.stableId)
            return PeriodHistoryItem(
                periodStableId: slot.stableId,
                periodName: slot.name,
                timeRange: slot.baseTimeRange(),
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
