import SwiftUI

/// 首页视图（聚焦防漏闭环：实时风险预警、今日打卡、近期日程、本地30天留痕、按需打开防漏体检）
struct HomeScreen: View {
    @ObservedObject var viewModel: DakaViewModel
    @ObservedObject var alarmService: AlarmManagerService
    let onOpenPermissionSetup: () -> Void
    let onOpenSettingsTab: () -> Void

    @State private var currentDate: Date = Date()
    @State private var currentDayKey: String = DateUtils.todayString()
    @State private var currentMinuteKey: Int = -1
    @State private var showDiagnosticsSheet: Bool = false
    @State private var showHistorySheet: Bool = false

    private let clockTimer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        let manualCompletedCount = viewModel.manualSignRecords.filter(\.completed).count
        let displayPeriods = viewModel.timePeriods.isEmpty ? TimePeriodSettings.DEFAULT_PERIODS : viewModel.timePeriods
        let totalSlotCount = viewModel.manualSignRecords.isEmpty ? displayPeriods.count : viewModel.manualSignRecords.count
        let completedIndices = Set(viewModel.manualSignRecords.filter(\.completed).map(\.periodIndex))
        let allCompletedToday = totalSlotCount > 0 && manualCompletedCount >= totalSlotCount
        let upcomingSchedules = upcomingWeekSchedules(now: currentDate)

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                // 1. 顶部状态栏：标题 + 实时时间 + 体检徽标 + 历史记录入口
                HStack(alignment: .center, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("打卡提醒")
                            .font(.system(size: 20, weight: .bold))
                            .foregroundColor(DakaColors.onSurface)
                        Text("每\(viewModel.checkIntervalMinutes)分钟防漏检查 · 纯本地存储")
                            .font(.system(size: 11))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                    }

                    Spacer()

                    VStack(alignment: .trailing, spacing: 4) {
                        Text(DateUtils.clockFormatter.string(from: currentDate))
                            .font(.system(size: 16, weight: .bold).monospacedDigit())
                            .foregroundColor(DakaColors.onPrimaryContainer)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(DakaColors.primaryContainer)
                            )

