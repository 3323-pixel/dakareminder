import Foundation

/// 下次提醒倒计时文本计算（1:1 复刻 Android ReminderCountdown，兼容固定时段与动态间隔/极限时间）
enum ReminderCountdown {
    static func calculateNextReminderText(
        currentDate: Date,
        allCount: Int,
        signCount: Int,
        records: [ManualSignManager.PeriodRecord],
        checkIntervalMinutes: Int
    ) -> String {
        if signCount >= allCount && allCount > 0 {
            return "已完成"
        }

        let nowMillis = DateUtils.millis(currentDate)
        let uncompleted = records.filter { rec in
            !rec.completed &&
            !rec.impossibleToday &&
            !rec.missedWindow &&
            ((rec.latestDeadlineMillis ?? 0) <= 0 || nowMillis < (rec.latestDeadlineMillis ?? 0))
        }

        if uncompleted.isEmpty {
            return "今日可打时段已结束"
        }

        if let activeRecord = findActiveRecord(nowMillis: nowMillis, records: uncompleted) {
            if let survivalMs = activeRecord.survivalDeadlineMillis,
               survivalMs > nowMillis,
               (survivalMs - nowMillis) <= 30 * 60_000 {
                let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survivalMs)
                let remainSec = max(0, Int((survivalMs - nowMillis) / 1000))
                return formatCountdown(totalSeconds: remainSec, suffix: "后到极限\(limHm)", nearText: "即将到极限\(limHm)")
            }
            let totalSeconds = max(1, checkIntervalMinutes) * 60
            return formatCountdown(totalSeconds: totalSeconds, suffix: "后检查", nearText: "即将检查")
        }

        let nextRecord = findNextRecordByTime(currentDate: currentDate, nowMillis: nowMillis, records: uncompleted)
        if let nextRecord, let earliestMs = nextRecord.earliestAllowedSignMillis, nowMillis < earliestMs {
            let remainSec = max(0, Int((earliestMs - nowMillis) / 1000))
            return formatCountdown(totalSeconds: remainSec, suffix: "后满间隔可打", nearText: "即将满间隔")
        }

        if let nextRecord {
            let targetMs: Int64
            if nextRecord.exactStartTriggerMillis > nowMillis {
                targetMs = nextRecord.exactStartTriggerMillis
            } else {
                var target = DateUtils.combine(
                    date: currentDate,
                    hour: nextRecord.baseStartHour,
                    minute: nextRecord.baseStartMinute,
                    second: 0
                )
                if target <= currentDate {
                    target = DateUtils.calendar.date(byAdding: .day, value: 1, to: target) ?? target.addingTimeInterval(86400)
                }
                targetMs = DateUtils.millis(target)
            }
            let totalSeconds = max(0, Int((targetMs - nowMillis) / 1000))
            let minutes = totalSeconds / 60
            let secs = totalSeconds % 60
            return minutes > 0 ? "\(minutes)分\(secs)秒后开始" : "\(secs)秒后开始"
        }

        return "已完成"
    }

    /// 兼容传统固定时段入参重载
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

    private static func findActiveRecord(
        nowMillis: Int64,
        records: [ManualSignManager.PeriodRecord]
    ) -> ManualSignManager.PeriodRecord? {
        records.first { rec in
            if rec.waitingPreviousName != nil { return false }
            if let earliest = rec.earliestAllowedSignMillis, nowMillis < earliest { return false }
            if rec.exactStartTriggerMillis > 0, let deadline = rec.latestDeadlineMillis, deadline > 0 {
                return nowMillis >= rec.exactStartTriggerMillis && nowMillis < deadline
            }
            return false
        }
    }

    private static func findNextRecordByTime(
        currentDate: Date,
        nowMillis: Int64,
        records: [ManualSignManager.PeriodRecord]
    ) -> ManualSignManager.PeriodRecord? {
        let sorted = records.sorted {
            if $0.exactStartTriggerMillis != $1.exactStartTriggerMillis {
                return $0.exactStartTriggerMillis < $1.exactStartTriggerMillis
            }
            if $0.baseStartHour != $1.baseStartHour { return $0.baseStartHour < $1.baseStartHour }
            return $0.baseStartMinute < $1.baseStartMinute
        }
        if let upcoming = sorted.first(where: { $0.exactStartTriggerMillis > nowMillis }) {
            return upcoming
        }
        let hm = DateUtils.hourMinute(from: currentDate)
        let nowSec = hm.hour * 3600 + hm.minute * 60 + hm.second
        if let upcomingBase = sorted.first(where: { ($0.baseStartHour * 3600 + $0.baseStartMinute * 60) > nowSec }) {
            return upcomingBase
        }
        return sorted.first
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
