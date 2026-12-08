import Foundation
import UIKit

struct SignAppOption: Codable, Identifiable, Equatable {
    static let DEFAULT_SIGN_APP_PACKAGE = "com.tencent.xin"
    static let MANUAL_ONLY_ID = "daka.sign.manual_only"
    static let SHORTCUT_PREFIX = "daka.sign.shortcut:"
    static let WEB_URL_PREFIX = "daka.sign.web:"

    let id: String          // Bundle Identifier / 特殊模式前缀
    let label: String       // 应用或平台显示名称
    let urlScheme: String   // 启动 URL Scheme / 快捷指令链接 / 网页链接

    var packageName: String { id }
    var isManualOnly: Bool { id == Self.MANUAL_ONLY_ID || urlScheme.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    var isShortcut: Bool { id.hasPrefix(Self.SHORTCUT_PREFIX) }
    var isWebURL: Bool { id.hasPrefix(Self.WEB_URL_PREFIX) }

    var shortcutName: String {
        guard isShortcut else { return "" }
        return String(id.dropFirst(Self.SHORTCUT_PREFIX.count))
    }

    var shortDisplayName: String {
        if isManualOnly { return "官方平台" }
        if isShortcut { return shortcutName.isEmpty ? "快捷指令" : shortcutName }
        return label.isEmpty ? "官方平台" : label
    }

    var goSignButtonTitle: String {
        if isManualOnly { return "去官方平台" }
        if isWebURL { return "打开打卡网页" }
        return "去\(shortDisplayName)"
    }

    static let manualOnlyOption = SignAppOption(
        id: MANUAL_ONLY_ID,
        label: "仅提醒，不自动跳转",
        urlScheme: ""
    )

    static func shortcutOption(name: String) -> SignAppOption? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&=+#")
        guard let encoded = trimmed.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        return SignAppOption(
            id: "\(SHORTCUT_PREFIX)\(trimmed)",
            label: "快捷指令：\(trimmed)",
            urlScheme: "shortcuts://run-shortcut?name=\(encoded)"
        )
    }

    static func webOption(urlString: String, customLabel: String = "") -> SignAppOption? {
        let trimmed = urlString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let normalized: String
        if trimmed.lowercased().hasPrefix("http://") || trimmed.lowercased().hasPrefix("https://") {
            normalized = trimmed
        } else {
            normalized = "https://\(trimmed)"
        }
        guard let url = URL(string: normalized),
              let scheme = url.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              let host = url.host,
              !host.isEmpty else {
            return nil
        }
        let cleanLabel = customLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalLabel = cleanLabel.isEmpty ? "网页(\(host))" : cleanLabel
        return SignAppOption(
            id: "\(WEB_URL_PREFIX)\(normalized)",
            label: finalLabel,
            urlScheme: normalized
        )
    }

