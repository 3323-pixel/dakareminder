import Foundation

/// 时间段配置管理（1:1 复刻 Android TimePeriodSettings）
final class TimePeriodSettings {
    static let shared = TimePeriodSettings()
    static let MAX_PERIODS = 5

    struct PeriodConfig: Codable, Identifiable, Equatable {
        let stableId: String
        var index: Int
        var name: String
        var startHour: Int
        var startMinute: Int
        var endHour: Int
        var endMinute: Int

        var id: String { stableId }

        func getStartTime() -> String {
            String(format: "%02d:%02d", startHour, startMinute)
        }

        func getEndTime() -> String {
            String(format: "%02d:%02d", endHour, endMinute)
        }

        func getTimeRange() -> String {
            "\(getStartTime())-\(getEndTime())"
        }

        var startTotalMinutes: Int { startHour * 60 + startMinute }
        var endTotalMinutes: Int { endHour * 60 + endMinute }

        func isActive(at date: Date) -> Bool {
            let hm = DateUtils.hourMinute(from: date)
            let nowSeconds = hm.hour * 3600 + hm.minute * 60 + hm.second
            let startSeconds = startHour * 3600 + startMinute * 60
            let endSeconds = endHour * 3600 + endMinute * 60
            return nowSeconds >= startSeconds && nowSeconds <= endSeconds
        }

        static func generateNewId() -> String {
            UUID().uuidString.lowercased()
        }
    }

    static let DEFAULT_PERIODS: [PeriodConfig] = [
        PeriodConfig(
            stableId: "period_9_30_11_0",
            index: 0,
            name: "早上",
            startHour: 9,
            startMinute: 30,
            endHour: 11,
            endMinute: 0
        ),
        PeriodConfig(
            stableId: "period_14_20_17_0",
            index: 1,
            name: "下午",
            startHour: 14,
            startMinute: 20,
            endHour: 17,
            endMinute: 0
        ),
        PeriodConfig(
            stableId: "period_20_20_23_0",
            index: 2,
            name: "晚上",
            startHour: 20,
            startMinute: 20,
            endHour: 23,
            endMinute: 0
        )
    ]

    private let defaults: UserDefaults
    private let storageKey = "daka_time_periods_v1"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    static func validatePeriodStatic(_ config: PeriodConfig) -> String? {
        if !(0...23).contains(config.startHour) || !(0...23).contains(config.endHour) {
            return "小时必须在0-23之间"
        }
        if !(0...59).contains(config.startMinute) || !(0...59).contains(config.endMinute) {
            return "分钟必须在0-59之间"
        }
        let startMinutes = config.startHour * 60 + config.startMinute
        let endMinutes = config.endHour * 60 + config.endMinute
        if startMinutes >= endMinutes {
            return "开始时间必须早于结束时间"
        }
        if config.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "时段名称不能为空"
        }
        return nil
    }

    static func validateNoOverlap(_ config: PeriodConfig, all: [PeriodConfig]) -> String? {
        let start = config.startHour * 60 + config.startMinute
        let end = config.endHour * 60 + config.endMinute
        for p in all {
            if p.index == config.index { continue }
            let ps = p.startHour * 60 + p.startMinute
            let pe = p.endHour * 60 + p.endMinute
            if start < pe && end > ps {
                return "时间段与 \(p.name)(\(p.getTimeRange())) 冲突"
            }
        }
        return nil
    }

    static func findFirstAvailableSlot(periods: [PeriodConfig]) -> (startMinutes: Int, endMinutes: Int)? {
        let existing = periods.sorted {
            if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
            return $0.startMinute < $1.startMinute
        }
        let total = 24 * 60
        let step = 10
        let duration = 60
        var start = 0
        while start < (total - duration) {
            let end = start + duration
            let overlap = existing.contains { p in
                let ps = p.startHour * 60 + p.startMinute
                let pe = p.endHour * 60 + p.endMinute
                return start < pe && end > ps
            }
            if !overlap {
                return (start, end)
            }
            start += step
        }
        return nil
    }

    func getAllPeriods() -> [PeriodConfig] {
        guard let data = defaults.data(forKey: storageKey),
              let decoded = try? JSONDecoder().decode([PeriodConfig].self, from: data) else {
            return Self.DEFAULT_PERIODS
        }
        return Array(decoded.prefix(Self.MAX_PERIODS)).sorted {
            if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
            return $0.startMinute < $1.startMinute
        }
    }

    func getPeriodCount() -> Int {
        min(getAllPeriods().count, Self.MAX_PERIODS)
    }

    func savePeriod(_ config: PeriodConfig) {
        var current = getAllPeriods()
        if let idx = current.firstIndex(where: { $0.index == config.index || $0.stableId == config.stableId }) {
            current[idx] = config
        } else if current.count < Self.MAX_PERIODS {
            current.append(config)
        }
        persist(current)
    }

    func resetToDefault() {
        persist(Self.DEFAULT_PERIODS)
    }

    func replaceAllPeriods(_ newPeriods: [PeriodConfig]) {
        let normalized = Array(newPeriods.prefix(Self.MAX_PERIODS))
            .sorted {
                if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
                return $0.startMinute < $1.startMinute
            }
            .enumerated()
            .map { idx, item -> PeriodConfig in
                var copy = item
                copy.index = idx
                return copy
            }
        if normalized.isEmpty {
            persist(Self.DEFAULT_PERIODS)
        } else {
            persist(normalized)
        }
    }

    func createNewPeriodConfig() -> PeriodConfig? {
        let periods = getAllPeriods()
        guard periods.count < Self.MAX_PERIODS else { return nil }
        guard let slot = Self.findFirstAvailableSlot(periods: periods) else { return nil }
        let nextIndex = (periods.map(\.index).max() ?? -1) + 1
        return PeriodConfig(
            stableId: PeriodConfig.generateNewId(),
            index: min(nextIndex, Self.MAX_PERIODS - 1),
            name: "自定义",
            startHour: slot.startMinutes / 60,
            startMinute: slot.startMinutes % 60,
            endHour: slot.endMinutes / 60,
            endMinute: slot.endMinutes % 60
        )
    }

    func addAndSavePeriod(_ config: PeriodConfig) {
        var current = getAllPeriods()
        guard current.count < Self.MAX_PERIODS else { return }
        current.append(config)
        let sorted = current.sorted {
            if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
            return $0.startMinute < $1.startMinute
        }.enumerated().map { newIdx, item -> PeriodConfig in
            var copy = item
            copy.index = newIdx
            return copy
        }
        persist(sorted)
    }

    func removePeriodAndReindex(targetIndex: Int) {
        let filtered = getAllPeriods()
            .filter { $0.index != targetIndex }
            .sorted {
                if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
                return $0.startMinute < $1.startMinute
            }
            .enumerated()
            .map { newIndex, period -> PeriodConfig in
                var copy = period
                copy.index = newIndex
                return copy
            }
        persist(filtered)
    }

    func getCurrentPeriod(at date: Date = Date()) -> PeriodConfig? {
        getAllPeriods().first { $0.isActive(at: date) }
    }

    private func persist(_ list: [PeriodConfig]) {
        if let data = try? JSONEncoder().encode(list) {
            defaults.set(data, forKey: storageKey)
        }
    }
}
