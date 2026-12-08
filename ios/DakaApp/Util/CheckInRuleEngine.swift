import Foundation

enum CheckInRuleMode: String, Codable, CaseIterable, Equatable {
    case fixed = "FIXED"
    case periodInterval = "PERIOD_INTERVAL"
    case flexibleQuota = "FLEXIBLE_QUOTA"

    var storageValue: String { rawValue }

    var displayName: String {
        switch self {
        case .fixed: return "固定时段"
        case .periodInterval: return "早中晚+间隔"
        case .flexibleQuota: return "全天按次"
        }
    }

    static func fromStorage(_ raw: String?) -> CheckInRuleMode {
        guard let raw else { return .fixed }
        return Self.allCases.first(where: { $0.rawValue == raw }) ?? .fixed
    }
}

struct CheckInRuleConfig: Codable, Equatable {
    static let DEFAULT_MIN_INTERVAL_MINUTES = 240 // 4 小时
    static let MAX_INTERVAL_CONFIG_MINUTES = 720  // 12 小时
    static let MAX_FLEXIBLE_COUNT = 6

    var mode: String
    var minIntervalMinutes: Int
    var maxIntervalMinutes: Int
    var dailyTargetCount: Int
    var dayStartHour: Int
    var dayStartMinute: Int
    var dayEndHour: Int
    var dayEndMinute: Int
    var leadRemindMinutes: Int
    var urgentDeadlineAlertEnabled: Bool

    init(
        mode: String = CheckInRuleMode.fixed.storageValue,
        minIntervalMinutes: Int = Self.DEFAULT_MIN_INTERVAL_MINUTES,
        maxIntervalMinutes: Int = 0,
        dailyTargetCount: Int = 3,
        dayStartHour: Int = 8,
        dayStartMinute: Int = 0,
        dayEndHour: Int = 23,
        dayEndMinute: Int = 59,
        leadRemindMinutes: Int = 30,
        urgentDeadlineAlertEnabled: Bool = true
    ) {
        self.mode = mode
        self.minIntervalMinutes = minIntervalMinutes
        self.maxIntervalMinutes = maxIntervalMinutes
        self.dailyTargetCount = dailyTargetCount
        self.dayStartHour = dayStartHour
        self.dayStartMinute = dayStartMinute
        self.dayEndHour = dayEndHour
        self.dayEndMinute = dayEndMinute
        self.leadRemindMinutes = leadRemindMinutes
        self.urgentDeadlineAlertEnabled = urgentDeadlineAlertEnabled
    }

    enum CodingKeys: String, CodingKey {
        case mode
        case minIntervalMinutes
        case maxIntervalMinutes
        case dailyTargetCount
        case dayStartHour
        case dayStartMinute
        case dayEndHour
        case dayEndMinute
        case leadRemindMinutes
        case urgentDeadlineAlertEnabled
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.mode = try c.decodeIfPresent(String.self, forKey: .mode) ?? CheckInRuleMode.fixed.storageValue
        self.minIntervalMinutes = try c.decodeIfPresent(Int.self, forKey: .minIntervalMinutes) ?? Self.DEFAULT_MIN_INTERVAL_MINUTES
        self.maxIntervalMinutes = try c.decodeIfPresent(Int.self, forKey: .maxIntervalMinutes) ?? 0
        self.dailyTargetCount = try c.decodeIfPresent(Int.self, forKey: .dailyTargetCount) ?? 3
        self.dayStartHour = try c.decodeIfPresent(Int.self, forKey: .dayStartHour) ?? 8
        self.dayStartMinute = try c.decodeIfPresent(Int.self, forKey: .dayStartMinute) ?? 0
        self.dayEndHour = try c.decodeIfPresent(Int.self, forKey: .dayEndHour) ?? 23
        self.dayEndMinute = try c.decodeIfPresent(Int.self, forKey: .dayEndMinute) ?? 59
        self.leadRemindMinutes = try c.decodeIfPresent(Int.self, forKey: .leadRemindMinutes) ?? 30
        self.urgentDeadlineAlertEnabled = try c.decodeIfPresent(Bool.self, forKey: .urgentDeadlineAlertEnabled) ?? true
    }

    func resolvedMode() -> CheckInRuleMode {
        CheckInRuleMode.fromStorage(mode)
    }

    func effectiveMinIntervalMinutes() -> Int {
        switch resolvedMode() {
        case .fixed:
            return 0
        case .periodInterval, .flexibleQuota:
            return min(max(minIntervalMinutes, 0), Self.MAX_INTERVAL_CONFIG_MINUTES)
        }
    }

    func effectiveMaxIntervalMinutes() -> Int {
        switch resolvedMode() {
        case .fixed:
            return 0
        case .periodInterval, .flexibleQuota:
            return min(max(maxIntervalMinutes, 0), Self.MAX_INTERVAL_CONFIG_MINUTES)
        }
    }

