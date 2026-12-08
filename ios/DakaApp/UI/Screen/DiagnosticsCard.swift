import SwiftUI
import UIKit

/// 运行诊断与一键自测卡片（支持默认折叠或展开展示）
struct DiagnosticsCardView: View {
    @ObservedObject var viewModel: DakaViewModel
    @ObservedObject var alarmService: AlarmManagerService
    let defaultExpanded: Bool
    var onBeforeFullScreenAlarm: (() -> Void)? = nil

    @State private var isExpanded: Bool
    @State private var tickCounter: Int = 0
    @State private var snapshot: DiagnosticsStore.Snapshot = DiagnosticsStore.shared.getSnapshot()
    @State private var currentTimeText: String = "无"
    @State private var periodsText: String = "无"
    @State private var currentPeriodText: String = "无"
    @State private var activeSessionText: String = "无"
    @State private var currentPeriodStateText: String = "无"

    init(
        viewModel: DakaViewModel,
        alarmService: AlarmManagerService,
        defaultExpanded: Bool = false,
        onBeforeFullScreenAlarm: (() -> Void)? = nil
    ) {
        self.viewModel = viewModel
        self.alarmService = alarmService
        self.defaultExpanded = defaultExpanded
        self.onBeforeFullScreenAlarm = onBeforeFullScreenAlarm
        _isExpanded = State(initialValue: defaultExpanded)
    }

