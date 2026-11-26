import Foundation

/// 强制提醒的会话策略（1:1 复刻 Android ForcedAlarmPolicy）
enum ForcedAlarmPolicy {
    static let MAX_RING_DURATION_MS: Int64 = 2 * 60 * 1000

    static func shouldShowOverlayFallback(
        isAlarmRunning: Bool,
        activityShownThisSession: Bool
    ) -> Bool {
        isAlarmRunning && !activityShownThisSession
    }

    static func activityShownThisSession(_ alarmActivityTime: String?) -> Bool {
        let value = (alarmActivityTime ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return !value.isEmpty && value != "无"
    }

    static func shouldStopAlarmOnActivityDestroy(
        isChangingConfigurations: Bool,
        alreadyStopped: Bool
    ) -> Bool {
        false
    }

    static func allowNotificationStopAction() -> Bool {
        true
    }
}