    func sanitized() -> CheckInRuleConfig {
        let safeMode = resolvedMode().storageValue
        let safeMin = min(max(minIntervalMinutes, 0), Self.MAX_INTERVAL_CONFIG_MINUTES)
        let rawMax = min(max(maxIntervalMinutes, 0), Self.MAX_INTERVAL_CONFIG_MINUTES)
        let safeMax = (rawMax > 0 && safeMin > 0 && rawMax < safeMin) ? safeMin : rawMax
        let safeCount = min(max(dailyTargetCount, 1), Self.MAX_FLEXIBLE_COUNT)
        let safeStartH = min(max(dayStartHour, 0), 22)
        let safeStartM = min(max(dayStartMinute, 0), 59)
        var safeEndH = min(max(dayEndHour, 1), 23)
        var safeEndM = min(max(dayEndMinute, 0), 59)
        if safeEndH * 60 + safeEndM <= safeStartH * 60 + safeStartM + 30 {
            let fixedEnd = min(safeStartH * 60 + safeStartM + 120, 23 * 60 + 55)
            safeEndH = fixedEnd / 60
            safeEndM = fixedEnd % 60
        }
        let safeLead = min(max(leadRemindMinutes, 5), 180)
        return CheckInRuleConfig(
            mode: safeMode,
            minIntervalMinutes: safeMin,
            maxIntervalMinutes: safeMax,
            dailyTargetCount: safeCount,
            dayStartHour: safeStartH,
            dayStartMinute: safeStartM,
            dayEndHour: safeEndH,
            dayEndMinute: safeEndM,
            leadRemindMinutes: safeLead,
            urgentDeadlineAlertEnabled: urgentDeadlineAlertEnabled
        )
    }

    func summarySubtitle() -> String {
        let m = resolvedMode()
        if m == .fixed { return "固定时间段打卡" }
        var parts: [String] = []
        if m == .periodInterval {
            parts.append("分时段打卡")
        } else {
            let cnt = min(max(dailyTargetCount, 1), Self.MAX_FLEXIBLE_COUNT)
            parts.append("每日打满\(cnt)次")
        }
        let minM = effectiveMinIntervalMinutes()
        let maxM = effectiveMaxIntervalMinutes()
        if minM > 0 { parts.append("间隔满\(CheckInRuleEngine.formatDurationShort(minM))") }
        if maxM > 0 { parts.append("不超\(CheckInRuleEngine.formatDurationShort(maxM))") }
        return parts.joined(separator: " · ")
    }

    static let WIDE_THREE_PERIODS: [TimePeriodSettings.PeriodConfig] = [
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[0].stableId,
            index: 0,
            name: "上午",
            startHour: 8,
            startMinute: 0,
            endHour: 12,
            endMinute: 0
        ),
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[1].stableId,
            index: 1,
            name: "下午",
            startHour: 12,
            startMinute: 0,
            endHour: 18,
            endMinute: 0
        ),
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[2].stableId,
            index: 2,
            name: "晚上",
            startHour: 18,
            startMinute: 0,
            endHour: 23,
            endMinute: 59
        )
    ]

    static let LEGACY_V113_WIDE_THREE_PERIODS: [TimePeriodSettings.PeriodConfig] = [
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[0].stableId,
            index: 0,
            name: "上午",
            startHour: 8,
            startMinute: 0,
            endHour: 11,
            endMinute: 55
        ),
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[1].stableId,
            index: 1,
            name: "下午",
            startHour: 12,
            startMinute: 0,
            endHour: 17,
            endMinute: 55
        ),
        TimePeriodSettings.PeriodConfig(
            stableId: TimePeriodSettings.DEFAULT_PERIODS[2].stableId,
            index: 2,
            name: "晚上",
            startHour: 18,
            startMinute: 0,
            endHour: 23,
            endMinute: 0
        )
    ]

    static func isDefaultOrLegacyWidePeriods(_ periods: [TimePeriodSettings.PeriodConfig]) -> Bool {
        periods == TimePeriodSettings.DEFAULT_PERIODS || periods == LEGACY_V113_WIDE_THREE_PERIODS
    }
}

enum CheckInRuleEngine {
    static let DEADLINE_WARNING_LEAD_MINUTES: [Int] = [30, 15, 5]

    struct BaseSlotSpec: Equatable, Identifiable {
        let stableId: String
        let index: Int
        let name: String
        let baseStartHour: Int
        let baseStartMinute: Int
        let baseEndHour: Int
        let baseEndMinute: Int

        var id: String { stableId }

        func baseTimeRange() -> String {
            String(format: "%02d:%02d-%02d:%02d", baseStartHour, baseStartMinute, baseEndHour, baseEndMinute)
        }
    }

    struct ResolvedSlot: Equatable, Identifiable {
        let stableId: String
        let index: Int
        let name: String
        let baseStartHour: Int
        let baseStartMinute: Int
        let baseEndHour: Int
        let baseEndMinute: Int
        let effectiveStartHour: Int
        let effectiveStartMinute: Int
        let effectiveEndHour: Int
        let effectiveEndMinute: Int
        let exactStartTriggerMillis: Int64
        let latestDeadlineMillis: Int64
        let fullTargetSurvivalMillis: Int64
        let survivalDeadlineMillis: Int64
        let earliestAllowedSignMillis: Int64?
        let previousSignMillis: Int64?
        let completed: Bool
        let signTimeMillis: Int64?
        let impossibleToday: Bool
        let missedWindow: Bool
        let waitingPreviousSlotName: String?

