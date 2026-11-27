import Foundation

enum AppConstants {
    static let CHECK_INTERVAL_MINUTES = 15
    static let APP_VERSION = "1.12"
    static let APP_BUILD = "13"
    static let BG_REFRESH_TASK_ID = "com.dakareminder.app.refresh"
    static let BG_GUARDIAN_TASK_ID = "com.dakareminder.app.guardian"
    static let PRIVACY_POLICY_URL = "https://remind.332310086.xyz/privacy.html"
    static let SUPPORT_URL = "https://remind.332310086.xyz/support.html"
    /// 工信部 App 备案审核通过后填入（例如 "湘ICP备2026015386号-2A"），设置页底部会自动展示并可点击跳转工信部官网核验
    static let ICP_FILING_NUMBER = ""
    static let MIIT_BEIAN_URL = "https://beian.miit.gov.cn/"
}

enum DateUtils {
    static var calendar: Calendar {
        var cal = Calendar(identifier: .gregorian)
        cal.locale = Locale(identifier: "zh_CN")
        cal.timeZone = .autoupdatingCurrent
        return cal
    }

    private static func makeFormatter(_ format: String) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = .autoupdatingCurrent
        formatter.dateFormat = format
        return formatter
    }

    static let dateFormatter = makeFormatter("yyyy-MM-dd")
    static let dateTimeSecondsFormatter = makeFormatter("yyyy-MM-dd HH:mm:ss")
    static let dateTimeMinuteFormatter = makeFormatter("yyyy-MM-dd HH:mm")
    static let isoMinuteFormatter = makeFormatter("yyyy-MM-dd'T'HH:mm")
    static let isoSecondsFormatter = makeFormatter("yyyy-MM-dd'T'HH:mm:ss")
    static let timeFormatter = makeFormatter("HH:mm")
    static let clockFormatter = makeFormatter("HH:mm:ss")
    static let monthDayTimeFormatter = makeFormatter("MM-dd HH:mm")
    static let yearMonthFormatter = makeFormatter("yyyy-MM")

    static func todayString(from date: Date = Date()) -> String {
        dateFormatter.string(from: date)
    }

    static func nowDateTimeString(from date: Date = Date()) -> String {
        dateTimeSecondsFormatter.string(from: date)
    }

    /// ISO-8601 weekday: 1 = 周一 ... 7 = 周日 (与 Android java.time.DayOfWeek.value 一致)
    static func isoWeekday(from date: Date) -> Int {
        let weekday = calendar.component(.weekday, from: date) // 1=Sun, 2=Mon...7=Sat
        return weekday == 1 ? 7 : (weekday - 1)
    }

    static func parseLocalDateTime(_ text: String) -> Date? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return nil }
        if let d = dateTimeMinuteFormatter.date(from: trimmed) { return d }
        if let d = dateTimeSecondsFormatter.date(from: trimmed) { return d }
        if let d = isoMinuteFormatter.date(from: trimmed) { return d }
        if let d = isoSecondsFormatter.date(from: trimmed) { return d }
        // Handle fractional nanoseconds from java-style strings if any
        if let dotIndex = trimmed.firstIndex(of: ".") {
            let prefix = String(trimmed[..<dotIndex])
            if let d = isoSecondsFormatter.date(from: prefix) { return d }
            if let d = dateTimeSecondsFormatter.date(from: prefix) { return d }
        }
        return nil
    }

    static func formatLocalDateTime(_ date: Date) -> String {
        isoMinuteFormatter.string(from: date)
    }

    static func combine(date: Date, hour: Int, minute: Int, second: Int = 0) -> Date {
        var comps = calendar.dateComponents([.year, .month, .day], from: date)
        comps.hour = hour
        comps.minute = minute
        comps.second = second
        return calendar.date(from: comps) ?? date
    }

    static func startOfMinute(_ date: Date) -> Date {
        let comps = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: date)
        return calendar.date(from: comps) ?? date
    }

    static func hourMinute(from date: Date) -> (hour: Int, minute: Int, second: Int) {
        let comps = calendar.dateComponents([.hour, .minute, .second], from: date)
        return (comps.hour ?? 0, comps.minute ?? 0, comps.second ?? 0)
    }

    static func millis(_ date: Date = Date()) -> Int64 {
        Int64(date.timeIntervalSince1970 * 1000.0)
    }

    static func dateFromMillis(_ ms: Int64) -> Date {
        Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
    }
}
