import Foundation

/// 下次提醒倒计时文本计算（1:1 复刻 Android ReminderCountdown）
enum ReminderCountdown {
    static func calculateNextReminderText(
        currentDate: Date,
        allCount: Int,
        signCount: Int,
        completedIndices: Set<Int>,
        periods: [TimePeriodSettings.PeriodConfig],
        checkIntervalMinutes: Int
    ) -> String {
        if signCount >= allCount && allCount > 0 {
            return "已完成"
        }

        let hm = DateUtils.hourMinute(from: currentDate)
        let currentMinutes = hm.hour * 60 + hm.minute

        let activePeriod = periods.first { p in
            currentMinutes >= p.startTotalMinutes && currentMinutes <= p.endTotalMinutes
        }

        if let currentPeriod = activePeriod {
            if !completedIndices.contains(currentPeriod.index) {
                let totalSeconds = checkIntervalMinutes * 60
                return formatCountdown(totalSeconds: totalSeconds, suffix: "后检查", nearText: "即将检查")
            } else {
                let nextPeriod = findNextPeriodByTime(currentDate: currentDate, allPeriods: periods)
                return formatStartCountdown(now: currentDate, nextPeriod: nextPeriod)
            }
        } else {
            let nextPeriod = findNextPeriodByTime(currentDate: currentDate, allPeriods: periods)
            return formatStartCountdown(now: currentDate, nextPeriod: nextPeriod)
        }
    }

    private static func formatCountdown(totalSeconds: Int, suffix: String, nearText: String) -> String {
        if totalSeconds <= 0 { return nearText }
        let minutes = totalSeconds / 60
        let seconds = totalSeconds % 60
        if totalSeconds < 60 {
            return nearText
        } else if minutes > 0 {
            return "\(minutes)分\(seconds)秒\(suffix)"
        } else {
            return "\(seconds)秒\(suffix)"
        }
    }

    private static func formatStartCountdown(
        now: Date,
        nextPeriod: TimePeriodSettings.PeriodConfig?
    ) -> String {
        guard let nextPeriod else { return "已完成" }
        var target = DateUtils.combine(date: now, hour: nextPeriod.startHour, minute: nextPeriod.startMinute, second: 0)
        if target <= now {
            target = DateUtils.calendar.date(byAdding: .day, value: 1, to: target) ?? target.addingTimeInterval(86400)
        }
        let totalSeconds = max(0, Int(target.timeIntervalSince(now)))
        let minutes = totalSeconds / 60
        let secs = totalSeconds % 60
        if minutes > 0 {
            return "\(minutes)分\(secs)秒后开始"
        } else {
            return "\(secs)秒后开始"
        }
    }

    private static func findNextPeriodByTime(
        currentDate: Date,
        allPeriods: [TimePeriodSettings.PeriodConfig]
    ) -> TimePeriodSettings.PeriodConfig? {
        let sorted = allPeriods.sorted {
            if $0.startHour != $1.startHour { return $0.startHour < $1.startHour }
            return $0.startMinute < $1.startMinute
        }
        let hm = DateUtils.hourMinute(from: currentDate)
        let nowSeconds = hm.hour * 3600 + hm.minute * 60 + hm.second
        for period in sorted {
            let startSeconds = period.startHour * 3600 + period.startMinute * 60
            if nowSeconds < startSeconds {
                return period
            }
        }
        return sorted.first
    }
}