        var id: String { stableId }

        func effectiveTimeRange() -> String {
            String(format: "%02d:%02d-%02d:%02d", effectiveStartHour, effectiveStartMinute, effectiveEndHour, effectiveEndMinute)
        }

        func baseTimeRange() -> String {
            String(format: "%02d:%02d-%02d:%02d", baseStartHour, baseStartMinute, baseEndHour, baseEndMinute)
        }

        func isActiveForReminder(nowMillis: Int64) -> Bool {
            if completed || impossibleToday || missedWindow { return false }
            if waitingPreviousSlotName != nil { return false }
            if let earliest = earliestAllowedSignMillis, nowMillis < earliest { return false }
            return nowMillis >= exactStartTriggerMillis && nowMillis < latestDeadlineMillis
        }
    }

    enum SignEligibility: Equatable {
        case allowed
        case cooldownLocked(unlockAtMillis: Int64, previousSignMillis: Int64, requiredMinutes: Int)
        case waitingPreviousSlot(previousSlotName: String)
        case waitingPeriodStart(periodName: String, startText: String)
        case pastWindow(periodName: String, rangeText: String)
        case impossibleToday(previousSignMillis: Int64, requiredMinutes: Int)
    }

    static func combineMillis(
        day: Date,
        hour: Int,
        minute: Int,
        second: Int = 0,
        extraMillis: Int64 = 0,
        calendar: Calendar = DateUtils.calendar
    ) -> Int64 {
        var comps = calendar.dateComponents([.year, .month, .day], from: day)
        comps.hour = hour
        comps.minute = minute
        comps.second = second
        let date = calendar.date(from: comps) ?? day
        return Int64(floor(date.timeIntervalSince1970)) * 1000 + extraMillis
    }

    static func hourMinute(
        fromMillis millis: Int64,
        calendar: Calendar = DateUtils.calendar
    ) -> (hour: Int, minute: Int) {
        let date = Date(timeIntervalSince1970: TimeInterval(millis) / 1000.0)
        let comps = calendar.dateComponents([.hour, .minute], from: date)
        return (comps.hour ?? 0, comps.minute ?? 0)
    }

    static func formatDurationShort(_ minutes: Int) -> String {
        if minutes <= 0 { return "不限" }
        let h = minutes / 60
        let m = minutes % 60
        if h > 0 && m > 0 { return "\(h)小时\(m)分" }
        if h > 0 { return "\(h)小时" }
        return "\(m)分钟"
    }

    static func formatMillisHm(
        _ millis: Int64,
        calendar: Calendar = DateUtils.calendar
    ) -> String {
        let hm = hourMinute(fromMillis: millis, calendar: calendar)
        return String(format: "%02d:%02d", hm.hour, hm.minute)
    }

    static func formatSurvivalDeadlineHm(
        _ millis: Int64,
        calendar: Calendar = DateUtils.calendar
    ) -> String {
        formatMillisHm(millis, calendar: calendar)
    }

    /// 计算某个时段结束点对应的精确截止毫秒时间戳：
    /// - 固定时段模式：取 HH:mm:59.999
    /// - 间隔模式（早中晚+间隔 / 全天按次）：23:59 取 23:59:59.999；其余如 12:00 / 18:00 / 20:00 取整点 HH:mm:00.000
    static func computeRawWindowEndMillis(
        day: Date,
        endHour: Int,
        endMinute: Int,
        mode: CheckInRuleMode,
        calendar: Calendar = DateUtils.calendar
    ) -> Int64 {
        if mode == .fixed {
            return combineMillis(day: day, hour: endHour, minute: endMinute, second: 59, extraMillis: 999, calendar: calendar)
        }
        if endHour == 23 && endMinute == 59 {
            return combineMillis(day: day, hour: 23, minute: 59, second: 59, extraMillis: 999, calendar: calendar)
        }
        return combineMillis(day: day, hour: endHour, minute: endMinute, second: 0, extraMillis: 0, calendar: calendar)
    }

    /// 静态倒推打满今日全部目标次数时，每一档的「理论最晚极限打卡时间」
    /// 公式：L_{N-1} = H_{N-1}，L_i = min(H_i, L_{i+1} - minGap)
    static func computeFullTargetSurvivalDeadlines(
        config: CheckInRuleConfig,
        configuredPeriods: [TimePeriodSettings.PeriodConfig],
        day: Date = Date(),
        calendar: Calendar = DateUtils.calendar
    ) -> [(spec: BaseSlotSpec, deadlineMillis: Int64)] {
        let clean = config.sanitized()
        let mode = clean.resolvedMode()
        let baseSlots = getBaseSlots(config: clean, configuredPeriods: configuredPeriods)
        guard !baseSlots.isEmpty else { return [] }
        let minGapMs = Int64(clean.effectiveMinIntervalMinutes()) * 60_000

        let rawEnds: [Int64] = baseSlots.map { spec in
            if mode == .flexibleQuota {
                return computeRawWindowEndMillis(day: day, endHour: clean.dayEndHour, endMinute: clean.dayEndMinute, mode: mode, calendar: calendar)
            } else {
                return computeRawWindowEndMillis(day: day, endHour: spec.baseEndHour, endMinute: spec.baseEndMinute, mode: mode, calendar: calendar)
            }
        }

        var survivals = Array(repeating: Int64(0), count: baseSlots.count)
        survivals[baseSlots.count - 1] = rawEnds[baseSlots.count - 1]
        if baseSlots.count >= 2 {
            for i in stride(from: baseSlots.count - 2, through: 0, by: -1) {
                if minGapMs > 0 {
                    survivals[i] = min(rawEnds[i], survivals[i + 1] - minGapMs)
                } else {
                    survivals[i] = rawEnds[i]
                }
            }
        }
        return baseSlots.enumerated().map { idx, spec in
            (spec: spec, deadlineMillis: survivals[idx])
        }
    }

