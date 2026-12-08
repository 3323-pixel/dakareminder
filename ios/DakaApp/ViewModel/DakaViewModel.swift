import AVFoundation
import Combine
import Foundation
import SwiftUI

/// 核心状态管理 ViewModel（1:1 复刻 Android DakaViewModel）
@MainActor
final class DakaViewModel: ObservableObject {
    struct CooldownGuardInfo: Equatable {
        let slotName: String
        let previousSignMillis: Int64
        let unlockAtMillis: Int64
        let requiredMinutes: Int
        let previousSlotIndex: Int?
    }

    @Published var manualSignRecords: [ManualSignManager.PeriodRecord] = []
    @Published var checkInRuleConfig: CheckInRuleConfig = CheckInRuleConfig()
    @Published var cooldownGuardInfo: CooldownGuardInfo?
    @Published var calibratingRecord: ManualSignManager.PeriodRecord?
    @Published var captchaBackdateBeforeMillis: Int64?
    @Published var showCaptcha: Bool = false
    @Published var captchaPeriodIndex: Int = -1
    @Published var isSubmittingSign: Bool = false
    @Published var showPreSignConfirm: Bool = false
    @Published var preSignPeriodIndex: Int = -1
    @Published var timePeriods: [TimePeriodSettings.PeriodConfig] = []
    @Published var editingPeriod: TimePeriodSettings.PeriodConfig?
    @Published var checkIntervalMinutes: Int = AppConstants.CHECK_INTERVAL_MINUTES
    @Published var tempReminders: [TemporaryReminder] = []
    @Published var guardianEnabled: Bool = false
    @Published var guardianSendKey: String = ""
    @Published var guardianName: String = ""
    @Published var lastGuardianPushSummary: String = ""
    @Published var alarmSoundFileName: String = ""
    @Published var alarmSoundName: String = ""
    @Published var selectedSignApp: SignAppOption = .defaultOption
    @Published var remindersEnabled: Bool = true
    @Published var backgroundEnhancementEnabled: Bool = true
    @Published var systemRemindersSyncEnabled: Bool = false
    @Published var capabilitySummary: String = ""
    @Published var capabilitySnapshot: ReminderCapability.Snapshot?
    @Published var missingPermissions: [String] = []
    @Published var isLowPowerModeEnabled: Bool = ProcessInfo.processInfo.isLowPowerModeEnabled
    @Published var signHistory: [ManualSignManager.DailyHistoryEntry] = []
    @Published var errorMessage: String?
    @Published var toastMessage: String?
    @Published var testCountdown: Int = 0
    @Published var isTestingGuardian: Bool = false
    /// 「启用提醒」总开关防误触两步确认状态：先原生 Alert 二次确认，再根层级全屏算术验证
    /// 将弹窗可见性（showRemindersToggleAlert）与目标值（pendingRemindersToggleTarget）分离，
    /// 彻底避免 SwiftUI Alert 关闭回调（set(false)）误清验证码状态。
    @Published var showRemindersToggleAlert: Bool = false
    @Published var pendingRemindersToggleTarget: Bool = false
    @Published var pendingRemindersToggleCaptcha: Bool? = nil
    @Published var remindersToggleResetToken: Int = 0

    private let settingsRepo = SettingsRepository.shared
    private let manualSignManager = ManualSignManager.shared
    private let timePeriodSettings = TimePeriodSettings.shared
    private let tempReminderStore = TemporaryReminderStore.shared

    private var countdownTask: Task<Void, Never>?
    private var testTargetDate: Date?
    private var periodicForegroundTask: Task<Void, Never>?
    private var toastTask: Task<Void, Never>?

