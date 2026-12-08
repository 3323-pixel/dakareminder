import AVFoundation
import AudioToolbox
import Combine
import Foundation
import UIKit

/// 强提醒响铃与全屏弹窗服务（1:1 复刻 Android AlarmService + AlarmActivity 联动）
/// 使用 AVAudioSession .playback 声道以 100% 音量播放完整 alarm.mp3，即使物理静音拨片打开也能强制外放响铃；
/// 停止响铃后无缝恢复 KeepAliveAudioService 后台静音混音会话，防止后台进程被系统挂起。
@MainActor
final class AlarmManagerService: NSObject, ObservableObject, AVAudioPlayerDelegate {
    static let shared = AlarmManagerService()
    static let lowVolumeThreshold: Float = 0.15

    struct AlarmPayload: Identifiable, Equatable {
        let id: UUID = UUID()
        let title: String
        let message: String
        let reminderId: String
        let canSnooze: Bool
        let periodIndex: Int
        var signCount: Int

        var isScheduleReminder: Bool { !reminderId.isEmpty }
    }

    @Published var activeAlarm: AlarmPayload?
    @Published private(set) var isRinging: Bool = false
    @Published private(set) var isPreviewingSound: Bool = false
    @Published private(set) var outputVolume: Float = AVAudioSession.sharedInstance().outputVolume

    var outputVolumePercent: Int {
        Int((max(0, min(1, outputVolume)) * 100).rounded())
    }

    var shouldWarnLowVolume: Bool {
        #if targetEnvironment(simulator)
        return false
        #else
        return Self.isVolumeTooLow(outputVolume)
        #endif
    }

    static func isVolumeTooLow(_ volume: Float) -> Bool {
        volume < lowVolumeThreshold
    }

    private var audioPlayer: AVAudioPlayer?
    private var previewPlayer: AVAudioPlayer?
    private var vibrationTask: Task<Void, Never>?
    private var timeoutTask: Task<Void, Never>?
    private var volumeObservation: NSKeyValueObservation?
    private var lastForegroundAlarmStartedAt: Date?

    func isRecentlyStartedInForeground(within seconds: TimeInterval = 4.0) -> Bool {
        guard isRinging, let startedAt = lastForegroundAlarmStartedAt else { return false }
        return Date().timeIntervalSince(startedAt) <= seconds
    }

    private override init() {
        super.init()
        setupAudioObservers()
    }

    private func setupAudioObservers() {
        let session = AVAudioSession.sharedInstance()
        outputVolume = session.outputVolume
        volumeObservation = session.observe(\.outputVolume, options: [.initial, .new]) { [weak self] audioSession, _ in
            let vol = audioSession.outputVolume
            Task { @MainActor in
                self?.outputVolume = vol
            }
        }

        // 响铃期间若耳机/蓝牙断开，系统会自动暂停播放，需立即切回扬声器继续响铃
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            let reasonVal = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            Task { @MainActor in
                guard let self, self.isRinging else { return }
                if let reasonVal, AVAudioSession.RouteChangeReason(rawValue: reasonVal) == .oldDeviceUnavailable {
                    self.resumeAlarmAudioIfNeeded()
                }
            }
        }