    /// 统一生成全屏强提醒 / 本地通知 / 守护人推送的标题与提示文案
    static func buildAlarmTitleAndMessage(
        targetSlot: ResolvedSlot?,
        allSlots: [ResolvedSlot],
        ruleCfg: CheckInRuleConfig,
        nowMillis: Int64 = DateUtils.millis(),
        calendar: Calendar = DateUtils.calendar
    ) -> (title: String, message: String) {
        let isIntervalMode = ruleCfg.resolvedMode() != .fixed
        let isUrgentSurvival: Bool
        if let targetSlot, isIntervalMode,
           targetSlot.survivalDeadlineMillis > nowMillis,
           (targetSlot.survivalDeadlineMillis - nowMillis) <= 35 * 60_000 {
            isUrgentSurvival = true
        } else {
            isUrgentSurvival = false
        }

        let title = isUrgentSurvival ? "极限时间预警" : "打卡提醒"
        let msg: String
        if isUrgentSurvival, let targetSlot {
            let limitText = formatSurvivalDeadlineHm(targetSlot.survivalDeadlineMillis, calendar: calendar)
            let remainMins = max(Int64(1), (targetSlot.survivalDeadlineMillis - nowMillis + 59_999) / 60_000)
            let totalSlots = allSlots.count
            let maxAchievable = computeMaxAchievableCountToday(slots: allSlots, nowMillis: nowMillis)
            let consequence: String
            if maxAchievable >= totalSlots {
                consequence = "超过 \(limitText) 今日将无法打满 \(totalSlots) 次"
            } else {
                consequence = "超过 \(limitText) 将再缺一次（今日最多仅剩 \(maxAchievable) 次）"
            }
            msg = "紧急！「\(targetSlot.name)」最晚极限 \(limitText)（仅剩 \(remainMins) 分钟），\(consequence)！"
        } else if let targetSlot, ruleCfg.effectiveMinIntervalMinutes() > 0 && targetSlot.index > 0 {
            let limitHint = targetSlot.survivalDeadlineMillis > 0
                ? "（最晚极限 \(formatSurvivalDeadlineHm(targetSlot.survivalDeadlineMillis, calendar: calendar))）"
                : ""
            msg = "「\(targetSlot.name)」间隔已满足\(limitHint)，请前往官方平台打卡并回本应用确认"
        } else if let targetSlot {
            let limitHint = (isIntervalMode && targetSlot.survivalDeadlineMillis > 0)
                ? "（最晚极限 \(formatSurvivalDeadlineHm(targetSlot.survivalDeadlineMillis, calendar: calendar))）"
                : ""
            msg = "请及时完成「\(targetSlot.name)」\(limitHint)，完成后回本应用验证确认"
        } else {
            msg = "请及时完成今日打卡"
        }
        return (title, msg)
    }

    static func buildBaselineUrgentWarningMessage(
        slotName: String,
        survivalDeadlineMillis: Int64,
        leadMinutes: Int,
        totalSlots: Int,
        calendar: Calendar = DateUtils.calendar
    ) -> (title: String, message: String) {
        let limitText = formatSurvivalDeadlineHm(survivalDeadlineMillis, calendar: calendar)
        let msg = "紧急！「\(slotName)」最晚极限 \(limitText)（仅剩 \(max(1, leadMinutes)) 分钟），超过 \(limitText) 今日将无法打满 \(totalSlots) 次！"
        return ("极限时间预警", msg)
    }

    static func computeMaxAchievableCountToday(
        slots: [ResolvedSlot],
        nowMillis: Int64 = DateUtils.millis()
    ) -> Int {
        slots.filter { slot in
            slot.completed || (!slot.impossibleToday && !slot.missedWindow && nowMillis < slot.latestDeadlineMillis)
        }.count
    }

    /// 将毫秒时间戳向上取整到整分（若存在秒/毫秒余数则进 1 分钟），确保到达 HH:mm:00 时严格满足 >= 间隔要求
    static func ceilingToWholeMinuteMillis(_ rawMillis: Int64) -> Int64 {
        if rawMillis <= 0 { return 0 }
        return ((rawMillis + 59_999) / 60_000) * 60_000
    }