                        if !allCompletedToday {
                            let nextText = ReminderCountdown.calculateNextReminderText(
                                currentDate: currentDate,
                                allCount: totalSlotCount,
                                signCount: manualCompletedCount,
                                records: viewModel.manualSignRecords,
                                checkIntervalMinutes: viewModel.checkIntervalMinutes
                            )
                            Text("下次提醒: \(nextText)")
                                .font(.system(size: 10))
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }
                    }
                }

                // 快捷状态行：防漏状态体检入口 + 近30天打卡记录入口
                HStack(spacing: 8) {
                    Button {
                        DakaHaptics.light()
                        showDiagnosticsSheet = true
                    } label: {
                        let status = shieldBadgeInfo
                        HStack(spacing: 6) {
                            Image(systemName: status.icon)
                                .font(.system(size: 12, weight: .semibold))
                            Text(status.title)
                                .font(.system(size: 12, weight: .semibold))
                            Image(systemName: "chevron.right")
                                .font(.system(size: 10, weight: .semibold))
                        }
                        .foregroundColor(status.fg)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Capsule().fill(status.bg))
                    }
                    .buttonStyle(.plain)

                    Button {
                        DakaHaptics.light()
                        showHistorySheet = true
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "calendar.badge.clock")
                                .font(.system(size: 12, weight: .semibold))
                            Text("近30天记录")
                                .font(.system(size: 12, weight: .semibold))
                        }
                        .foregroundColor(DakaColors.onSurface)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Capsule().fill(DakaColors.surfaceVariant))
                    }
                    .buttonStyle(.plain)

                    Spacer()
                }

                // 2. 动态风险预警区（全正常时完全不占空间）
                if let returnBanner = activeReturnConfirmationContext(now: currentDate, completedIndices: completedIndices) {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.primaryContainer) {
                        HStack(spacing: 10) {
                            Image(systemName: "arrow.uturn.left.circle.fill")
                                .font(.system(size: 20))
                                .foregroundColor(DakaColors.primary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("刚从「\(returnBanner.platformName)」返回")
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundColor(DakaColors.onPrimaryContainer)
                                Text("已完成「\(returnBanner.periodName)」官方打卡？点右侧立即验证确认")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onPrimaryContainer.opacity(0.88))
                            }
                            Spacer()
                            Button {
                                DakaHaptics.light()
                                viewModel.requestManualSign(periodIndex: returnBanner.periodIndex)
                            } label: {
                                Text("去确认")
                                    .font(.system(size: 12, weight: .semibold))
                            }
                            .buttonStyle(PrimaryButtonStyle())

                            Button {
                                alarmService.clearExternalLaunch()
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(DakaColors.onPrimaryContainer.opacity(0.7))
                                    .padding(4)
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(12)
                    }
                }

                if viewModel.remindersEnabled && alarmService.shouldWarnLowVolume {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.errorContainer) {
                        HStack(spacing: 10) {
                            Image(systemName: "speaker.slash.fill")
                                .font(.system(size: 18))
                                .foregroundColor(DakaColors.error)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("媒体音量过低（当前 \(alarmService.outputVolumePercent)%）")
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundColor(DakaColors.onErrorContainer)
                                Text("请按手机侧边「音量+」调高媒体音量，避免到点听不到应用内铃声。")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onErrorContainer.opacity(0.9))
                            }
                        }
                        .padding(12)
                    }
                }

                if viewModel.remindersEnabled && viewModel.isLowPowerModeEnabled {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.tertiaryContainer) {
                        HStack(spacing: 10) {
                            Image(systemName: "battery.25")
                                .font(.system(size: 18))
                                .foregroundColor(DakaColors.tertiary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("已开启系统「低电量模式」")
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundColor(DakaColors.onTertiaryContainer)
                                Text("低电量模式会挂起后台刷新，可能影响结束前 15 分钟家属通知，建议关闭。")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onTertiaryContainer.opacity(0.9))
                            }
                        }
                        .padding(12)
                    }
                }

                if viewModel.remindersEnabled && !viewModel.missingPermissions.isEmpty {
                    Button {
                        DakaHaptics.light()
                        onOpenPermissionSetup()
                    } label: {
                        M3Card(cornerRadius: 12, backgroundColor: DakaColors.errorContainer) {
                            HStack(spacing: 10) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .font(.system(size: 16))
                                    .foregroundColor(DakaColors.error)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("防漏权限待完善：\(viewModel.missingPermissions.joined(separator: "、"))")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundColor(DakaColors.onErrorContainer)
                                    Text("点击立即配置，保障锁屏与后台准时响铃")
                                        .font(.system(size: 11))
                                        .foregroundColor(DakaColors.onErrorContainer.opacity(0.88))
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(DakaColors.onErrorContainer)
                            }
                            .padding(12)
                        }
                    }
                    .buttonStyle(.plain)
                }

                if !viewModel.remindersEnabled {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.errorContainer) {
                        HStack(spacing: 10) {
                            Image(systemName: "bell.slash.fill")
                                .font(.system(size: 16))
                                .foregroundColor(DakaColors.error)
                            Text("提醒总开关已关闭，到点不会响铃，请在设置中重新开启。")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(DakaColors.onErrorContainer)
                        }
                        .padding(12)
                    }
                }

                // 3. 全部完成安心提示卡
                if allCompletedToday {
                    let tomorrowStartText: String = {
                        if viewModel.checkInRuleConfig.resolvedMode() == .flexibleQuota {
                            return String(format: "%02d:%02d", viewModel.checkInRuleConfig.dayStartHour, viewModel.checkInRuleConfig.dayStartMinute)
                        }
                        return displayPeriods.first?.getStartTime() ?? "08:00"
                    }()
                    M3Card(cornerRadius: 14, backgroundColor: DakaColors.primaryContainer) {
                        HStack(spacing: 12) {
                            Image(systemName: "checkmark.seal.fill")
                                .font(.system(size: 28))
                                .foregroundColor(DakaColors.primary)
                            VStack(alignment: .leading, spacing: 3) {
                                Text("今日 \(manualCompletedCount)/\(totalSlotCount) 次打卡已全部确认")
                                    .font(.system(size: 15, weight: .bold))
                                    .foregroundColor(DakaColors.onPrimaryContainer)
                                Text("明日 \(tomorrowStartText) 继续准时守护，放心休息")
                                    .font(.system(size: 12))
                                    .foregroundColor(DakaColors.onPrimaryContainer.opacity(0.85))
                            }
                            Spacer()
                        }
                        .padding(14)
                    }
                }

                // 4. 今日打卡卡片（整合原「手动打卡」与时段状态，支持防早打冷却、极限倒推、过点补记与时间校准）
                ManualSignSectionView(
                    records: viewModel.manualSignRecords,
                    totalCount: manualCompletedCount,
                    currentDate: currentDate,
                    ruleConfig: viewModel.checkInRuleConfig,
                    selectedSignApp: viewModel.selectedSignApp,
                    onSignRequest: { periodIndex in
                        DakaHaptics.light()
                        viewModel.requestManualSign(periodIndex: periodIndex)
                    },
                    onLaunchPlatform: { periodIndex in
                        DakaHaptics.light()
                        viewModel.launchSelectedSignPlatform(forPeriodIndex: periodIndex)
                    },
                    onCalibrateTime: { periodIndex in
                        DakaHaptics.light()
                        viewModel.openCalibrateSignTime(periodIndex: periodIndex)
                    }
                )

                // 5. 近期日程卡片（让电话报告 / 实地报到等高后果日程在首页直接可见）
                UpcomingScheduleHomeCardView(
                    schedules: upcomingSchedules,
                    now: currentDate,
                    onComplete: { id in
                        DakaHaptics.success()
                        viewModel.completeTempReminder(id: id)
                    },
                    onManageAll: {
                        DakaHaptics.light()
                        onOpenSettingsTab()
                    }
                )

                // 6. 活跃中的 10 秒测试倒计时条（仅测试进行中时常驻首页方便随时取消）
                if viewModel.testCountdown > 0 {
                    Button {
                        DakaHaptics.medium()
                        viewModel.startTenSecondTest()
                    } label: {
                        HStack(spacing: 8) {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 16, weight: .semibold))
                            Text("\(viewModel.testCountdown)秒后提醒（点击取消测试）")
                                .font(.system(size: 15, weight: .semibold).monospacedDigit())
                        }
                        .foregroundColor(DakaColors.onTertiaryContainer)
                        .frame(maxWidth: .infinity)
                        .frame(height: 50)
                        .background(
                            RoundedRectangle(cornerRadius: 25, style: .continuous)
                                .fill(DakaColors.tertiaryContainer)
                        )
                    }
                }

                // 7. 底部轻量防漏体检与自测入口（点击展开全部 27 项诊断 + 6 个自测 + 10 秒测试）
                Button {
                    DakaHaptics.light()
                    showDiagnosticsSheet = true
                } label: {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
                        HStack(spacing: 10) {
                            Image(systemName: "stethoscope")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundColor(DakaColors.primary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("防漏体检与 10 秒响铃测试")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(DakaColors.onSurface)
                                Text("查看 27 项运行诊断、通知队列与一键强提醒自测")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onSurfaceVariant)
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }
                        .padding(14)
                    }
                }
                .buttonStyle(.plain)
            }
            .padding(16)
            .padding(.bottom, 32)
        }
        .scrollDismissesKeyboard(.interactively)
        .refreshable {
            DakaHaptics.light()
            await viewModel.refreshCapabilityAndSchedule()
            viewModel.showToast("已刷新提醒状态与调度队列")
        }
        .background(DakaColors.background.ignoresSafeArea())
        .onReceive(clockTimer) { now in
            currentDate = now
            let todayKey = DateUtils.todayString(from: now)
            if todayKey != currentDayKey {
                currentDayKey = todayKey
                Task {
                    await viewModel.refreshCapabilityAndSchedule()
                }
            } else {
                let hm = DateUtils.hourMinute(from: now)
                let minKey = hm.hour * 60 + hm.minute
                if minKey != currentMinuteKey {
                    currentMinuteKey = minKey
                    viewModel.reloadTodayRecordsOnly()
                }
            }
        }
        .sheet(isPresented: $showDiagnosticsSheet) {
            DiagnosticsAndTestSheetView(
                viewModel: viewModel,
                alarmService: alarmService,
                onDismiss: { showDiagnosticsSheet = false }
            )
        }
        .sheet(isPresented: $showHistorySheet) {
            SignHistorySheetView(
                entries: viewModel.signHistory,
                onDismiss: { showHistorySheet = false }
            )
        }
        .onChange(of: alarmService.activeAlarm != nil) { isActive in
            if isActive {
                showDiagnosticsSheet = false
                showHistorySheet = false
            }
        }
    }

    private var shieldBadgeInfo: (icon: String, title: String, bg: Color, fg: Color) {
        if !viewModel.remindersEnabled {
            return ("bell.slash.fill", "提醒已关闭", DakaColors.errorContainer, DakaColors.onErrorContainer)
        }
        let hasRisk = !viewModel.missingPermissions.isEmpty || alarmService.shouldWarnLowVolume || viewModel.isLowPowerModeEnabled
        let grade = viewModel.capabilitySnapshot?.level ?? "检测中"
        if hasRisk || grade == "D" {
            return ("exclamationmark.shield.fill", "防漏 \(grade) · 有风险", DakaColors.errorContainer, DakaColors.onErrorContainer)
        }
        if grade == "A+" || grade == "A" {
            return ("checkmark.shield.fill", "防漏 \(grade) · 守护中", DakaColors.primaryContainer, DakaColors.onPrimaryContainer)
        }
        return ("shield.lefthalf.filled", "防漏 \(grade)", DakaColors.tertiaryContainer, DakaColors.onTertiaryContainer)
    }

    private struct ReturnBannerInfo {
        let periodIndex: Int
        let periodName: String
        let platformName: String
    }

    private func activeReturnConfirmationContext(now: Date, completedIndices: Set<Int>) -> ReturnBannerInfo? {
        guard let ctx = alarmService.lastExternalLaunch else { return nil }
        guard now.timeIntervalSince(ctx.launchedAt) <= 600 else { return nil }
        guard !completedIndices.contains(ctx.periodIndex) else { return nil }
        let periodName = viewModel.manualSignRecords.first(where: { $0.periodIndex == ctx.periodIndex })?.periodName
            ?? viewModel.timePeriods.first(where: { $0.index == ctx.periodIndex })?.name
            ?? "当前时段"
        return ReturnBannerInfo(
            periodIndex: ctx.periodIndex,
            periodName: periodName,
            platformName: ctx.platformName
        )
    }

    private func upcomingWeekSchedules(now: Date) -> [TemporaryReminder] {
        let horizon = now.addingTimeInterval(7 * 24 * 3600)
        return viewModel.tempReminders.filter { rem in
            if rem.state == TemporaryReminder.STATE_COMPLETED || rem.state == TemporaryReminder.STATE_MISSED {
                return false
            }
            if rem.isAlerting() || rem.isSnoozed() { return true }
            let evt = rem.eventDate()
            return evt >= now.addingTimeInterval(-3600) && evt <= horizon
        }.sorted { $0.eventDate() < $1.eventDate() }
    }
}