    private let refreshTimer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
            VStack(alignment: .leading, spacing: 6) {
                Button {
                    DakaHaptics.light()
                    withAnimation(.easeInOut(duration: 0.2)) {
                        isExpanded.toggle()
                    }
                    if isExpanded {
                        refreshDiagnostics()
                    }
                } label: {
                    HStack(spacing: 8) {
                        Text("诊断信息")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundColor(DakaColors.onSurface)

                        if let badge = capabilityBadgeText {
                            let badgeColors = capabilityBadgeColors(for: badge)
                            Text(badge)
                                .font(.system(size: 11, weight: .bold))
                                .foregroundColor(badgeColors.fg)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(
                                    Capsule().fill(badgeColors.bg)
                                )
                        }

                        Spacer()

                        HStack(spacing: 4) {
                            Text(isExpanded ? "收起" : "展开自测")
                                .font(.system(size: 12, weight: .medium))
                            Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                .font(.system(size: 11, weight: .semibold))
                        }
                        .foregroundColor(DakaColors.primary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                if !isExpanded {
                    VStack(alignment: .leading, spacing: 3) {
                        diagLine("调度队列: \(compactWorkerSummary)")
                        diagLine("媒体音量: \(alarmService.outputVolumePercent)% | 当前时段: \(currentPeriodText)")
                    }
                    .padding(.top, 2)
                } else {
                    VStack(alignment: .leading, spacing: 4) {
                        Group {
                            diagLine("定时通知触发: \(snapshot.alarmReceiverTime) (period=\(snapshot.alarmReceiverPeriod))")
                            diagLine("闹钟判定: \(snapshot.alarmDecision)")
                            diagLine("闹钟启动: \(snapshot.alarmServiceStart)")
                            diagLine("闹钟停止: \(snapshot.alarmServiceStop)")
                            diagLine("后台任务检查: \(snapshot.jobCheckTime) / \(snapshot.jobDecision)")
                            diagLine("巡检检查: \(snapshot.workerCheckTime) / \(snapshot.workerDecision)")
                            diagLine("自测时间: \(snapshot.selfTestTime) / \(snapshot.selfTestNote)")
                            diagLine("通知权限: \(snapshot.exactAlarmPermission)")
                            diagLine("锁屏横幅能力: \(snapshot.fullScreenPermission)")
                            diagLine("通知声音能力: \(snapshot.overlayPermission)")
                        }

                        Group {
                            diagLine("媒体音量: \(alarmService.outputVolumePercent)% | 低电量模式: \(viewModel.isLowPowerModeEnabled ? "已开启" : "未开启")")
                            diagLine("提醒能力等级: \(snapshot.capabilityStatus)")
                            diagLine("补提醒调度: \(snapshot.followUpSchedule)")
                            diagLine("闹钟调度: \(snapshot.exactAlarmSchedule)")
                            diagLine("通知队列: \(snapshot.workerSchedule)")
                            diagLine("构建信息: v\(AppConstants.APP_VERSION) (\(AppConstants.APP_BUILD)) iOS")
                            diagLine("当前时间: \(currentTimeText)")
                            diagLine("当前时段: \(currentPeriodText)")
                            diagLine("激活会话: \(activeSessionText)")
                            diagLine("当前时段状态: \(currentPeriodStateText)")
                            diagLine("时段配置: \(periodsText)")
                        }

                        Group {
                            diagLine("弹窗检测: \(snapshot.popupResult)")
                            diagLine("强提醒页面: \(snapshot.alarmActivityTime)")
                            diagLine("闹钟启动时间: \(snapshot.alarmStartTime)")
                            diagLine("弹窗关闭时间: \(snapshot.alarmDismissTime)")
                            diagLine("锁定倒计时: \(snapshot.lockRemaining)")
                            diagLine("临时提醒调度: \(snapshot.tempReminderSchedule)")
                            diagLine("临时提醒触发: \(snapshot.tempReminderFire)")
                        }

                        VStack(alignment: .leading, spacing: 8) {
                            diagActionButton("一键生成诊断报告") {
                                UIPasteboard.general.string = buildReport()
                                DakaHaptics.success()
                                viewModel.showToast("诊断报告已复制")
                            }

                    diagActionButton("一键自测(闹钟链路)") {
                        let now = Date()
                        if let current = ManualSignManager.shared.getActiveSlotForReminder(at: now) {
                            DiagnosticsStore.shared.recordSelfTest("自测：触发补提醒链路 period=\(current.index)")
                            Task {
                                await NotificationScheduler.shared.checkAndNotifyPeriod(
                                    periodIndex: current.index,
                                    source: "SelfTest",
                                    bypassCooldown: false
                                )
                            }
                            viewModel.showToast("已触发自测（补提醒链路）")
                        } else {
                            DiagnosticsStore.shared.recordSelfTest("自测：当前不在可打卡时段或冷却中，未触发正式闹钟")
                            viewModel.showToast("当前不在有效可打时段，请用「强提醒弹窗」自测")
                        }
                        refreshDiagnostics()
                    }

                    diagActionButton("一键自测(强提醒弹窗)") {
                        DiagnosticsStore.shared.recordSelfTest("自测：直接触发强提醒弹窗")
                        onBeforeFullScreenAlarm?()
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                            AlarmManagerService.shared.startAlarm(
                                title: "打卡提醒自测",
                                message: "如果看到这个页面并听到铃声，说明强提醒链路可用"
                            )
                        }
                        refreshDiagnostics()
                    }

                    diagActionButton("一键重新调度精确闹钟") {
                        Task {
                            _ = await ReminderCapability.detect()
                            await NotificationScheduler.shared.rescheduleAll()
                            refreshDiagnostics()
                            viewModel.showToast("已重新调度精确闹钟")
                        }
                    }

                    diagActionButton("一键自测(后台巡检)") {
                        DiagnosticsStore.shared.recordSelfTest("自测：触发一次性后台巡检")
                        Task {
                            let result = await NotificationScheduler.shared.performPeriodicInspection(source: "ManualInspect")
                            DiagnosticsStore.shared.recordSelfTest(result)
                            refreshDiagnostics()
                            viewModel.showToast(result)
                        }
                    }

                    diagActionButton("一键自测(临时提醒)") {
                        let oneMinLater = Date().addingTimeInterval(60)
                        DiagnosticsStore.shared.recordSelfTest("自测：触发临时提醒(1分钟后)")
                        viewModel.addTempReminder(
                            title: "临时提醒自测",
                            content: "这是一次临时提醒自测",
                            location: "",
                            dateTime: oneMinLater,
                            advanceMinutes: 0,
                            repeatType: TemporaryReminder.REPEAT_ONCE,
                            weeklyDays: []
                        )
                        refreshDiagnostics()
                        viewModel.showToast("已设置临时提醒自测(1分钟后)")
                    }
                        }
                        .padding(.top, 8)
                    }
                    .padding(.top, 4)
                }
            }
            .padding(16)
        }
        .onAppear { refreshDiagnostics() }
        .onReceive(refreshTimer) { _ in
            tickCounter += 1
            // 折叠时降频至每 5 秒刷新一次，降低真机主线程与电量开销
            if isExpanded || tickCounter % 5 == 0 {
                refreshDiagnostics()
            }
        }
    }