    static func getBaseSlots(
        config: CheckInRuleConfig,
        configuredPeriods: [TimePeriodSettings.PeriodConfig]
    ) -> [BaseSlotSpec] {
        let clean = config.sanitized()
        switch clean.resolvedMode() {
        case .fixed, .periodInterval:
            let list = (configuredPeriods.isEmpty ? TimePeriodSettings.DEFAULT_PERIODS : configuredPeriods)
                .sorted {
                    if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
                    return $0.startMinute < $1.startMinute
                }
            return list.map { p in
                BaseSlotSpec(
                    stableId: p.stableId,
                    index: p.index,
                    name: p.name,
                    baseStartHour: p.startHour,
                    baseStartMinute: p.startMinute,
                    baseEndHour: p.endHour,
                    baseEndMinute: p.endMinute
                )
            }

        case .flexibleQuota:
            let count = clean.dailyTargetCount
            let startTotal = clean.dayStartHour * 60 + clean.dayStartMinute
            let endTotal = clean.dayEndHour * 60 + clean.dayEndMinute
            let span = max(endTotal - startTotal, count * 30)
            let minGap = clean.effectiveMinIntervalMinutes()
            return (0..<count).map { idx in
                let baseStartMin: Int
                if minGap > 0 {
                    baseStartMin = min(startTotal + idx * minGap, endTotal - 15)
                } else {
                    let step = span / count
                    baseStartMin = min(startTotal + idx * step, endTotal - 15)
                }
                let remainingAfter = count - 1 - idx
                let rawEndMin: Int
                if minGap > 0 {
                    rawEndMin = max(endTotal - remainingAfter * minGap, baseStartMin + 15)
                } else {
                    rawEndMin = endTotal
                }
                let latestFeasibleEndMin = min(rawEndMin, 23 * 60 + 58)
                return BaseSlotSpec(
                    stableId: "flex_slot_\(idx)",
                    index: idx,
                    name: "第 \(idx + 1) 次打卡",
                    baseStartHour: baseStartMin / 60,
                    baseStartMinute: baseStartMin % 60,
                    baseEndHour: latestFeasibleEndMin / 60,
                    baseEndMinute: latestFeasibleEndMin % 60
                )
            }
        }
    }

