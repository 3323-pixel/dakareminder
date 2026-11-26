import Foundation

/// 时段内补提醒的时间计算（1:1 复刻 Android FollowUpTiming）
enum FollowUpTiming {
    static let INTERVAL_SLACK_MS: Int64 = 15_000

    static func isStillInInterval(
        nowMillis: Int64,
        lastRemindedAt: Int64,
        intervalMinutes: Int,
        slackMillis: Int64 = INTERVAL_SLACK_MS
    ) -> Bool {
        if lastRemindedAt <= 0 { return false }
        let intervalMillis = Int64(intervalMinutes) * 60 * 1000
        let threshold = max(intervalMillis - slackMillis, 0)
        return (nowMillis - lastRemindedAt) < threshold
    }

    static func nextTriggerMillis(
        nowMillis: Int64,
        intervalMinutes: Int,
        lastRemindedAt: Int64 = 0
    ) -> Int64 {
        let intervalMillis = Int64(intervalMinutes) * 60 * 1000
        if lastRemindedAt > 0 {
            let fromLast = lastRemindedAt + intervalMillis
            if fromLast > nowMillis { return fromLast }
        }
        return nowMillis + intervalMillis
    }

    static func restoreTriggerMillis(
        nowMillis: Int64,
        savedTriggerMillis: Int64,
        periodEndMillis: Int64
    ) -> Int64 {
        if savedTriggerMillis <= nowMillis { return -1 }
        if savedTriggerMillis > periodEndMillis { return -1 }
        return savedTriggerMillis
    }

    static func missedFollowUpRetryMillis(
        nowMillis: Int64,
        savedTriggerMillis: Int64,
        periodEndMillis: Int64
    ) -> Int64 {
        if savedTriggerMillis <= 0 { return -1 }
        if savedTriggerMillis >= nowMillis { return -1 }
        if nowMillis >= periodEndMillis { return -1 }
        return nowMillis + 5_000
    }
}