        // 来电/Siri 中断结束后若仍处于响铃态，自动恢复响铃
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            let typeVal = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            Task { @MainActor in
                guard let self else { return }
                if let typeVal, AVAudioSession.InterruptionType(rawValue: typeVal) == .ended {
                    if self.isRinging {
                        self.resumeAlarmAudioIfNeeded()
                    }
                } else if let typeVal, AVAudioSession.InterruptionType(rawValue: typeVal) == .began {
                    if self.isPreviewingSound {
                        self.stopPreviewAlarmSound()
                    }
                }
            }
        }

        NotificationCenter.default.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                if self.isPreviewingSound {
                    self.stopPreviewAlarmSound()
                }
                if self.isRinging {
                    self.audioPlayer = nil
                    self.startMusic()
                }
            }
        }
    }

    func refreshOutputVolume() {
        outputVolume = AVAudioSession.sharedInstance().outputVolume
    }

    /// 试听当前选择的铃声（自定义优先，否则默认 alarm.mp3），不触发全屏闹钟
    func togglePreviewAlarmSound() {
        if isPreviewingSound {
            stopPreviewAlarmSound()
            return
        }
        guard !isRinging else { return }

        KeepAliveAudioService.shared.pauseSilentPlayerForActiveAlarm()
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default, options: [.duckOthers])
            try session.setActive(true)
        } catch {
            print("[AlarmManagerService] 试听 AudioSession 配置失败: \(error.localizedDescription)")
        }

        let targetURL = SettingsRepository.shared.customAlarmFileURL()
            ?? Bundle.main.url(forResource: "alarm", withExtension: "mp3")
        guard let url = targetURL else {
            KeepAliveAudioService.shared.restoreSilentSessionIfEnabled()
            return
        }

        do {
            let player = try AVAudioPlayer(contentsOf: url)
            player.delegate = self
            player.numberOfLoops = 0
            player.volume = 1.0
            player.prepareToPlay()
            if player.play() {
                previewPlayer = player
                isPreviewingSound = true
            } else {
                KeepAliveAudioService.shared.restoreSilentSessionIfEnabled()
            }
        } catch {
            print("[AlarmManagerService] 试听播放失败: \(error.localizedDescription)")
            KeepAliveAudioService.shared.restoreSilentSessionIfEnabled()
        }
    }

    func stopPreviewAlarmSound() {
        let wasPreviewing = isPreviewingSound || previewPlayer != nil
        previewPlayer?.stop()
        previewPlayer = nil
        isPreviewingSound = false
        if wasPreviewing && !isRinging {
            KeepAliveAudioService.shared.restoreSilentSessionIfEnabled()
        }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor in
            if player === self.previewPlayer {
                self.stopPreviewAlarmSound()
            }
        }
    }

    func startAlarm(
        title: String = "打卡提醒",
        message: String = "请及时完成今日打卡",
        reminderId: String = "",
        canSnooze: Bool = false,
        periodIndex: Int = -1
    ) {
        guard SettingsRepository.shared.isRemindersEnabled else { return }

        stopPreviewAlarmSound()
        KeepAliveAudioService.shared.pauseSilentPlayerForActiveAlarm()
        stopMediaAndTimersOnly(restoreKeepAlive: false)

        let signCount = ManualSignManager.shared.getTodaySignCount()
        isRinging = true
        lastForegroundAlarmStartedAt = (UIApplication.shared.applicationState == .active) ? Date() : nil
        UIApplication.shared.isIdleTimerDisabled = true

        DiagnosticsStore.shared.recordAlarmServiceStart()
        DiagnosticsStore.shared.recordAlarmStartTime()
        DiagnosticsStore.shared.recordAlarmActivityShown()
        DiagnosticsStore.shared.recordPopupResult(
            UIApplication.shared.applicationState == .active ? "前台全屏弹窗成功" : "后台响铃已拉起(配合锁屏通知)"
        )

        activeAlarm = AlarmPayload(
            title: title,
            message: message,
            reminderId: reminderId,
            canSnooze: canSnooze,
            periodIndex: periodIndex,
            signCount: signCount
        )

        // 若当前在后台被 KeepAliveGuard 唤醒响铃，同时补发一条即时锁屏横幅方便用户点按进入
        if UIApplication.shared.applicationState != .active {
            Task {
                await NotificationScheduler.shared.postImmediateWakeBanner(
                    title: title,
                    body: message,
                    periodIndex: periodIndex,
                    reminderId: reminderId
                )
            }
        }

        startMusic()
        startGentleVibration()
        startTwoMinuteTimeout(periodIndex: periodIndex)
    }

    func stopAlarm(recordDismiss: Bool = false, periodIndex: Int = -1) {
        let wasRinging = isRinging || activeAlarm != nil
        let effectivePeriodIndex = periodIndex >= 0 ? periodIndex : (activeAlarm?.periodIndex ?? -1)

        stopMediaAndTimersOnly(restoreKeepAlive: true)
        isRinging = false
        lastForegroundAlarmStartedAt = nil
        activeAlarm = nil
        UIApplication.shared.isIdleTimerDisabled = false
        SystemAlarmScheduler.shared.cancelTenSecondTestAlarm()
        SystemAlarmScheduler.shared.stopAllAlertingSystemAlarms()
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])

        Task {
            await NotificationScheduler.shared.clearBurstWaveNotifications()
        }

        if wasRinging {
            DiagnosticsStore.shared.recordAlarmServiceStop()
        }

        if recordDismiss {
            DiagnosticsStore.shared.recordAlarmDismissTime()
            let key = effectivePeriodIndex >= 0 ? ReminderStateRepository.shared.periodKey(periodIndex: effectivePeriodIndex) : nil
            ReminderStateRepository.shared.markPeriodDismissed(explicitPeriodKey: key)
            if effectivePeriodIndex >= 0 && !ManualSignManager.shared.isPeriodCompleted(effectivePeriodIndex) {
                let nextMs = FollowUpTiming.nextTriggerMillis(
                    nowMillis: DateUtils.millis(),
                    intervalMinutes: SettingsRepository.shared.checkIntervalMinutes
                )
                ReminderStateRepository.shared.recordNextFollowUp(periodIndex: effectivePeriodIndex, triggerAtMillis: nextMs)
                Task {
                    await NotificationScheduler.shared.rescheduleAll()
                }
            }
        } else {
            ReminderStateRepository.shared.clearActiveSession()
        }
    }

    func openSignAppAndFinish(periodIndex: Int, onErrorMessage: @escaping (String) -> Void) {
        if periodIndex >= 0 {
            let now = Date()
            let nowMs = DateUtils.millis(now)
            let slots = ManualSignManager.shared.resolveTodaySlots(now: now)
            if let slot = slots.first(where: { $0.index == periodIndex }),
               let earliest = slot.earliestAllowedSignMillis,
               nowMs < earliest {
                let unlockHm = CheckInRuleEngine.formatMillisHm(earliest)
                stopAlarm(recordDismiss: true, periodIndex: periodIndex)
                onErrorMessage("未满间隔要求，最早 \(unlockHm) 后可打卡，请勿提前操作")
                return
            }
        }
        let signApp = SettingsRepository.shared.signApp
        if signApp.isManualOnly {
            recordExternalLaunch(periodIndex: periodIndex, platformName: "官方平台")
            stopAlarm(recordDismiss: true, periodIndex: periodIndex)
            onErrorMessage("请自行打开当地官方打卡平台，完成后返回本应用确认")
            return
        }

        guard let url = URL(string: signApp.urlScheme) else {
            stopAlarm(recordDismiss: true, periodIndex: periodIndex)
            onErrorMessage("所选打卡平台配置无效，请在设置中重新选择")
            return
        }

        UIApplication.shared.open(url, options: [:]) { [weak self] success in
            Task { @MainActor in
                guard let self else { return }
                if success {
                    self.recordExternalLaunch(periodIndex: periodIndex, platformName: signApp.shortDisplayName)
                    self.stopAlarm(recordDismiss: true, periodIndex: periodIndex)
                } else {
                    self.stopAlarm(recordDismiss: true, periodIndex: periodIndex)
                    if signApp.isShortcut {
                        onErrorMessage("无法运行快捷指令「\(signApp.shortcutName)」，请确认系统「快捷指令」App 中已创建同名指令")
                    } else {
                        onErrorMessage("打卡平台未安装或无法打开，已停止当前提醒，请在设置中重新选择")
                    }
                }
            }
        }
    }

    /// 记录最近一次跳转去外部平台打卡的上下文（10分钟内切回本 App 时给出确认承接提示）
    struct ExternalLaunchContext: Equatable {
        let periodIndex: Int
        let platformName: String
        let launchedAt: Date
    }

    @Published private(set) var lastExternalLaunch: ExternalLaunchContext?

    func recordExternalLaunch(periodIndex: Int, platformName: String, now: Date = Date()) {
        guard periodIndex >= 0 else { return }
        lastExternalLaunch = ExternalLaunchContext(
            periodIndex: periodIndex,
            platformName: platformName,
            launchedAt: now
        )
    }

    func clearExternalLaunch() {
        lastExternalLaunch = nil
    }

    private func stopMediaAndTimersOnly(restoreKeepAlive: Bool) {
        timeoutTask?.cancel()
        timeoutTask = nil
        vibrationTask?.cancel()
        vibrationTask = nil

        if let player = audioPlayer {
            if player.isPlaying {
                player.stop()
            }
        }
        audioPlayer = nil

        if restoreKeepAlive {
            KeepAliveAudioService.shared.restoreSilentSessionIfEnabled()
        }
    }

    private func startMusic() {
        let session = AVAudioSession.sharedInstance()
        do {
            // .playback 类别在 iOS 上会突破物理静音开关（Ring/Silent Switch），确保静音模式下仍能响铃
            try session.setCategory(.playback, mode: .default, options: [.duckOthers])
            try session.setActive(true)
        } catch {
            do {
                try session.setCategory(.playback, mode: .default, options: [])
                try session.setActive(true)
            } catch {
                print("[AlarmManagerService] AudioSession 配置失败: \(error.localizedDescription)")
            }
        }

        if let customURL = SettingsRepository.shared.customAlarmFileURL() {
            if playAudioFile(at: customURL, label: "自定义铃声") {
                return
            }
            print("[AlarmManagerService] 自定义铃声播放失败，自动回退默认铃声 alarm.mp3")
        }

        if let defaultURL = Bundle.main.url(forResource: "alarm", withExtension: "mp3"),
           playAudioFile(at: defaultURL, label: "默认 MP3 铃声") {
            return
        }

        if let cafURL = Bundle.main.url(forResource: "alarm_notification", withExtension: "caf"),
           playAudioFile(at: cafURL, label: "备用 CAF 铃声") {
            return
        }

        // 所有音频文件播放都失败时，立即用系统警报音兜底，避免彻底无声
        AudioServicesPlayAlertSound(1005)
    }

    private func resumeAlarmAudioIfNeeded() {
        guard isRinging else { return }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default, options: [.duckOthers])
            try session.setActive(true)
        } catch {
            print("[AlarmManagerService] 恢复响铃 AudioSession 失败: \(error.localizedDescription)")
        }
        if let player = audioPlayer {
            if !player.isPlaying {
                player.play()
            }
        } else {
            startMusic()
        }
    }

    private func playAudioFile(at url: URL, label: String) -> Bool {
        do {
            let player = try AVAudioPlayer(contentsOf: url)
            player.numberOfLoops = -1
            player.volume = 1.0
            player.prepareToPlay()
            let started = player.play()
            if started {
                self.audioPlayer = player
                print("[AlarmManagerService] 开始播放\(label)")
                return true
            }
            return false
        } catch {
            print("[AlarmManagerService] 播放\(label)异常: \(error.localizedDescription)")
            return false
        }
    }

    private func startGentleVibration() {
        vibrationTask?.cancel()
        vibrationTask = Task { @MainActor [weak self] in
            let feedback = UIImpactFeedbackGenerator(style: .heavy)
            feedback.prepare()
            while !Task.isCancelled && (self?.isRinging == true) {
                if self?.audioPlayer?.isPlaying != true {
                    AudioServicesPlayAlertSound(1005)
                } else {
                    AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
                }
                feedback.impactOccurred()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func startTwoMinuteTimeout(periodIndex: Int) {
        timeoutTask?.cancel()
        let durationNs = UInt64(ForcedAlarmPolicy.MAX_RING_DURATION_MS) * 1_000_000
        timeoutTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: durationNs)
            guard !Task.isCancelled, let self, self.isRinging else { return }
            DiagnosticsStore.shared.recordAlarmDecision("本轮响铃达到两分钟，自动停止")
            self.stopAlarm(recordDismiss: true, periodIndex: periodIndex)
        }
    }
}