    /// 解析今日所有时段的动态生效时间窗、精确解锁时刻与防误打状态
    static func resolveTodaySlots(
        config: CheckInRuleConfig,
        configuredPeriods: [TimePeriodSettings.PeriodConfig],
        completedSignTimesByStableId: [String: Int64],
        day: Date = Date(),
        nowMillis: Int64 = DateUtils.millis(),
        calendar: Calendar = DateUtils.calendar
    ) -> [ResolvedSlot] {
        let clean = config.sanitized()
        let mode = clean.resolvedMode()
        let baseSlots = getBaseSlots(config: clean, configuredPeriods: configuredPeriods)
        guard !baseSlots.isEmpty else { return [] }

        if mode == .fixed {
            return baseSlots.map { spec in
                let rawTs = completedSignTimesByStableId[spec.stableId] ?? 0
                let signTs: Int64? = rawTs > 0 ? rawTs : nil
                let startMillis = combineMillis(day: day, hour: spec.baseStartHour, minute: spec.baseStartMinute, calendar: calendar)
                let endMillis = computeRawWindowEndMillis(day: day, endHour: spec.baseEndHour, endMinute: spec.baseEndMinute, mode: mode, calendar: calendar)
                return ResolvedSlot(
                    stableId: spec.stableId,
                    index: spec.index,
                    name: spec.name,
                    baseStartHour: spec.baseStartHour,
                    baseStartMinute: spec.baseStartMinute,
                    baseEndHour: spec.baseEndHour,
                    baseEndMinute: spec.baseEndMinute,
                    effectiveStartHour: spec.baseStartHour,
                    effectiveStartMinute: spec.baseStartMinute,
                    effectiveEndHour: spec.baseEndHour,
                    effectiveEndMinute: spec.baseEndMinute,
                    exactStartTriggerMillis: startMillis,
                    latestDeadlineMillis: endMillis,
                    fullTargetSurvivalMillis: endMillis,
                    survivalDeadlineMillis: endMillis,
                    earliestAllowedSignMillis: nil,
                    previousSignMillis: nil,
                    completed: signTs != nil,
                    signTimeMillis: signTs,
                    impossibleToday: false,
                    missedWindow: signTs == nil && nowMillis >= endMillis,
                    waitingPreviousSlotName: nil
                )
            }
        }

        let minGapMs = Int64(clean.effectiveMinIntervalMinutes()) * 60_000
        let maxGapMs = Int64(clean.effectiveMaxIntervalMinutes()) * 60_000
        let leadMs = Int64(clean.leadRemindMinutes) * 60_000
        let fullSurvivals = computeFullTargetSurvivalDeadlines(
            config: clean,
            configuredPeriods: configuredPeriods,
            day: day,
            calendar: calendar
        ).map(\.deadlineMillis)

        if mode == .periodInterval {
            var results: [ResolvedSlot] = []
            var lastActualSignMillis: Int64? = nil

            for (pos, spec) in baseSlots.enumerated() {
                let rawTs = completedSignTimesByStableId[spec.stableId] ?? 0
                let signTs: Int64? = rawTs > 0 ? rawTs : nil
                let completed = (signTs != nil)
                let baseStartMillis = combineMillis(day: day, hour: spec.baseStartHour, minute: spec.baseStartMinute, calendar: calendar)
                let rawEndMillis = computeRawWindowEndMillis(day: day, endHour: spec.baseEndHour, endMinute: spec.baseEndMinute, mode: mode, calendar: calendar)

                let activeUncompletedPrev = results.first { prev in
                    !prev.completed && !prev.impossibleToday && !prev.missedWindow && nowMillis < prev.latestDeadlineMillis
                }

                let prevSignForThis = lastActualSignMillis
                let earliestAllowedMillis: Int64? = {
                    if minGapMs > 0, let prev = prevSignForThis {
                        return ceilingToWholeMinuteMillis(prev + minGapMs)
                    }
                    return nil
                }()

                let deadlineMillis: Int64 = {
                    if maxGapMs > 0, let prev = prevSignForThis {
                        return min(rawEndMillis, prev + maxGapMs)
                    }
                    return rawEndMillis
                }()

                let impossible = !completed && (earliestAllowedMillis != nil) && (earliestAllowedMillis! >= deadlineMillis)
                let missed = !completed && !impossible && nowMillis >= deadlineMillis

                let triggerMillis: Int64 = {
                    if !impossible {
                        let rawTrigger = earliestAllowedMillis != nil ? max(baseStartMillis, earliestAllowedMillis!) : baseStartMillis
                        return min(rawTrigger, deadlineMillis)
                    }
                    return deadlineMillis
                }()

                let fullSurv = pos < fullSurvivals.count ? fullSurvivals[pos] : rawEndMillis
                let survivalMillis: Int64 = {
                    if !impossible && nowMillis < fullSurv && triggerMillis < fullSurv {
                        return min(deadlineMillis, fullSurv)
                    }
                    return deadlineMillis
                }()

                let effStart = hourMinute(fromMillis: triggerMillis, calendar: calendar)
                let effEnd = hourMinute(fromMillis: deadlineMillis, calendar: calendar)
                let waitingPrevName = (!completed && activeUncompletedPrev != nil) ? activeUncompletedPrev?.name : nil

                results.append(
                    ResolvedSlot(
                        stableId: spec.stableId,
                        index: spec.index,
                        name: spec.name,
                        baseStartHour: spec.baseStartHour,
                        baseStartMinute: spec.baseStartMinute,
                        baseEndHour: spec.baseEndHour,
                        baseEndMinute: spec.baseEndMinute,
                        effectiveStartHour: effStart.hour,
                        effectiveStartMinute: effStart.minute,
                        effectiveEndHour: effEnd.hour,
                        effectiveEndMinute: effEnd.minute,
                        exactStartTriggerMillis: triggerMillis,
                        latestDeadlineMillis: deadlineMillis,
                        fullTargetSurvivalMillis: fullSurv,
                        survivalDeadlineMillis: survivalMillis,
                        earliestAllowedSignMillis: earliestAllowedMillis,
                        previousSignMillis: prevSignForThis,
                        completed: completed,
                        signTimeMillis: signTs,
                        impossibleToday: impossible,
                        missedWindow: missed,
                        waitingPreviousSlotName: waitingPrevName
                    )
                )

                if let signTs {
                    lastActualSignMillis = max(lastActualSignMillis ?? 0, signTs)
                }
            }
            return results
        }

        // CheckInRuleMode.flexibleQuota
        let dayStartMillis = combineMillis(day: day, hour: clean.dayStartHour, minute: clean.dayStartMinute, calendar: calendar)
        let dayHardEndMillis = computeRawWindowEndMillis(day: day, endHour: clean.dayEndHour, endMinute: clean.dayEndMinute, mode: mode, calendar: calendar)

        struct FlexDraft {
            let spec: BaseSlotSpec
            let signTs: Int64?
            let completed: Bool
            let prevSignForThis: Int64?
            let earliestAllowedMillis: Int64?
            let impossible: Bool
        }

        var drafts: [FlexDraft] = []
        var lastActualSignMillis: Int64? = nil
        var predictedChainMillis: Int64? = nil

        for spec in baseSlots {
            let rawTs = completedSignTimesByStableId[spec.stableId] ?? 0
            let signTs: Int64? = rawTs > 0 ? rawTs : nil
            let completed = (signTs != nil)
            let prevSignForThis = lastActualSignMillis
            let earliestAllowedMillis: Int64? = {
                if minGapMs > 0, let prev = prevSignForThis {
                    return ceilingToWholeMinuteMillis(prev + minGapMs)
                }
                return nil
            }()

            let earliestPossible: Int64
            if let signTs {
                earliestPossible = signTs
            } else {
                let fromPred: Int64 = {
                    if let pred = predictedChainMillis, minGapMs > 0 {
                        return ceilingToWholeMinuteMillis(pred + minGapMs)
                    }
                    return 0
                }()
                earliestPossible = max(max(dayStartMillis, nowMillis), max(earliestAllowedMillis ?? 0, fromPred))
            }

            let impossible = !completed && earliestPossible >= dayHardEndMillis
            drafts.append(
                FlexDraft(
                    spec: spec,
                    signTs: signTs,
                    completed: completed,
                    prevSignForThis: prevSignForThis,
                    earliestAllowedMillis: earliestAllowedMillis,
                    impossible: impossible
                )
            )

            if let signTs {
                let updatedActual = max(lastActualSignMillis ?? 0, signTs)
                lastActualSignMillis = updatedActual
                predictedChainMillis = updatedActual
            } else {
                predictedChainMillis = earliestPossible
            }
        }

        let lastAchievableIdx = drafts.lastIndex(where: { $0.completed || !$0.impossible }) ?? -1
        var results: [ResolvedSlot] = []

        for (pos, draft) in drafts.enumerated() {
            let spec = draft.spec
            let specStartMillis = combineMillis(day: day, hour: spec.baseStartHour, minute: spec.baseStartMinute, calendar: calendar)
            let activeUncompletedPrev = results.first { prev in
                !prev.completed && !prev.impossibleToday && !prev.missedWindow
            }
            let missed = !draft.completed && !draft.impossible && nowMillis >= dayHardEndMillis
            let remainingAchievableAfter = lastAchievableIdx >= pos ? Int64(lastAchievableIdx - pos) : 0
            let rawDynamicSurv = dayHardEndMillis - remainingAchievableAfter * minGapMs
            let dynamicSurv = min(max(rawDynamicSurv, dayStartMillis + 15 * 60_000), dayHardEndMillis)

            let survivalMillis: Int64 = {
                if maxGapMs > 0, let prev = draft.prevSignForThis {
                    return min(dynamicSurv, prev + maxGapMs)
                }
                return dynamicSurv
            }()

            let deadlineMillis: Int64 = {
                if maxGapMs > 0, let prev = draft.prevSignForThis, nowMillis < prev + maxGapMs {
                    return min(dayHardEndMillis, prev + maxGapMs)
                }
                return dayHardEndMillis
            }()

            let rawTrigger: Int64 = {
                if draft.impossible {
                    return dayHardEndMillis
                }
                if pos == 0 {
                    return dayStartMillis
                }
                if let prev = draft.prevSignForThis {
                    if maxGapMs > 0 {
                        let remindBeforeMax = prev + maxGapMs - leadMs
                        return max(draft.earliestAllowedMillis ?? dayStartMillis, remindBeforeMax)
                    }
                    return draft.earliestAllowedMillis ?? dayStartMillis
                }
                return specStartMillis
            }()
            let triggerMillis = min(rawTrigger, dayHardEndMillis)

            let effStart = hourMinute(fromMillis: triggerMillis, calendar: calendar)
            let effEnd = hourMinute(fromMillis: survivalMillis, calendar: calendar)
            let waitingPrevName = (!draft.completed && activeUncompletedPrev != nil) ? activeUncompletedPrev?.name : nil
            let fullSurv = pos < fullSurvivals.count ? fullSurvivals[pos] : dayHardEndMillis

            results.append(
                ResolvedSlot(
                    stableId: spec.stableId,
                    index: spec.index,
                    name: spec.name,
                    baseStartHour: spec.baseStartHour,
                    baseStartMinute: spec.baseStartMinute,
                    baseEndHour: spec.baseEndHour,
                    baseEndMinute: spec.baseEndMinute,
                    effectiveStartHour: effStart.hour,
                    effectiveStartMinute: effStart.minute,
                    effectiveEndHour: effEnd.hour,
                    effectiveEndMinute: effEnd.minute,
                    exactStartTriggerMillis: triggerMillis,
                    latestDeadlineMillis: deadlineMillis,
                    fullTargetSurvivalMillis: fullSurv,
                    survivalDeadlineMillis: survivalMillis,
                    earliestAllowedSignMillis: draft.earliestAllowedMillis,
                    previousSignMillis: draft.prevSignForThis,
                    completed: draft.completed,
                    signTimeMillis: draft.signTs,
                    impossibleToday: draft.impossible,
                    missedWindow: missed,
                    waitingPreviousSlotName: waitingPrevName
                )
            )
        }

        return results
    }

