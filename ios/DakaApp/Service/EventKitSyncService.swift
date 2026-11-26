import EventKit
import Foundation

/// 系统「提醒事项」(Apple Reminders) 同步兜底服务（可选双保险，无需任何付费开发者权限）
/// 开启后自动在系统“提醒事项”中维护今日未打卡时段的高优先级闹钟事项（常驻锁屏且同步 Apple Watch），
/// 当用户回到本 App 完成验证码确认打卡后自动将该事项标记为已完成。
final class EventKitSyncService {
    static let shared = EventKitSyncService()

    private let store = EKEventStore()
    private let defaults = UserDefaults.standard
    private let syncedIdsKey = "eventkit_synced_reminder_ids_v1"

    private init() {}

    var isAuthorized: Bool {
        let status = EKEventStore.authorizationStatus(for: .reminder)
        if #available(iOS 17.0, *) {
            return status == .fullAccess || status == .writeOnly
        } else {
            return status == .authorized
        }
    }

    func requestAccess() async -> Bool {
        do {
            if #available(iOS 17.0, *) {
                return try await store.requestFullAccessToReminders()
            } else {
                return try await store.requestAccess(to: .reminder)
            }
        } catch {
            print("[EventKitSyncService] 请求提醒事项权限失败: \(error.localizedDescription)")
            return false
        }
    }

    func clearSyncedReminders() {
        guard isAuthorized else { return }
        let ids = defaults.stringArray(forKey: syncedIdsKey) ?? []
        guard !ids.isEmpty else { return }
        for id in ids {
            if let item = store.calendarItem(withIdentifier: id) as? EKReminder {
                try? store.remove(item, commit: false)
            }
        }
        try? store.commit()
        defaults.removeObject(forKey: syncedIdsKey)
    }

    func syncTodayPeriodsIfEnabled(
        periods: [TimePeriodSettings.PeriodConfig],
        completedStableIds: Set<String>,
        now: Date = Date()
    ) {
        guard SettingsRepository.shared.isRemindersEnabled,
              SettingsRepository.shared.systemRemindersSyncEnabled else {
            clearSyncedReminders()
            return
        }
        guard isAuthorized, let calendar = store.defaultCalendarForNewReminders() else { return }

        clearSyncedReminders()

        var newIds: [String] = []
        for period in periods {
            let isCompleted = completedStableIds.contains(period.stableId)
            if isCompleted { continue }

            let startToday = DateUtils.combine(date: now, hour: period.startHour, minute: period.startMinute, second: 0)
            let endToday = DateUtils.combine(date: now, hour: period.endHour, minute: period.endMinute, second: 0)
            guard endToday > now else { continue }

            let alarmDate = startToday > now ? startToday : now.addingTimeInterval(TimeInterval(SettingsRepository.shared.checkIntervalMinutes * 60))
            guard alarmDate < endToday else { continue }

            let ekReminder = EKReminder(eventStore: store)
            ekReminder.calendar = calendar
            ekReminder.title = "【打卡提醒】\(period.name)（\(period.getTimeRange())）"
            ekReminder.notes = "请先去官方平台完成打卡，再回到“打卡提醒”App 完成验证码确认。"
            ekReminder.priority = 1 // 最高优先级 (!)
            ekReminder.dueDateComponents = DateUtils.calendar.dateComponents(
                [.year, .month, .day, .hour, .minute],
                from: alarmDate
            )
            ekReminder.addAlarm(EKAlarm(absoluteDate: alarmDate))

            if (try? store.save(ekReminder, commit: false)) != nil {
                newIds.append(ekReminder.calendarItemIdentifier)
            }
        }
        try? store.commit()
        defaults.set(newIds, forKey: syncedIdsKey)
    }
}
