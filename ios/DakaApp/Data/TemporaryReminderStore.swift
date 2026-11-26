import Foundation

/// 临时日程模型与存储（1:1 复刻 TemporaryReminder & TemporaryReminderStore）
struct TemporaryReminder: Codable, Identifiable, Equatable {
    static let REPEAT_ONCE = "ONCE"
    static let REPEAT_WEEKLY = "WEEKLY"
    static let STATE_SCHEDULED = "SCHEDULED"
    static let STATE_ALERTING = "ALERTING"
    static let STATE_SNOOZED = "SNOOZED"
    static let STATE_COMPLETED = "COMPLETED"
    static let STATE_MISSED = "MISSED"

    let id: String
    var title: String
    var content: String = ""
    var location: String = ""
    var dateTime: String
    var advanceMinutes: Int
    var repeatType: String = REPEAT_ONCE
    var weeklyDays: [Int] = []
    var snoozeUntil: String = ""
    var lastTriggeredAt: String = ""
    var state: String = STATE_SCHEDULED

    func eventDate() -> Date {
        DateUtils.parseLocalDateTime(dateTime) ?? Date()
    }

    func isWeekly() -> Bool { repeatType == Self.REPEAT_WEEKLY }
    func isAlerting() -> Bool { state == Self.STATE_ALERTING }
    func isSnoozed() -> Bool { state == Self.STATE_SNOOZED }

    func getDisplayRepeatText() -> String {
        if !isWeekly() {
            return "单次"
        } else {
            let labels = weeklyDays.sorted().map { Self.dayLabel($0) }.joined(separator: "/")
            return "每周\(labels)"
        }
    }

    func getTriggerDate() -> Date {
        if !snoozeUntil.trimmingCharacters(in: .whitespaces).isEmpty,
           let snoozed = DateUtils.parseLocalDateTime(snoozeUntil) {
            return snoozed
        }
        return eventDate().addingTimeInterval(TimeInterval(-advanceMinutes * 60))
    }

    func nextOccurrenceFrom(now: Date = Date()) -> Date {
        let baseEvent = eventDate()
        if !isWeekly() { return baseEvent }
        let hm = DateUtils.hourMinute(from: baseEvent)
        let candidates = weeklyDays.isEmpty ? [DateUtils.isoWeekday(from: baseEvent)] : weeklyDays

        for offset in 0...7 {
            guard let candidateDay = DateUtils.calendar.date(byAdding: .day, value: offset, to: now) else { continue }
            let isoDay = DateUtils.isoWeekday(from: candidateDay)
            if candidates.contains(isoDay) {
                let candidate = DateUtils.combine(date: candidateDay, hour: hm.hour, minute: hm.minute, second: 0)
                let trigger = candidate.addingTimeInterval(TimeInterval(-advanceMinutes * 60))
                if trigger >= now {
                    return candidate
                }
            }
        }
        let fallbackDay = DateUtils.calendar.date(byAdding: .day, value: 7, to: now) ?? now
        return DateUtils.combine(date: fallbackDay, hour: hm.hour, minute: hm.minute, second: 0)
    }

    func advanceToNextWeekly(now: Date = Date()) -> TemporaryReminder {
        if !isWeekly() { return self }
        let next = nextOccurrenceFrom(now: now.addingTimeInterval(60))
        var copy = self
        copy.dateTime = DateUtils.formatLocalDateTime(next)
        return copy
    }

    static func dayLabel(_ value: Int) -> String {
        switch value {
        case 1: return "一"
        case 2: return "二"
        case 3: return "三"
        case 4: return "四"
        case 5: return "五"
        case 6: return "六"
        case 7: return "日"
        default: return "\(value)"
        }
    }
}

final class TemporaryReminderStore {
    static let shared = TemporaryReminderStore()

    private let defaults: UserDefaults
    private let listKey = "temp_reminder_list_v1"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func getAll(now: Date = Date()) -> [TemporaryReminder] {
        guard let data = defaults.data(forKey: listKey),
              let decoded = try? JSONDecoder().decode([TemporaryReminder].self, from: data) else {
            return []
        }
        let normalized = normalizeAndSort(decoded, now: now)
        if normalized != decoded {
            saveList(normalized)
        }
        return normalized
    }

    @discardableResult
    func addReminder(
        title: String,
        content: String = "",
        location: String = "",
        dateTime: Date,
        advanceMinutes: Int,
        repeatType: String = TemporaryReminder.REPEAT_ONCE,
        weeklyDays: [Int] = [],
        now: Date = Date()
    ) -> TemporaryReminder {
        var list = getAll(now: now)
        let raw = TemporaryReminder(
            id: UUID().uuidString.lowercased(),
            title: title,
            content: content,
            location: location,
            dateTime: DateUtils.formatLocalDateTime(dateTime),
            advanceMinutes: advanceMinutes,
            repeatType: repeatType,
            weeklyDays: Array(Set(weeklyDays)).sorted()
        )
        let reminder = Self.normalizeReminder(raw, now: now)
        list.append(reminder)
        saveList(list)
        let repeatText = reminder.isWeekly() ? reminder.getDisplayRepeatText() : "单次"
        let formattedEvent = DateUtils.dateTimeMinuteFormatter.string(from: reminder.eventDate())
        DiagnosticsStore.shared.recordTempReminderSchedule(
            "\(reminder.title) @ \(formattedEvent) · \(repeatText) · 提前\(reminder.advanceMinutes)分钟"
        )
        return reminder
    }