    /// 判断当前时刻用户点击某个槽位时是否允许进入确认流程，或返回精确拦截原因
    static func evaluateSignEligibility(
        slot: ResolvedSlot,
        config: CheckInRuleConfig,
        nowMillis: Int64 = DateUtils.millis(),
        calendar: Calendar = DateUtils.calendar
    ) -> SignEligibility {
        let clean = config.sanitized()
        let mode = clean.resolvedMode()
        let nowDate = Date(timeIntervalSince1970: TimeInterval(nowMillis) / 1000.0)

        if mode == .fixed {
            let endMillis = computeRawWindowEndMillis(
                day: nowDate,
                endHour: slot.baseEndHour,
                endMinute: slot.baseEndMinute,
                mode: .fixed,
                calendar: calendar
            )
            return nowMillis > endMillis
                ? .pastWindow(periodName: slot.name, rangeText: slot.baseTimeRange())
                : .allowed
        }

        if let waitingPrev = slot.waitingPreviousSlotName {
            return .waitingPreviousSlot(previousSlotName: waitingPrev)
        }

        if slot.impossibleToday {
            if let prevSign = slot.previousSignMillis {
                return .impossibleToday(
                    previousSignMillis: prevSign,
                    requiredMinutes: clean.effectiveMinIntervalMinutes()
                )
            } else {
                return .pastWindow(periodName: slot.name, rangeText: slot.effectiveTimeRange())
            }
        }

        if let unlockAt = slot.earliestAllowedSignMillis,
           let prevSign = slot.previousSignMillis,
           nowMillis < unlockAt {
            return .cooldownLocked(
                unlockAtMillis: unlockAt,
                previousSignMillis: prevSign,
                requiredMinutes: clean.effectiveMinIntervalMinutes()
            )
        }

        if mode == .periodInterval {
            if slot.index > 0 && clean.effectiveMinIntervalMinutes() > 0 {
                let baseStartMillis = combineMillis(
                    day: nowDate,
                    hour: slot.baseStartHour,
                    minute: slot.baseStartMinute,
                    calendar: calendar
                )
                if nowMillis < baseStartMillis {
                    return .waitingPeriodStart(
                        periodName: slot.name,
                        startText: String(format: "%02d:%02d", slot.baseStartHour, slot.baseStartMinute)
                    )
                }
            }
            if nowMillis >= slot.latestDeadlineMillis {
                return .pastWindow(periodName: slot.name, rangeText: slot.effectiveTimeRange())
            }
        } else if mode == .flexibleQuota {
            if nowMillis >= slot.latestDeadlineMillis {
                return .pastWindow(periodName: slot.name, rangeText: slot.effectiveTimeRange())
            }
        }

        return .allowed
    }