/// 首页近期日程卡片（直接暴露近 7 天的电话报告/实地报到等日程）
private struct UpcomingScheduleHomeCardView: View {
    let schedules: [TemporaryReminder]
    let now: Date
    let onComplete: (String) -> Void
    let onManageAll: () -> Void

    var body: some View {
        M3Card(cornerRadius: 12) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    HStack(spacing: 6) {
                        Image(systemName: "calendar.badge.exclamationmark")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(DakaColors.primary)
                        Text("近期日程（7天内）")
                            .font(.system(size: 15, weight: .bold))
                            .foregroundColor(DakaColors.onSurface)
                    }
                    Spacer()
                    Button("管理全部", action: onManageAll)
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(DakaColors.primary)
                }

                if schedules.isEmpty {
                    Text("未来 7 天暂无待办日程（如电话报告、实地报到），可在设置中新增。")
                        .font(.system(size: 12))
                        .foregroundColor(DakaColors.onSurfaceVariant)
                } else {
                    ForEach(schedules.prefix(4)) { item in
                        let evt = item.eventDate()
                        let isUrgent = item.isAlerting() || DateUtils.todayString(from: evt) == DateUtils.todayString(from: now)
                        M3Card(cornerRadius: 10, backgroundColor: isUrgent ? DakaColors.tertiaryContainer : DakaColors.surfaceVariant) {
                            HStack(alignment: .center, spacing: 10) {
                                VStack(alignment: .leading, spacing: 3) {
                                    HStack(spacing: 6) {
                                        Text(item.title)
                                            .font(.system(size: 14, weight: .bold))
                                            .foregroundColor(DakaColors.onSurface)
                                        if DateUtils.todayString(from: evt) == DateUtils.todayString(from: now) {
                                            Text("今天")
                                                .font(.system(size: 10, weight: .bold))
                                                .foregroundColor(DakaColors.onTertiary)
                                                .padding(.horizontal, 6)
                                                .padding(.vertical, 2)
                                                .background(RoundedRectangle(cornerRadius: 4).fill(DakaColors.tertiary))
                                        }
                                    }

                                    Text("\(DateUtils.monthDayTimeFormatter.string(from: evt)) · \(item.getDisplayRepeatText()) · 提前\(item.advanceMinutes)分")
                                        .font(.system(size: 11))
                                        .foregroundColor(DakaColors.onSurfaceVariant)

                                    if !item.location.trimmingCharacters(in: .whitespaces).isEmpty {
                                        Text("地点：\(item.location)")
                                            .font(.system(size: 11))
                                            .foregroundColor(DakaColors.onSurfaceVariant)
                                    }
                                }
                                Spacer()
                                Button {
                                    onComplete(item.id)
                                } label: {
                                    Text(item.isWeekly() ? "完成本次" : "完成")
                                        .font(.system(size: 12, weight: .semibold))
                                }
                                .buttonStyle(OutlinedM3ButtonStyle())
                            }
                            .padding(12)
                        }
                    }
                }
            }
            .padding(16)
        }
    }
}