    func updateReminder(_ updated: TemporaryReminder, now: Date = Date()) {
        var list = getAll(now: now)
        let current = list.first(where: { $0.id == updated.id })
        var merged = updated
        merged.snoozeUntil = current?.snoozeUntil ?? updated.snoozeUntil
        merged.lastTriggeredAt = current?.lastTriggeredAt ?? updated.lastTriggeredAt
        merged.state = current?.state ?? updated.state
        let normalized = Self.normalizeReminder(merged, now: now)
        list = list.map { $0.id == updated.id ? normalized : $0 }
        saveList(list)
    }

    func deleteReminder(id: String, now: Date = Date()) {
        let list = getAll(now: now).filter { $0.id != id }
        saveList(list)
    }

    func completeReminder(id: String, now: Date = Date()) {
        var list = getAll(now: now)
        guard let index = list.firstIndex(where: { $0.id == id }) else { return }
        let reminder = list[index]
        if reminder.isWeekly() {
            var advanced = reminder
            advanced.snoozeUntil = ""
            advanced.lastTriggeredAt = ""
            advanced.state = TemporaryReminder.STATE_SCHEDULED
            advanced = advanced.advanceToNextWeekly(now: now)
            list[index] = advanced
            saveList(list)
            ReminderStateRepository.shared.markScheduleCompleted(reminderId: id)
            DiagnosticsStore.shared.recordTempReminderFire("已完成本次: \(reminder.title)")
        } else {
            list.remove(at: index)
            saveList(list)
            ReminderStateRepository.shared.markScheduleCompleted(reminderId: id)
            DiagnosticsStore.shared.recordTempReminderFire("已完成并移除: \(reminder.title)")
        }
    }

    func snoozeReminder(id: String, minutes: Int = 10, now: Date = Date()) {
        var list = getAll(now: now)
        guard let index = list.firstIndex(where: { $0.id == id }) else { return }
        let snoozeDate = DateUtils.startOfMinute(now.addingTimeInterval(TimeInterval(minutes * 60)))
        var reminder = list[index]
        reminder.snoozeUntil = DateUtils.formatLocalDateTime(snoozeDate)
        reminder.lastTriggeredAt = ""
        reminder.state = TemporaryReminder.STATE_SNOOZED
        list[index] = reminder
        saveList(list)
        ReminderStateRepository.shared.markScheduleSnoozed(
            reminderId: id,
            snoozeUntilMillis: DateUtils.millis(snoozeDate)
        )
        DiagnosticsStore.shared.recordTempReminderSchedule(
            "稍后提醒: \(reminder.title) -> \(DateUtils.dateTimeMinuteFormatter.string(from: reminder.getTriggerDate()))"
        )
    }

    func onReminderTriggered(id: String, now: Date = Date()) {
        var list = getAll(now: now)
        guard let index = list.firstIndex(where: { $0.id == id }) else { return }
        var reminder = list[index]
        reminder.lastTriggeredAt = DateUtils.formatLocalDateTime(now)
        reminder.snoozeUntil = ""
        reminder.state = TemporaryReminder.STATE_ALERTING
        list[index] = reminder
        saveList(list)
        DiagnosticsStore.shared.recordTempReminderFire("待处理: \(reminder.title)")
    }

    private func saveList(_ list: [TemporaryReminder]) {
        if let data = try? JSONEncoder().encode(list) {
            defaults.set(data, forKey: listKey)
        }
    }

    private func normalizeAndSort(_ list: [TemporaryReminder], now: Date) -> [TemporaryReminder] {
        list.map { Self.normalizeReminder($0, now: now) }
            .sorted { $0.getTriggerDate() < $1.getTriggerDate() }
    }

    static func normalizeReminder(_ reminder: TemporaryReminder, now: Date = Date()) -> TemporaryReminder {
        var base: TemporaryReminder
        if reminder.isWeekly() {
            let normalizedDays = Array(Set(reminder.weeklyDays)).sorted()
            var weekly = reminder
            weekly.weeklyDays = normalizedDays
            if weekly.isSnoozed() {
                base = weekly
            } else if weekly.isAlerting() {
                if let lastTriggered = DateUtils.parseLocalDateTime(weekly.lastTriggeredAt),
                   lastTriggered.addingTimeInterval(5 * 60) < now {
                    weekly.dateTime = DateUtils.formatLocalDateTime(weekly.nextOccurrenceFrom(now: now))
                    weekly.lastTriggeredAt = ""
                    weekly.state = TemporaryReminder.STATE_SCHEDULED
                }
                base = weekly
            } else {
                weekly.dateTime = DateUtils.formatLocalDateTime(weekly.nextOccurrenceFrom(now: now))
                weekly.state = TemporaryReminder.STATE_SCHEDULED
                base = weekly
            }
        } else {
            var once = reminder
            if once.state == TemporaryReminder.STATE_ALERTING,
               let lastTriggered = DateUtils.parseLocalDateTime(once.lastTriggeredAt),
               lastTriggered.addingTimeInterval(5 * 60) < now {
                once.state = TemporaryReminder.STATE_MISSED
            }
            base = once
        }

        if !base.isWeekly() &&
            base.state == TemporaryReminder.STATE_SCHEDULED &&
            base.getTriggerDate() < now {
            base.state = TemporaryReminder.STATE_MISSED
        }
        return base
    }
}