    private var capabilityBadgeText: String? {
        let source = viewModel.capabilitySummary.isEmpty ? snapshot.capabilityStatus : viewModel.capabilitySummary
        if source.contains("A+") { return "A+" }
        if source.contains("A ·") { return "A" }
        if source.contains("B ·") { return "B" }
        if source.contains("C ·") { return "C" }
        if source.contains("D ·") { return "D" }
        return nil
    }

    private func capabilityBadgeColors(for badge: String) -> (bg: Color, fg: Color) {
        switch badge {
        case "A+", "A":
            return (DakaColors.primaryContainer, DakaColors.onPrimaryContainer)
        case "D":
            return (DakaColors.errorContainer, DakaColors.onErrorContainer)
        default:
            return (DakaColors.tertiaryContainer, DakaColors.onTertiaryContainer)
        }
    }

    private var compactWorkerSummary: String {
        let raw = snapshot.workerSchedule
        if let range = raw.range(of: " · ") {
            return String(raw[range.upperBound...])
        }
        return raw
    }

    private func diagLine(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 12))
            .foregroundColor(DakaColors.onSurface)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func diagActionButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 12, weight: .semibold))
        }
        .buttonStyle(PrimaryButtonStyle())
    }

    private func refreshDiagnostics() {
        let now = Date()
        snapshot = DiagnosticsStore.shared.getSnapshot()
        currentTimeText = DateUtils.clockFormatter.string(from: now)
        let slots = ManualSignManager.shared.resolveTodaySlots(now: now)
        periodsText = slots.isEmpty
            ? "无"
            : slots.map { "\($0.index):\($0.name) \($0.effectiveTimeRange())" }.joined(separator: " | ")
        if let current = slots.first(where: { $0.isActiveForReminder(nowMillis: DateUtils.millis(now)) }) {
            currentPeriodText = "\(current.index):\(current.name)"
            currentPeriodStateText = ReminderStateRepository.shared.getPeriodStateSummary(periodIndex: current.index)
        } else {
            currentPeriodText = "无"
            currentPeriodStateText = "无"
        }
        activeSessionText = ReminderStateRepository.shared.getActiveSessionSummary()
    }

    private func buildReport() -> String {
        let s = snapshot
        return [
            "=== 诊断报告 ===",
            "定时通知触发: \(s.alarmReceiverTime) (period=\(s.alarmReceiverPeriod))",
            "闹钟判定: \(s.alarmDecision)",
            "闹钟启动: \(s.alarmServiceStart)",
            "闹钟停止: \(s.alarmServiceStop)",
            "后台任务检查: \(s.jobCheckTime) / \(s.jobDecision)",
            "巡检检查: \(s.workerCheckTime) / \(s.workerDecision)",
            "自测时间: \(s.selfTestTime) / \(s.selfTestNote)",
            "通知权限: \(s.exactAlarmPermission)",
            "锁屏横幅能力: \(s.fullScreenPermission)",
            "通知声音能力: \(s.overlayPermission)",
            "媒体音量: \(alarmService.outputVolumePercent)%",
            "低电量模式: \(viewModel.isLowPowerModeEnabled ? "已开启" : "未开启")",
            "提醒能力等级: \(s.capabilityStatus)",
            "补提醒调度: \(s.followUpSchedule)",
            "闹钟调度: \(s.exactAlarmSchedule)",
            "通知队列: \(s.workerSchedule)",
            "构建信息: v\(AppConstants.APP_VERSION) (\(AppConstants.APP_BUILD)) iOS",
            "当前时间: \(currentTimeText)",
            "当前时段: \(currentPeriodText)",
            "激活会话: \(activeSessionText)",
            "当前时段状态: \(currentPeriodStateText)",
            "时段配置: \(periodsText)",
            "弹窗检测: \(s.popupResult)",
            "强提醒页面: \(s.alarmActivityTime)",
            "闹钟启动时间: \(s.alarmStartTime)",
            "弹窗关闭时间: \(s.alarmDismissTime)",
            "锁定倒计时: \(s.lockRemaining)",
            "临时提醒调度: \(s.tempReminderSchedule)",
            "临时提醒触发: \(s.tempReminderFire)"
        ].joined(separator: "\n")
    }
}