    static let catalog: [SignAppOption] = [
        SignAppOption(id: "com.tencent.xin", label: "微信", urlScheme: "weixin://"),
        SignAppOption(id: "com.alipay.iphoneclient", label: "支付宝", urlScheme: "alipays://"),
        SignAppOption(id: "com.tencent.ww", label: "企业微信", urlScheme: "wxwork://"),
        SignAppOption(id: "com.laiwang.DingTalk", label: "钉钉", urlScheme: "dingtalk://"),
        SignAppOption(id: "com.bytedance.ee.lark", label: "飞书", urlScheme: "feishu://"),
        SignAppOption(id: "com.tencent.mqq", label: "QQ", urlScheme: "mqq://"),
        SignAppOption(id: "com.tencent.tim", label: "TIM", urlScheme: "tim://"),
        SignAppOption(id: "com.tencent.wemeet", label: "腾讯会议", urlScheme: "wemeet://"),
        SignAppOption(id: "com.huawei.welink", label: "WeLink", urlScheme: "welink://"),
        SignAppOption(id: "com.kingdee.cloudhub", label: "云之家", urlScheme: "kdweibo://"),
        SignAppOption(id: "com.wisedu.cpdaily", label: "今日校园", urlScheme: "cpdaily://"),
        SignAppOption(id: "com.yiban.app", label: "易班", urlScheme: "yiban://"),
        SignAppOption(id: "com.chaoxing.mobile", label: "学习通", urlScheme: "chaoxing://"),
        SignAppOption(id: "cn.xuexi.app", label: "学习强国", urlScheme: "xuexi://"),
        SignAppOption(id: "com.volcengine.corplink", label: "飞连", urlScheme: "corplink://"),
        SignAppOption(id: "us.zoom.videomeetings", label: "Zoom", urlScheme: "zoomus://"),
        SignAppOption(id: "com.zj.zwfw", label: "浙里办", urlScheme: "zwfw://"),
        SignAppOption(id: "com.sh.suishenban", label: "随申办", urlScheme: "suishenban://"),
        SignAppOption(id: "com.gd.yueshengshi", label: "粤省事", urlScheme: "yueshengshi://"),
        SignAppOption(id: "com.ah.wanshitong", label: "皖事通", urlScheme: "wanshitong://"),
        SignAppOption(id: "com.tencent.qqmail", label: "QQ邮箱", urlScheme: "qqmail://"),
        SignAppOption(id: "com.netease.macmail", label: "网易邮箱大师", urlScheme: "ntesmail://"),
        SignAppOption(id: "com.kingsoft.www.office.wpsoffice", label: "WPS Office", urlScheme: "KingsoftOfficeApp://"),
        SignAppOption(id: "com.google.chrome.ios", label: "Chrome", urlScheme: "googlechrome://"),
        SignAppOption(id: "com.microsoft.msedge", label: "Edge", urlScheme: "microsoft-edge://"),
        SignAppOption(id: "com.quark.browser", label: "夸克", urlScheme: "quark://"),
        SignAppOption(id: "com.ucweb.iphone.lowversion", label: "UC浏览器", urlScheme: "ucbrowser://"),
        SignAppOption(id: "com.baidu.BaiduMobile", label: "百度", urlScheme: "baiduboxapp://"),
        SignAppOption(id: "com.tencent.mttlite", label: "QQ浏览器", urlScheme: "mttbrowser://"),
        SignAppOption(id: "com.apple.mobilesafari", label: "Safari 浏览器", urlScheme: "x-web-search://"),
        SignAppOption(id: "com.apple.shortcuts", label: "快捷指令", urlScheme: "shortcuts://"),
        SignAppOption(id: "com.apple.mobilecal", label: "日历", urlScheme: "calshow://"),
        SignAppOption(id: "com.apple.reminders", label: "提醒事项", urlScheme: "x-apple-reminderkit://"),
        SignAppOption(id: "com.apple.mobilenotes", label: "备忘录", urlScheme: "mobilenotes://"),
        SignAppOption(id: "com.apple.DocumentsApp", label: "文件", urlScheme: "shareddocuments://"),
        SignAppOption(id: "com.apple.mobilephone", label: "电话", urlScheme: "tel://"),
        SignAppOption(id: "com.apple.MobileSMS", label: "信息", urlScheme: "sms://"),
        SignAppOption(id: "com.apple.mobilemail", label: "邮件", urlScheme: "mailto://")
    ]

    static let defaultOption = catalog[0]

    @MainActor
    var isInstalled: Bool {
        if isManualOnly { return true }
        if isWebURL { return URL(string: urlScheme) != nil }
        if isShortcut {
            guard let url = URL(string: "shortcuts://") else { return false }
            return UIApplication.shared.canOpenURL(url)
        }
        guard let url = URL(string: urlScheme) else { return false }
        return UIApplication.shared.canOpenURL(url)
    }

    @MainActor
    var displayCurrentName: String {
        if isManualOnly {
            return "仅提醒，不自动跳转（自行打开官方平台）"
        }
        if isShortcut {
            return "快捷指令：\(shortcutName)"
        }
        if isWebURL {
            return "\(label)（\(urlScheme)）"
        }
        if isInstalled {
            return label
        }
        if id == Self.DEFAULT_SIGN_APP_PACKAGE || id == "com.tencent.mm" {
            return "微信（未安装）"
        }
        return "\(label.isEmpty ? id : label)（未安装）"
    }

    @MainActor
    static func queryInstalledApps() -> [SignAppOption] {
        catalog
            .filter { $0.isInstalled }
            .sorted { $0.label.localizedStandardCompare($1.label) == .orderedAscending }
    }
}

/// 应用偏好设置仓库（1:1 对应 SettingsRepository + ReminderRuntime）
final class SettingsRepository {
    static let shared = SettingsRepository()

    private let defaults: UserDefaults

    private enum Keys {
        static let signAppOption = "settings_sign_app_option"
        static let checkIntervalMinutes = "settings_check_interval_minutes"
        static let guardianEnabled = "settings_guardian_enabled"
        static let guardianSendKey = "settings_guardian_send_key"
        static let guardianName = "settings_guardian_name"
        static let lastGuardianPushSummary = "settings_last_guardian_push_summary"
        static let alarmSoundFileName = "settings_alarm_sound_file_name"
        static let alarmSoundDisplayName = "settings_alarm_sound_display_name"
        static let remindersDisabled = "settings_reminders_disabled"
        static let backgroundEnhancementDisabled = "settings_bg_enhancement_disabled"
        static let systemRemindersSyncEnabled = "settings_system_reminders_sync_enabled"
        static let checkInRuleConfig = "settings_check_in_rule_config_v1"
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    var isRemindersEnabled: Bool {
        get { !defaults.bool(forKey: Keys.remindersDisabled) }
        set { defaults.set(!newValue, forKey: Keys.remindersDisabled) }
    }