    init() {
        reloadAll()
        KeepAliveAudioService.shared.updateStateFromSettings()
        startForegroundCheckLoop()
        NotificationCenter.default.addObserver(
            forName: .NSProcessInfoPowerStateDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.isLowPowerModeEnabled = ProcessInfo.processInfo.isLowPowerModeEnabled
            }
        }
    }

    func reloadAll() {
        manualSignManager.checkAndResetIfNewDay()
        remindersEnabled = settingsRepo.isRemindersEnabled
        backgroundEnhancementEnabled = settingsRepo.isBackgroundEnhancementEnabled
        systemRemindersSyncEnabled = settingsRepo.systemRemindersSyncEnabled
        checkIntervalMinutes = settingsRepo.checkIntervalMinutes
        guardianEnabled = settingsRepo.guardianEnabled
        guardianSendKey = settingsRepo.guardianSendKey
        guardianName = settingsRepo.guardianName
        lastGuardianPushSummary = settingsRepo.lastGuardianPushSummary
        alarmSoundFileName = settingsRepo.alarmSoundFileName
        alarmSoundName = settingsRepo.alarmSoundDisplayName
        selectedSignApp = settingsRepo.signApp
        checkInRuleConfig = settingsRepo.checkInRuleConfig
        timePeriods = timePeriodSettings.getAllPeriods()
        manualSignRecords = manualSignManager.getTodayRecords()
        signHistory = manualSignManager.getHistoryEntries(limit: 30)
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        isLowPowerModeEnabled = ProcessInfo.processInfo.isLowPowerModeEnabled
    }

    func reloadTodayRecordsOnly() {
        if manualSignManager.checkAndResetIfNewDay() {
            reloadAll()
            Task {
                await NotificationScheduler.shared.rescheduleAll()
            }
        } else {
            manualSignRecords = manualSignManager.getTodayRecords()
        }
    }

    func refreshCapabilityAndSchedule() async {
        reloadAll()
        AlarmManagerService.shared.refreshOutputVolume()
        let snapshot = await ReminderCapability.detect()
        capabilitySnapshot = snapshot
        capabilitySummary = snapshot.summary
        missingPermissions = ReminderCapability.missingPermissions(snapshot)
        if remindersEnabled {
            await NotificationScheduler.shared.rescheduleAll()
            _ = await NotificationScheduler.shared.performPeriodicInspection(source: "OnActive")
            reloadAll()
        }
    }

    private func startForegroundCheckLoop() {
        periodicForegroundTask?.cancel()
        periodicForegroundTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15_000_000_000) // 前台每 15 秒检查跨天、时段起点与家属通知
                guard !Task.isCancelled, let self else { break }
                if self.manualSignManager.checkAndResetIfNewDay() {
                    self.reloadAll()
                    await NotificationScheduler.shared.rescheduleAll()
                } else {
                    self.manualSignRecords = self.manualSignManager.getTodayRecords()
                }
                if self.remindersEnabled {
                    _ = await NotificationScheduler.shared.performPeriodicInspection(source: "ForegroundTimer")
                    self.tempReminders = self.tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
                }
            }
        }
    }

    func showToast(_ message: String) {
        toastMessage = message
        toastTask?.cancel()
        toastTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            guard !Task.isCancelled else { return }
            if self?.toastMessage == message {
                self?.toastMessage = nil
            }
        }
    }

    func clearError() {
        errorMessage = nil
    }

    // MARK: - 提醒开关与后台增强

    func requestRemindersToggle(_ targetEnabled: Bool) {
        guard targetEnabled != remindersEnabled else { return }
        remindersToggleResetToken &+= 1
        pendingRemindersToggleCaptcha = nil
        pendingRemindersToggleTarget = targetEnabled
        showRemindersToggleAlert = true
    }

    func cancelRemindersToggleFlow() {
        showRemindersToggleAlert = false
        pendingRemindersToggleCaptcha = nil
        remindersToggleResetToken &+= 1
    }

    func proceedRemindersToggleToCaptcha() {
        showRemindersToggleAlert = false
        pendingRemindersToggleCaptcha = pendingRemindersToggleTarget
    }

    func confirmRemindersToggleCaptcha() {
        guard let target = pendingRemindersToggleCaptcha else { return }
        pendingRemindersToggleCaptcha = nil
        showRemindersToggleAlert = false
        setRemindersEnabled(target)
        remindersToggleResetToken &+= 1
    }

    func setRemindersEnabled(_ enabled: Bool) {
        settingsRepo.isRemindersEnabled = enabled
        remindersEnabled = enabled
        backgroundEnhancementEnabled = settingsRepo.isBackgroundEnhancementEnabled
        if enabled {
            Task {
                await NotificationScheduler.shared.rescheduleAll()
            }
        } else {
            stopTestCountdown()
            AlarmManagerService.shared.stopAlarm(recordDismiss: false)
            Task {
                await NotificationScheduler.shared.rescheduleAll()
            }
        }
    }

    func setBackgroundEnhancementEnabled(_ enabled: Bool) {
        settingsRepo.isBackgroundEnhancementEnabled = enabled
        backgroundEnhancementEnabled = settingsRepo.isBackgroundEnhancementEnabled
        KeepAliveAudioService.shared.updateStateFromSettings()
        Task {
            await NotificationScheduler.shared.rescheduleAll()
            let snapshot = await ReminderCapability.detect()
            capabilitySnapshot = snapshot
            capabilitySummary = snapshot.summary
            missingPermissions = ReminderCapability.missingPermissions(snapshot)
        }
    }

    func setSystemRemindersSyncEnabled(_ enabled: Bool) {
        if enabled {
            Task {
                let granted = await EventKitSyncService.shared.requestAccess()
                if granted {
                    settingsRepo.systemRemindersSyncEnabled = true
                    systemRemindersSyncEnabled = true
                    await NotificationScheduler.shared.rescheduleAll()
                    showToast("已开启系统“提醒事项”同步兜底")
                } else {
                    settingsRepo.systemRemindersSyncEnabled = false
                    systemRemindersSyncEnabled = false
                    errorMessage = "未获得“提醒事项”权限，请在系统设置中开启后再试"
                }
            }
        } else {
            settingsRepo.systemRemindersSyncEnabled = false
            systemRemindersSyncEnabled = false
            EventKitSyncService.shared.clearSyncedReminders()
            showToast("已关闭系统“提醒事项”同步")
        }
    }

    // MARK: - 10秒测试提醒

    func startTenSecondTest() {
        guard remindersEnabled else { return }
        if testCountdown > 0 {
            stopTestCountdown()
            showToast("已取消测试提醒")
            return
        }
        let targetDate = Date().addingTimeInterval(10)
        testTargetDate = targetDate
        testCountdown = 10
        Task {
            await NotificationScheduler.shared.scheduleTenSecondTestNotification()
            // 后台系统闹钟比前台 10s 倒计时多留 2.5s 裕量：
            // - 若用户保持在前台，10s 到达时先干净取消 AlarmKit，再独享播放前台强提醒铃声，彻底杜绝 AlarmKit 状态回调误杀前台铃声；
            // - 若用户锁屏/切后台，系统闹钟会在约 12s 准时在锁屏全屏拉响。
            await SystemAlarmScheduler.shared.scheduleTenSecondTestAlarm(seconds: 12.5)
        }
        countdownTask?.cancel()
        countdownTask = Task { @MainActor [weak self] in
            while let self, !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 200_000_000)
                guard !Task.isCancelled, let target = self.testTargetDate else { return }
                let remaining = Int(ceil(target.timeIntervalSinceNow))
                if remaining <= 0 {
                    self.testTargetDate = nil
                    self.testCountdown = 0
                    if self.remindersEnabled && UIApplication.shared.applicationState == .active {
                        NotificationScheduler.shared.cancelTenSecondTestNotification()
                        SystemAlarmScheduler.shared.cancelTenSecondTestAlarm()
                        AlarmManagerService.shared.startAlarm(
                            title: "打卡提醒 · 测试",
                            message: "10 秒响铃与提醒界面测试成功，点击下方按钮或右上角关闭即可结束"
                        )
                    }
                    return
                } else if remaining != self.testCountdown {
                    self.testCountdown = remaining
                }
            }
        }
    }

    func stopTestCountdown() {
        countdownTask?.cancel()
        countdownTask = nil
        testTargetDate = nil
        testCountdown = 0
        NotificationScheduler.shared.cancelTenSecondTestNotification()
        SystemAlarmScheduler.shared.cancelTenSecondTestAlarm()
    }

    // MARK: - 检查间隔与打卡应用

    func saveCheckIntervalMinutes(_ minutes: Int) {
        let safe = max(minutes, AppConstants.CHECK_INTERVAL_MINUTES)
        settingsRepo.checkIntervalMinutes = safe
        checkIntervalMinutes = safe
        showToast("检查间隔已保存为 \(safe) 分钟")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func selectSignApp(_ option: SignAppOption) {
        settingsRepo.signApp = option
        selectedSignApp = option
        showToast("已设置打卡平台：\(option.label)")
    }

    /// 首页/弹窗一键前往外部官方打卡平台，并记录跳转上下文用于返回本 App 承接确认（冷却期内拦截防早打）
    func launchSelectedSignPlatform(forPeriodIndex periodIndex: Int) {
        let now = Date()
        let nowMs = DateUtils.millis(now)
        let ruleCfg = settingsRepo.checkInRuleConfig
        let slots = manualSignManager.resolveTodaySlots(now: now)
        if let slot = slots.first(where: { $0.index == periodIndex }) {
            let eligibility = CheckInRuleEngine.evaluateSignEligibility(slot: slot, config: ruleCfg, nowMillis: nowMs)
            if eligibility != .allowed {
                requestManualSign(periodIndex: periodIndex)
                return
            }
        }

        let signApp = settingsRepo.signApp
        if signApp.isManualOnly {
            AlarmManagerService.shared.recordExternalLaunch(periodIndex: periodIndex, platformName: "官方平台")
            showToast("请前往当地官方平台打卡，完成后回本应用验证确认")
            return
        }
        guard let url = URL(string: signApp.urlScheme) else {
            errorMessage = "所选打卡平台配置无效，请在设置中重新选择"
            return
        }
        UIApplication.shared.open(url, options: [:]) { [weak self] success in
            Task { @MainActor in
                guard let self else { return }
                if success {
                    AlarmManagerService.shared.recordExternalLaunch(periodIndex: periodIndex, platformName: signApp.shortDisplayName)
                } else {
                    if signApp.isShortcut {
                        self.errorMessage = "无法运行快捷指令「\(signApp.shortcutName)」，请先在系统「快捷指令」App 中创建同名指令"
                    } else {
                        self.errorMessage = "打卡平台未安装或无法打开，请在设置中重新选择"
                    }
                }
            }
        }
    }

    // MARK: - 手动打卡闭环（防早打冷却拦截 -> 温馨提示 -> 算术验证码+实际时间 -> 重算提醒）

    func requestManualSign(periodIndex: Int) {
        let now = Date()
        let nowMs = DateUtils.millis(now)
        let ruleCfg = settingsRepo.checkInRuleConfig
        let slots = manualSignManager.resolveTodaySlots(now: now)
        guard let slot = slots.first(where: { $0.index == periodIndex }) else {
            errorMessage = "无效的时段"
            return
        }
        if slot.completed || manualSignManager.isPeriodCompleted(periodIndex, now: now) {
            errorMessage = "该时段已经打过卡了"
            return
        }

        let eligibility = CheckInRuleEngine.evaluateSignEligibility(
            slot: slot,
            config: ruleCfg,
            nowMillis: nowMs
        )
        switch eligibility {
        case .allowed:
            captchaBackdateBeforeMillis = nil
            preSignPeriodIndex = periodIndex
            showPreSignConfirm = true

        case let .cooldownLocked(unlockAtMillis, previousSignMillis, requiredMinutes):
            DakaHaptics.warning()
            let prevIdx = slots.last(where: { $0.completed && $0.index < periodIndex })?.index
            cooldownGuardInfo = CooldownGuardInfo(
                slotName: slot.name,
                previousSignMillis: previousSignMillis,
                unlockAtMillis: unlockAtMillis,
                requiredMinutes: requiredMinutes,
                previousSlotIndex: prevIdx
            )

        case let .waitingPreviousSlot(previousSlotName):
            errorMessage = "请先完成「\(previousSlotName)」打卡确认"

        case let .waitingPeriodStart(periodName, startText):
            errorMessage = "尚未进入「\(periodName)」时段，请等到 \(startText) 后再打卡"

        case let .impossibleToday(previousSignMillis, requiredMinutes):
            let prevHm = CheckInRuleEngine.formatMillisHm(previousSignMillis)
            errorMessage = "上次打卡为 \(prevHm)，距今日截止已不足\(CheckInRuleEngine.formatDurationShort(requiredMinutes))；如上次记录时间偏晚，可点击上一条的「校准时间」修正"

        case let .pastWindow(periodName, rangeText):
            if ruleCfg.resolvedMode() == .periodInterval && !slot.impossibleToday {
                captchaBackdateBeforeMillis = slot.latestDeadlineMillis
                captchaPeriodIndex = periodIndex
                showCaptcha = true
            } else {
                errorMessage = "「\(periodName)」可打卡时间已过（\(rangeText)）"
            }
        }
    }

    func confirmPreSign() {
        guard preSignPeriodIndex >= 0 else { return }
        let idx = preSignPeriodIndex
        showPreSignConfirm = false
        preSignPeriodIndex = -1
        captchaBackdateBeforeMillis = nil
        captchaPeriodIndex = idx
        showCaptcha = true
    }

    func cancelPreSign() {
        showPreSignConfirm = false
        preSignPeriodIndex = -1
    }

    func cancelCaptcha() {
        showCaptcha = false
        captchaPeriodIndex = -1
        captchaBackdateBeforeMillis = nil
        isSubmittingSign = false
    }

    func confirmManualSign(periodIndex: Int, customSignTimeMillis: Int64? = nil) {
        guard !isSubmittingSign else { return }
        isSubmittingSign = true

        let result = manualSignManager.recordSign(periodIndex, customSignTimeMillis: customSignTimeMillis)
        switch result {
        case let .success(record):
            ReminderStateRepository.shared.markPeriodCompleted(periodIndex: record.periodIndex)
            AlarmManagerService.shared.stopAlarm(recordDismiss: false, periodIndex: record.periodIndex)
            if AlarmManagerService.shared.lastExternalLaunch?.periodIndex == record.periodIndex {
                AlarmManagerService.shared.clearExternalLaunch()
            }
            manualSignRecords = manualSignManager.getTodayRecords()
            signHistory = manualSignManager.getHistoryEntries(limit: 30)
            showCaptcha = false
            captchaPeriodIndex = -1
            captchaBackdateBeforeMillis = nil
            isSubmittingSign = false
            errorMessage = nil

            if checkInRuleConfig.effectiveMinIntervalMinutes() > 0,
               let nextUnlock = manualSignRecords
                .first(where: { !$0.completed && !$0.impossibleToday && !$0.missedWindow && $0.periodIndex > record.periodIndex })?
                .earliestAllowedSignMillis {
                let unlockHm = CheckInRuleEngine.formatMillisHm(nextUnlock)
                showToast("打卡确认成功 · 下次最早 \(unlockHm) 可打")
            } else {
                showToast("打卡确认成功")
            }

            Task {
                await NotificationScheduler.shared.cancelTodayNotificationsForPeriod(periodIndex: record.periodIndex)
                await NotificationScheduler.shared.rescheduleAll()
            }
        case let .failure(error):
            isSubmittingSign = false
            if case ManualSignManager.SignError.validationFailed = error {
                // 保持算术验证码窗口不关闭，方便用户直接修改 HH:mm 重试
                errorMessage = error.localizedDescription
            } else {
                showCaptcha = false
                captchaPeriodIndex = -1
                captchaBackdateBeforeMillis = nil
                errorMessage = error.localizedDescription
            }
        }
    }

    func dismissCooldownGuard() {
        cooldownGuardInfo = nil
    }

    func openCalibrateSignTime(periodIndex: Int) {
        cooldownGuardInfo = nil
        if let rec = manualSignRecords.first(where: { $0.periodIndex == periodIndex && $0.completed }) {
            calibratingRecord = rec
        }
    }

    func dismissCalibrateSignTime() {
        calibratingRecord = nil
    }

    func confirmCalibrateSignTime(periodIndex: Int, newSignTimeMillis: Int64) {
        let result = manualSignManager.updateCompletedSignTime(periodIndex, newSignTimeMillis: newSignTimeMillis)
        switch result {
        case .success:
            calibratingRecord = nil
            reloadAll()
            let hm = CheckInRuleEngine.formatMillisHm(newSignTimeMillis)
            showToast("已校准打卡时间为 \(hm)，后续提醒已重算")
            Task {
                await NotificationScheduler.shared.rescheduleAll()
            }
        case let .failure(err):
            errorMessage = err.localizedDescription
        }
    }

    // MARK: - 打卡规则与时间段设置

    func saveCheckInRuleConfig(_ config: CheckInRuleConfig, autoWidePeriodsIfDefault: Bool = false) {
        let clean = config.sanitized()
        settingsRepo.checkInRuleConfig = clean
        checkInRuleConfig = clean
        if autoWidePeriodsIfDefault && clean.resolvedMode() == .periodInterval {
            let currentPeriods = timePeriodSettings.getAllPeriods()
            if CheckInRuleConfig.isDefaultOrLegacyWidePeriods(currentPeriods) {
                timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
            }
        }
        reloadAll()
        showToast("已切换规则：\(clean.resolvedMode().displayName)")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func applyWideThreePeriodsPreset() {
        timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
        reloadAll()
        showToast("已套用早/中/晚极限时段（08:00-12:00 / 12:00-18:00 / 18:00-23:59）")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func editPeriod(_ period: TimePeriodSettings.PeriodConfig) {
        editingPeriod = period
    }

    func cancelEditPeriod() {
        editingPeriod = nil
    }

    func savePeriod(_ period: TimePeriodSettings.PeriodConfig) {
        let all = timePeriodSettings.getAllPeriods()
        if let staticErr = TimePeriodSettings.validatePeriodStatic(period) {
            errorMessage = staticErr
            return
        }
        if let overlapErr = TimePeriodSettings.validateNoOverlap(period, all: all) {
            errorMessage = overlapErr
            return
        }
        timePeriodSettings.savePeriod(period)
        editingPeriod = nil
        reloadAll()
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func resetPeriodsToDefault() {
        if checkInRuleConfig.resolvedMode() == .periodInterval {
            timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
        } else {
            timePeriodSettings.resetToDefault()
        }
        manualSignManager.resetNow()
        reloadAll()
        showToast("已重置时间段并清空今日记录")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func addPeriod() {
        let count = timePeriodSettings.getPeriodCount()
        if count >= TimePeriodSettings.MAX_PERIODS {
            errorMessage = "最多只能添加\(TimePeriodSettings.MAX_PERIODS)个时间段"
            return
        }
        guard let config = timePeriodSettings.createNewPeriodConfig() else {
            errorMessage = "没有可用的时间段，请调整现有时间"
            return
        }
        timePeriodSettings.addAndSavePeriod(config)
        reloadAll()
        if let saved = timePeriods.first(where: { $0.stableId == config.stableId }) {
            editingPeriod = saved
        }
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func deletePeriod(_ period: TimePeriodSettings.PeriodConfig) {
        timePeriodSettings.removePeriodAndReindex(targetIndex: period.index)
        reloadAll()
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    // MARK: - 临时日程提醒

    func addTempReminder(
        title: String,
        content: String,
        location: String,
        dateTime: Date,
        advanceMinutes: Int,
        repeatType: String,
        weeklyDays: [Int]
    ) {
        tempReminderStore.addReminder(
            title: title,
            content: content,
            location: location,
            dateTime: dateTime,
            advanceMinutes: advanceMinutes,
            repeatType: repeatType,
            weeklyDays: weeklyDays
        )
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func updateTempReminder(_ reminder: TemporaryReminder) {
        tempReminderStore.updateReminder(reminder)
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func completeTempReminder(id: String) {
        tempReminderStore.completeReminder(id: id)
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func snoozeTempReminder(id: String, minutes: Int = 10) {
        tempReminderStore.snoozeReminder(id: id, minutes: minutes)
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        showToast("已稍后\(minutes)分钟提醒")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func deleteTempReminder(id: String) {
        tempReminderStore.deleteReminder(id: id)
        tempReminders = tempReminderStore.getAll().sorted { $0.dateTime < $1.dateTime }
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    // MARK: - 家属通知（Server酱）

    func setGuardianEnabled(_ enabled: Bool) {
        settingsRepo.guardianEnabled = enabled
        guardianEnabled = enabled
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func saveGuardianInfo(name: String, sendKey: String) {
        settingsRepo.guardianName = name
        settingsRepo.guardianSendKey = sendKey
        guardianName = settingsRepo.guardianName
        guardianSendKey = settingsRepo.guardianSendKey
        showToast("家属通知配置已保存")
        Task {
            await NotificationScheduler.shared.rescheduleAll()
        }
    }

    func testGuardianNotification(sendKey: String, name: String) {
        guard !isTestingGuardian else { return }
        let trimmedKey = sendKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayName = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "用户" : name.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedKey.isEmpty {
            errorMessage = "请先填写 SendKey"
            return
        }
        saveGuardianInfo(name: name, sendKey: sendKey)
        isTestingGuardian = true
        Task {
            defer { isTestingGuardian = false }
            let result = await ServerChanApi.send(
                sendKey: trimmedKey,
                title: "测试通知：\(displayName)的打卡提醒已启用",
                desp: "这是一条测试消息，说明家属通知功能已配置成功。"
            )
            switch result {
            case .success:
                let note = "\(DateUtils.nowDateTimeString()) 测试发送成功"
                settingsRepo.lastGuardianPushSummary = note
                lastGuardianPushSummary = note
                showToast("测试通知发送成功，请查看家属微信")
            case let .failure(err):
                let note = "\(DateUtils.nowDateTimeString()) 测试失败 · \(err.localizedDescription)"
                settingsRepo.lastGuardianPushSummary = note
                lastGuardianPushSummary = note
                errorMessage = "发送失败: \(err.localizedDescription)"
            }
        }
    }

    // MARK: - 自定义提醒铃声

    func importCustomAlarmSound(from sourceURL: URL) {
        AlarmManagerService.shared.stopPreviewAlarmSound()
        let accessed = sourceURL.startAccessingSecurityScopedResource()
        defer {
            if accessed { sourceURL.stopAccessingSecurityScopedResource() }
        }

        let displayName = sourceURL.lastPathComponent
        let ext = sourceURL.pathExtension.isEmpty ? "mp3" : sourceURL.pathExtension.lowercased()
        let targetFileName = "custom_alarm.\(ext)"
        let destURL = SettingsRepository.customAlarmDirectory().appendingPathComponent(targetFileName)
        let tempURL = SettingsRepository.customAlarmDirectory().appendingPathComponent("tmp_verify.\(ext)")

        do {
            if FileManager.default.fileExists(atPath: tempURL.path) {
                try FileManager.default.removeItem(at: tempURL)
            }
            try FileManager.default.copyItem(at: sourceURL, to: tempURL)

            // 预检文件是否可由 AVAudioPlayer 解码，避免导入损坏或不支持的格式导致到点无声
            _ = try AVAudioPlayer(contentsOf: tempURL)

            let oldFile = settingsRepo.alarmSoundFileName
            if !oldFile.isEmpty && oldFile != targetFileName {
                let oldURL = SettingsRepository.customAlarmDirectory().appendingPathComponent(oldFile)
                try? FileManager.default.removeItem(at: oldURL)
            }
            if FileManager.default.fileExists(atPath: destURL.path) {
                try FileManager.default.removeItem(at: destURL)
            }
            try FileManager.default.moveItem(at: tempURL, to: destURL)

            settingsRepo.saveCustomAlarmSound(localFileName: targetFileName, displayName: displayName)
            alarmSoundFileName = settingsRepo.alarmSoundFileName
            alarmSoundName = settingsRepo.alarmSoundDisplayName
            showToast("提醒铃声已设置为：\(alarmSoundName)")
        } catch {
            try? FileManager.default.removeItem(at: tempURL)
            errorMessage = "导入音频文件失败或格式不受支持：\(error.localizedDescription)"
        }
    }

    func clearAlarmSound() {
        AlarmManagerService.shared.stopPreviewAlarmSound()
        settingsRepo.clearAlarmSound()
        alarmSoundFileName = ""
        alarmSoundName = ""
        showToast("已恢复默认提醒铃声")
    }
}