/// 纯本地近 30 天打卡历史记录页（消除“昨天到底打没打”的焦虑）
private struct SignHistorySheetView: View {
    let entries: [ManualSignManager.DailyHistoryEntry]
    let onDismiss: () -> Void

    var body: some View {
        let todayStr = DateUtils.todayString()
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
                        HStack(spacing: 8) {
                            Image(systemName: "lock.shield.fill")
                                .foregroundColor(DakaColors.primary)
                            Text("仅保存在本机最近 30 天，不上传任何服务器，方便随时自查核对。")
                                .font(.system(size: 12))
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }
                        .padding(12)
                    }

                    if entries.isEmpty {
                        Text("暂无打卡记录")
                            .font(.system(size: 14))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                            .padding(.top, 20)
                    } else {
                        ForEach(entries) { day in
                            M3Card(cornerRadius: 14) {
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack {
                                        Text(day.date == todayStr ? "\(day.date)（今天）" : day.date)
                                            .font(.system(size: 15, weight: .bold))
                                            .foregroundColor(DakaColors.onSurface)
                                        Spacer()
                                        Text("\(day.completedCount) / \(day.totalCount)")
                                            .font(.system(size: 13, weight: .bold).monospacedDigit())
                                            .foregroundColor(day.isAllCompleted ? DakaColors.primary : DakaColors.error)
                                            .padding(.horizontal, 8)
                                            .padding(.vertical, 3)
                                            .background(
                                                Capsule().fill(day.isAllCompleted ? DakaColors.primaryContainer : DakaColors.errorContainer)
                                            )
                                    }

                                    Divider()

                                    ForEach(day.items) { item in
                                        HStack {
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(item.periodName)
                                                    .font(.system(size: 14, weight: .medium))
                                                    .foregroundColor(DakaColors.onSurface)
                                                Text(item.timeRange)
                                                    .font(.system(size: 11).monospacedDigit())
                                                    .foregroundColor(DakaColors.onSurfaceVariant)
                                            }
                                            Spacer()
                                            if item.completed, let ts = item.signTime {
                                                HStack(spacing: 4) {
                                                    Image(systemName: "checkmark.circle.fill")
                                                        .font(.system(size: 13))
                                                    Text(DateUtils.clockFormatter.string(from: DateUtils.dateFromMillis(ts)))
                                                        .font(.system(size: 12, weight: .semibold).monospacedDigit())
                                                }
                                                .foregroundColor(DakaColors.primary)
                                            } else {
                                                Text(day.date == todayStr ? "待确认" : "未记录")
                                                    .font(.system(size: 12, weight: .medium))
                                                    .foregroundColor(day.date == todayStr ? DakaColors.onSurfaceVariant : DakaColors.error)
                                            }
                                        }
                                        .padding(.vertical, 2)
                                    }
                                }
                                .padding(14)
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(DakaColors.background.ignoresSafeArea())
            .navigationTitle("近 30 天打卡记录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("关闭", action: onDismiss)
                }
            }
        }
    }
}

