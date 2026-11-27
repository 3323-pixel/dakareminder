import Foundation
import UIKit

/// iOS 前台巡检守卫服务（严格遵循 App Store Guideline 2.5.4，不使用后台静音音频保活）
/// 后台定时响铃由 iOS 26+ 原生 AlarmKit 系统闹钟、多波本地通知与 BGAppRefresh 共同保障；
/// 本服务仅在应用位于前台且开启巡检增强时，按 5 秒周期巡检当前时段与到期兜底通知。
@MainActor
final class KeepAliveAudioService {
    static let shared = KeepAliveAudioService()

    private var heartbeatTimer: Timer?
    private(set) var isKeepAliveRunning: Bool = false
    private var lastInspectEpochSec: Int64 = 0

    private init() {}

    func updateStateFromSettings() {
        let repo = SettingsRepository.shared
        if repo.isRemindersEnabled && repo.isBackgroundEnhancementEnabled {
            startIfNeeded()
        } else {
            stop()
        }
    }

    func startIfNeeded() {
        guard SettingsRepository.shared.isRemindersEnabled,
              SettingsRepository.shared.isBackgroundEnhancementEnabled else {
            stop()
            return
        }

        startHeartbeatTimer()
        isKeepAliveRunning = true
    }

    func stop() {
        heartbeatTimer?.invalidate()
        heartbeatTimer = nil
        isKeepAliveRunning = false
    }

    func restoreSilentSessionIfEnabled() {
        guard SettingsRepository.shared.isRemindersEnabled,
              SettingsRepository.shared.isBackgroundEnhancementEnabled else {
            return
        }
        startHeartbeatTimer()
        isKeepAliveRunning = true
    }

    func pauseSilentPlayerForActiveAlarm() {
        // 已遵循 App Store 规范移除后台静音音频会话，此处保留空实现兼容调用方
    }

    private func startHeartbeatTimer() {
        guard heartbeatTimer == nil else { return }
        let timer = Timer(timeInterval: 5.0, repeats: true) { [weak self] _ in
            Task { @MainActor in
                await self?.onHeartbeatTick()
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        heartbeatTimer = timer
    }

    private func onHeartbeatTick() async {
        guard SettingsRepository.shared.isRemindersEnabled else {
            stop()
            return
        }
        guard UIApplication.shared.applicationState == .active else {
            return
        }
        let nowSec = Int64(Date().timeIntervalSince1970)
        if nowSec - lastInspectEpochSec < 10 {
            return
        }
        lastInspectEpochSec = nowSec

        _ = await NotificationScheduler.shared.performPeriodicInspection(source: "ForegroundGuard")
        await NotificationScheduler.shared.checkAndNotifyGuardianIfNeeded(now: Date())
    }
}
