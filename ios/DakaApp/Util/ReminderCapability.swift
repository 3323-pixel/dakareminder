import Foundation
import UIKit
import UserNotifications

/// iOS 提醒能力检测（1:1 映射 Android ReminderCapability，融合 AlarmKit + 通知 + 静音保活状态）
enum ReminderCapability {
    struct Snapshot: Equatable {
        let notificationsEnabled: Bool
        let soundEnabled: Bool
        let lockScreenEnabled: Bool
        let timeSensitiveEnabled: Bool
        let systemAlarmSupported: Bool
        let systemAlarmAuthorized: Bool
        let backgroundRefreshEnabled: Bool
        let keepAliveActive: Bool
        let level: String
        let summary: String
    }

    static func missingPermissions(_ snapshot: Snapshot) -> [String] {
        var list: [String] = []
        if !snapshot.notificationsEnabled {
            list.append("通知")
        } else {
            if !snapshot.soundEnabled { list.append("通知声音") }
            if !snapshot.lockScreenEnabled { list.append("锁屏通知") }
        }
        if snapshot.systemAlarmSupported && !snapshot.systemAlarmAuthorized {
            list.append("系统闹钟")
        }
        if !snapshot.backgroundRefreshEnabled {
            list.append("后台刷新")
        }
        return list
    }

    static func levelFor(
        notifications: Bool,
        sound: Bool,
        lockScreen: Bool,
        systemAlarmAuthorized: Bool,
        keepAliveActive: Bool
    ) -> String {
        if systemAlarmAuthorized && notifications && sound && lockScreen { return "A+" }
        if !notifications && !systemAlarmAuthorized { return "D" }
        if sound && lockScreen && keepAliveActive { return "A" }
        if sound && lockScreen { return "B" }
        if notifications || systemAlarmAuthorized { return "C" }
        return "D"
    }

    @MainActor
    static func detect() async -> Snapshot {
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        let authorized = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
        let sound = authorized && settings.soundSetting == .enabled
        let lockScreen = authorized && settings.lockScreenSetting == .enabled
        let timeSensitive = authorized && (settings.timeSensitiveSetting == .enabled || settings.alertSetting == .enabled)
        let bgRefresh = UIApplication.shared.backgroundRefreshStatus == .available
        let sysSupported = SystemAlarmScheduler.shared.isSupportedOnCurrentOS
        let sysAuth = SystemAlarmScheduler.shared.isAuthorized()
        let keepAlive = KeepAliveAudioService.shared.isKeepAliveRunning

        let level = levelFor(
            notifications: authorized,
            sound: sound,
            lockScreen: lockScreen,
            systemAlarmAuthorized: sysAuth,
            keepAliveActive: keepAlive
        )

        let baseSummary: String
        switch level {
        case "A+":
            baseSummary = "A+ · 系统闹钟(突破静音/勿扰) + 多波通知 + 后台静音保活全部就绪"
        case "A":
            baseSummary = "A · 通知/声音/锁屏 + 后台静音保活已就绪（静音拨片下仍可外放响铃）"
        case "B":
            baseSummary = "B · 通知/声音/锁屏可用（建议开启后台增强以突破静音模式）"
        case "C":
            baseSummary = "C · 部分提醒能力可用，但通知声音或锁屏横幅未完整开启"
        default:
            baseSummary = "D · 通知与系统闹钟均未授权，到点无法提醒，请立即授权"
        }

        let fullSummary = baseSummary + (bgRefresh ? "；已允许后台刷新" : "；后台刷新受限")

        DiagnosticsStore.shared.recordExactAlarmPermission(
            "\(authorized ? "通知已授权" : "通知未授权") / \(SystemAlarmScheduler.shared.authorizationStatusSummary())"
        )
        DiagnosticsStore.shared.recordFullScreenPermission(lockScreen ? "锁屏横幅已开启" : "锁屏横幅未开启")
        DiagnosticsStore.shared.recordOverlayPermission(
            "\(sound ? "通知声音已开启" : "通知声音未开启") | 保活:\(keepAlive ? "运行中" : "未运行")"
        )
        DiagnosticsStore.shared.recordCapabilityStatus(fullSummary)

        return Snapshot(
            notificationsEnabled: authorized,
            soundEnabled: sound,
            lockScreenEnabled: lockScreen,
            timeSensitiveEnabled: timeSensitive,
            systemAlarmSupported: sysSupported,
            systemAlarmAuthorized: sysAuth,
            backgroundRefreshEnabled: bgRefresh,
            keepAliveActive: keepAlive,
            level: level,
            summary: fullSummary
        )
    }
}