    var isBackgroundEnhancementEnabled: Bool {
        get { isRemindersEnabled && !defaults.bool(forKey: Keys.backgroundEnhancementDisabled) }
        set { defaults.set(!newValue, forKey: Keys.backgroundEnhancementDisabled) }
    }

    var systemRemindersSyncEnabled: Bool {
        get { isRemindersEnabled && defaults.bool(forKey: Keys.systemRemindersSyncEnabled) }
        set { defaults.set(newValue, forKey: Keys.systemRemindersSyncEnabled) }
    }

    var checkInRuleConfig: CheckInRuleConfig {
        get {
            guard let data = defaults.data(forKey: Keys.checkInRuleConfig),
                  let decoded = try? JSONDecoder().decode(CheckInRuleConfig.self, from: data) else {
                return CheckInRuleConfig()
            }
            return decoded.sanitized()
        }
        set {
            let clean = newValue.sanitized()
            if let data = try? JSONEncoder().encode(clean) {
                defaults.set(data, forKey: Keys.checkInRuleConfig)
            }
        }
    }

    var signApp: SignAppOption {
        get {
            guard let data = defaults.data(forKey: Keys.signAppOption),
                  let decoded = try? JSONDecoder().decode(SignAppOption.self, from: data) else {
                return .defaultOption
            }
            if decoded.id == "com.tencent.mm" {
                return .defaultOption
            }
            return decoded
        }
        set {
            if let data = try? JSONEncoder().encode(newValue) {
                defaults.set(data, forKey: Keys.signAppOption)
            }
        }
    }

    var checkIntervalMinutes: Int {
        get {
            let stored = defaults.integer(forKey: Keys.checkIntervalMinutes)
            return stored >= AppConstants.CHECK_INTERVAL_MINUTES ? stored : AppConstants.CHECK_INTERVAL_MINUTES
        }
        set {
            defaults.set(max(newValue, AppConstants.CHECK_INTERVAL_MINUTES), forKey: Keys.checkIntervalMinutes)
        }
    }

    var guardianEnabled: Bool {
        get { defaults.bool(forKey: Keys.guardianEnabled) }
        set { defaults.set(newValue, forKey: Keys.guardianEnabled) }
    }

    var guardianSendKey: String {
        get { defaults.string(forKey: Keys.guardianSendKey) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.guardianSendKey) }
    }

    var guardianName: String {
        get { defaults.string(forKey: Keys.guardianName) ?? "" }
        set { defaults.set(newValue.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Keys.guardianName) }
    }

    var lastGuardianPushSummary: String {
        get { defaults.string(forKey: Keys.lastGuardianPushSummary) ?? "" }
        set { defaults.set(newValue, forKey: Keys.lastGuardianPushSummary) }
    }

    var alarmSoundFileName: String {
        get { defaults.string(forKey: Keys.alarmSoundFileName) ?? "" }
        set { defaults.set(newValue, forKey: Keys.alarmSoundFileName) }
    }

    var alarmSoundDisplayName: String {
        get { defaults.string(forKey: Keys.alarmSoundDisplayName) ?? "" }
        set { defaults.set(newValue, forKey: Keys.alarmSoundDisplayName) }
    }

    func saveCustomAlarmSound(localFileName: String, displayName: String) {
        alarmSoundFileName = localFileName
        alarmSoundDisplayName = displayName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "自定义铃声" : displayName
    }

    func clearAlarmSound() {
        let oldFile = alarmSoundFileName
        if !oldFile.isEmpty {
            let url = Self.customAlarmDirectory().appendingPathComponent(oldFile)
            try? FileManager.default.removeItem(at: url)
        }
        defaults.removeObject(forKey: Keys.alarmSoundFileName)
        defaults.removeObject(forKey: Keys.alarmSoundDisplayName)
    }

    static func customAlarmDirectory() -> URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let dir = docs.appendingPathComponent("CustomAlarm", isDirectory: true)
        if !FileManager.default.fileExists(atPath: dir.path) {
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    func customAlarmFileURL() -> URL? {
        let fileName = alarmSoundFileName
        guard !fileName.isEmpty else { return nil }
        let url = Self.customAlarmDirectory().appendingPathComponent(fileName)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }
}
