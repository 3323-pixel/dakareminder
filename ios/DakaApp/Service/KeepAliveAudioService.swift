import AVFoundation
import Foundation
import UIKit

/// iOS 后台保活与精准秒级守卫服务（1:1 对应 Android KeepAliveService）
/// 原理：开启“后台增强”后，使用极低采样率内存静音 WAV 循环播放（.playback + .mixWithOthers，绝不打断音乐/视频/通话），
/// 让进程在锁屏/后台保持存活，从而：
/// 1) 秒级精准检测时段起点与每 N 分钟补提醒，直接通过 .playback 声道无视静音拨片外放完整 alarm.mp3；
/// 2) 准点在结束前 15 分钟发起 Server酱 家属微信通知网络请求。
@MainActor
final class KeepAliveAudioService {
    static let shared = KeepAliveAudioService()

    private var silentPlayer: AVAudioPlayer?
    private var heartbeatTimer: Timer?
    private(set) var isKeepAliveRunning: Bool = false
    private var lastInspectEpochSec: Int64 = 0

    private init() {
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            let typeVal = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            Task { @MainActor in
                guard let self else { return }
                if let typeVal, AVAudioSession.InterruptionType(rawValue: typeVal) == .ended {
                    if !AlarmManagerService.shared.isRinging && !AlarmManagerService.shared.isPreviewingSound {
                        self.restoreSilentSessionIfEnabled()
                    }
                }
            }
        }

        // 真机耳机/蓝牙断开时系统会自动暂停 AVAudioPlayer，需立即无缝恢复静音保活
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            let reasonVal = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            Task { @MainActor in
                guard let self else { return }
                guard let reasonVal,
                      let reason = AVAudioSession.RouteChangeReason(rawValue: reasonVal) else { return }
                if reason == .oldDeviceUnavailable || reason == .categoryChange || reason == .override {
                    if !AlarmManagerService.shared.isRinging && !AlarmManagerService.shared.isPreviewingSound {
                        self.restoreSilentSessionIfEnabled()
                    }
                }
            }
        }

        // 极端情况下系统重置音频服务，重建静音播放器
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.silentPlayer = nil
                if !AlarmManagerService.shared.isRinging && !AlarmManagerService.shared.isPreviewingSound {
                    self.restoreSilentSessionIfEnabled()
                }
            }
        }
    }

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

        if !AlarmManagerService.shared.isRinging && !AlarmManagerService.shared.isPreviewingSound {
            activateSilentAudioLoop()
        }
        startHeartbeatTimer()
        isKeepAliveRunning = true
    }

    func stop() {
        heartbeatTimer?.invalidate()
        heartbeatTimer = nil
        silentPlayer?.stop()
        silentPlayer = nil
        isKeepAliveRunning = false
        if !AlarmManagerService.shared.isRinging {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    /// 当强提醒响铃结束时调用，无缝切回静音混音保活会话，避免进程在后台被系统挂起
    func restoreSilentSessionIfEnabled() {
        guard SettingsRepository.shared.isRemindersEnabled,
              SettingsRepository.shared.isBackgroundEnhancementEnabled else {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            return
        }
        activateSilentAudioLoop()
        startHeartbeatTimer()
        isKeepAliveRunning = true
    }

    func pauseSilentPlayerForActiveAlarm() {
        silentPlayer?.pause()
    }

    private func activateSilentAudioLoop() {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
            try session.setActive(true)

            if silentPlayer == nil {
                let wavData = Self.makeOneSecondSilentWavData()
                let player = try AVAudioPlayer(data: wavData, fileTypeHint: AVFileType.wav.rawValue)
                player.numberOfLoops = -1
                player.volume = 0.0
                player.prepareToPlay()
                silentPlayer = player
            }
            if silentPlayer?.isPlaying != true {
                silentPlayer?.play()
            }
        } catch {
            print("[KeepAliveAudioService] 后台静音保活启动失败: \(error.localizedDescription)")
        }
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
        if !AlarmManagerService.shared.isRinging &&
            !AlarmManagerService.shared.isPreviewingSound &&
            SettingsRepository.shared.isBackgroundEnhancementEnabled {
            if silentPlayer?.isPlaying != true {
                activateSilentAudioLoop()
            }
        }

        let now = Date()
        let nowSec = Int64(now.timeIntervalSince1970)
        // 每 10 秒或整分边界（0~6秒内）执行一次精准时段检查，确保整分到点 0~5 秒内必响！
        let secondOfMinute = DateUtils.hourMinute(from: now).second
        let isMinuteBoundary = secondOfMinute <= 6
        guard isMinuteBoundary || (nowSec - lastInspectEpochSec >= 15) else { return }
        lastInspectEpochSec = nowSec

        if ManualSignManager.shared.checkAndResetIfNewDay(now: now) {
            await NotificationScheduler.shared.rescheduleAll(now: now)
        }

        _ = await NotificationScheduler.shared.performPeriodicInspection(source: "KeepAliveGuard")
    }

    /// 在内存中构造 1 秒 8kHz 单声道 16-bit 全零静音 WAV（仅约 16KB，零磁盘开销）
    private static func makeOneSecondSilentWavData() -> Data {
        let sampleRate: UInt32 = 8000
        let numChannels: UInt16 = 1
        let bitsPerSample: UInt16 = 16
        let numSamples: UInt32 = sampleRate
        let dataSize: UInt32 = numSamples * UInt32(numChannels) * UInt32(bitsPerSample / 8)
        let chunkSize: UInt32 = 36 + dataSize
        let byteRate: UInt32 = sampleRate * UInt32(numChannels) * UInt32(bitsPerSample / 8)
        let blockAlign: UInt16 = numChannels * (bitsPerSample / 8)

        var data = Data()
        data.append(contentsOf: "RIFF".utf8)
        data.append(littleEndianBytes(chunkSize))
        data.append(contentsOf: "WAVE".utf8)
        data.append(contentsOf: "fmt ".utf8)
        data.append(littleEndianBytes(UInt32(16)))
        data.append(littleEndianBytes(UInt16(1))) // PCM
        data.append(littleEndianBytes(numChannels))
        data.append(littleEndianBytes(sampleRate))
        data.append(littleEndianBytes(byteRate))
        data.append(littleEndianBytes(blockAlign))
        data.append(littleEndianBytes(bitsPerSample))
        data.append(contentsOf: "data".utf8)
        data.append(littleEndianBytes(dataSize))
        data.append(Data(count: Int(dataSize)))
        return data
    }

    private static func littleEndianBytes<T: FixedWidthInteger>(_ value: T) -> Data {
        var le = value.littleEndian
        return withUnsafeBytes(of: &le) { Data($0) }
    }
}