/// 防漏体检与全量诊断自测弹窗（容纳完整 27 项诊断 + 6 个自测 + 10 秒响铃测试）
private struct DiagnosticsAndTestSheetView: View {
    @ObservedObject var viewModel: DakaViewModel
    @ObservedObject var alarmService: AlarmManagerService
    let onDismiss: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    // 10秒响铃测试按钮（息屏可测 AlarmKit + 通知）
                    let isCounting = viewModel.testCountdown > 0
                    let isEnabled = viewModel.remindersEnabled
                    M3Card(cornerRadius: 14) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("10 秒实机响铃自测")
                                .font(.system(size: 15, weight: .bold))
                                .foregroundColor(DakaColors.onSurface)
                            Text("点击后可立即按电源键锁屏，验证 10 秒后系统闹钟与铃声能否正常突破静音响起。")
                                .font(.system(size: 12))
                                .foregroundColor(DakaColors.onSurfaceVariant)

                            Button {
                                DakaHaptics.medium()
                                let wasCounting = viewModel.testCountdown > 0
                                viewModel.startTenSecondTest()
                                if !wasCounting && viewModel.testCountdown > 0 {
                                    onDismiss()
                                }
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: isCounting ? "xmark.circle.fill" : "bell.badge.fill")
                                        .font(.system(size: 15, weight: .semibold))
                                    Text(isCounting ? "\(viewModel.testCountdown)秒后提醒（点击取消）" : "开始 10 秒测试提醒")
                                        .font(.system(size: 15, weight: .semibold).monospacedDigit())
                                }
                                .foregroundColor(
                                    !isEnabled
                                        ? DakaColors.onSurfaceVariant.opacity(0.6)
                                        : (isCounting ? DakaColors.onTertiaryContainer : DakaColors.onPrimary)
                                )
                                .frame(maxWidth: .infinity)
                                .frame(height: 48)
                                .background(
                                    RoundedRectangle(cornerRadius: 24, style: .continuous)
                                        .fill(
                                            !isEnabled
                                                ? DakaColors.surfaceVariant
                                                : (isCounting ? DakaColors.tertiaryContainer : DakaColors.primary)
                                        )
                                )
                            }
                            .disabled(!isEnabled)
                        }
                        .padding(16)
                    }

                    // 完整 27 项诊断 + 6 项链路自测
                    DiagnosticsCardView(
                        viewModel: viewModel,
                        alarmService: alarmService,
                        defaultExpanded: true,
                        onBeforeFullScreenAlarm: onDismiss
                    )
                }
                .padding(16)
            }
            .background(DakaColors.background.ignoresSafeArea())
            .navigationTitle("防漏体检与诊断自测")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("关闭", action: onDismiss)
                }
            }
        }
    }
}