    /// 校验补记/校准的实际打卡时间戳是否合法
    /// - Returns: 错误文案；合法则返回 `nil`
    static func validateCustomSignTime(
        targetSlotIndex: Int,
        candidateMillis: Int64,
        config: CheckInRuleConfig,
        configuredPeriods: [TimePeriodSettings.PeriodConfig],
        existingSignTimesByStableId: [String: Int64],
        day: Date = Date(),
        nowMillis: Int64 = DateUtils.millis(),
        calendar: Calendar = DateUtils.calendar
    ) -> String? {
        let clean = config.sanitized()
        let startOfDay = combineMillis(day: day, hour: 0, minute: 0, second: 0, extraMillis: 0, calendar: calendar)
        let endOfDay = combineMillis(day: day, hour: 23, minute: 59, second: 59, extraMillis: 999, calendar: calendar)
        if candidateMillis < startOfDay || candidateMillis > endOfDay {
            return "打卡时间必须在今天（00:00-23:59）范围内"
        }
        if candidateMillis > nowMillis + 60_000 {
            return "实际打卡时间不能晚于当前时间（\(formatMillisHm(nowMillis, calendar: calendar))）"
        }

        let baseSlots = getBaseSlots(config: clean, configuredPeriods: configuredPeriods)
        guard let targetSpec = baseSlots.first(where: { $0.index == targetSlotIndex }) else {
            return "无效的打卡序号"
        }
        let minGapMinutes = clean.effectiveMinIntervalMinutes()
        let minGapMs = Int64(minGapMinutes) * 60_000

        if clean.resolvedMode() == .periodInterval {
            if targetSlotIndex > 0 && minGapMinutes > 0 {
                let baseStartMs = combineMillis(
                    day: day,
                    hour: targetSpec.baseStartHour,
                    minute: targetSpec.baseStartMinute,
                    calendar: calendar
                )
                if candidateMillis < baseStartMs {
                    let startStr = String(format: "%02d:%02d", targetSpec.baseStartHour, targetSpec.baseStartMinute)
                    return "「\(targetSpec.name)」打卡时间不能早于时段起点 \(startStr)"
                }
            }
            let rawEndMs = computeRawWindowEndMillis(
                day: day,
                endHour: targetSpec.baseEndHour,
                endMinute: targetSpec.baseEndMinute,
                mode: clean.resolvedMode(),
                calendar: calendar
            )
            if candidateMillis >= rawEndMs {
                return "「\(targetSpec.name)」打卡时间不能超过最晚极限 \(formatSurvivalDeadlineHm(rawEndMs, calendar: calendar))"
            }
        }

        if minGapMs > 0 {
            let prevLatest = baseSlots
                .filter { $0.index < targetSlotIndex }
                .compactMap { slot -> Int64? in
                    guard let ts = existingSignTimesByStableId[slot.stableId], ts > 0 else { return nil }
                    return ts
                }
                .max()

            if let prevLatest {
                let earliest = ceilingToWholeMinuteMillis(prevLatest + minGapMs)
                if candidateMillis < earliest {
                    return "距上一次打卡（\(formatMillisHm(prevLatest, calendar: calendar))）未满\(formatDurationShort(minGapMinutes))，最早有效时间为 \(formatMillisHm(earliest, calendar: calendar))"
                }
            }

            let nextEarliest = baseSlots
                .filter { $0.index > targetSlotIndex }
                .compactMap { slot -> Int64? in
                    guard let ts = existingSignTimesByStableId[slot.stableId], ts > 0 else { return nil }
                    return ts
                }
                .min()

            if let nextEarliest {
                let requiredNext = ceilingToWholeMinuteMillis(candidateMillis + minGapMs)
                if nextEarliest < requiredNext {
                    return "修改后会导致与下一次已记录打卡（\(formatMillisHm(nextEarliest, calendar: calendar))）间隔不足\(formatDurationShort(minGapMinutes))"
                }
            }
        }

        return nil
    }
}
