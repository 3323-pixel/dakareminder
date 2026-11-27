import SwiftUI
import UniformTypeIdentifiers

/// 设置页视图（1:1 复刻 SettingsScreen.kt + SignAppSettingsCard.kt + AlarmSoundCard + GuardianNotificationCard）
struct SettingsScreen: View {
    @ObservedObject var viewModel: DakaViewModel
    @ObservedObject var alarmService: AlarmManagerService
    let onRequestPermission: (String) -> Void

    @State private var intervalText: String = "15"
    @State private var intervalError: String?
    @State private var showAudioPicker: Bool = false
    @State private var pendingRemindersToggle: Bool? = nil

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("设置")
                    .font(.system(size: 24, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                // 1. 启用提醒与系统权限配置卡片
                M3Card(cornerRadius: 16) {
                    VStack(alignment: .leading, spacing: 10) {
                        Toggle(
                            isOn: Binding(
                                get: { viewModel.remindersEnabled },
                                set: { target in
                                    pendingRemindersToggle = target
                                }
                            )
                        ) {
                            Text("启用提醒")
                                .font(.system(size: 16, weight: .medium))
                                .foregroundColor(DakaColors.onSurface)
                        }
                        .tint(DakaColors.primary)

                        Text("关闭后停止响铃、后台刷新和全部本地通知；开启后恢复未完成提醒。")
                            .font(.system(size: 13))
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        Toggle(
                            isOn: Binding(
                                get: { viewModel.backgroundEnhancementEnabled },
                                set: { enabled in
                                    if enabled {
                                        onRequestPermission("后台增强")
                                    } else {
                                        viewModel.setBackgroundEnhancementEnabled(false)
                                    }
                                }
                            )
                        ) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("前台实时巡检增强")
                                    .font(.system(size: 15, weight: .medium))
                                    .foregroundColor(DakaColors.onSurface)
                                Text("应用打开时秒级巡检当前时段与到期通知；后台定时提醒由系统闹钟与本地通知接管")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onSurfaceVariant)
                            }
                        }
                        .tint(DakaColors.primary)
                        .disabled(!viewModel.remindersEnabled)

                        Toggle(
                            isOn: Binding(
                                get: { viewModel.systemRemindersSyncEnabled },
                                set: { viewModel.setSystemRemindersSyncEnabled($0) }
                            )
                        ) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("同步系统“提醒事项”兜底（可选）")
                                    .font(.system(size: 15, weight: .medium))
                                    .foregroundColor(DakaColors.onSurface)
                                Text("将今日未打卡时段同步至苹果自带提醒事项，确认打卡后自动消除")
                                    .font(.system(size: 11))
                                    .foregroundColor(DakaColors.onSurfaceVariant)
                            }
                        }
                        .tint(DakaColors.primary)
                        .disabled(!viewModel.remindersEnabled)

                        if !viewModel.capabilitySummary.isEmpty {
                            Text(viewModel.capabilitySummary)
                                .font(.system(size: 12, weight: .medium))
                                .foregroundColor(DakaColors.primary)
                        }

                        Text("三重防漏：iOS 系统闹钟（iOS 26+ 突破静音/勿扰）+ 90秒接力本地通知 + 可选系统提醒事项同步。")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        // 实时权限状态清单（逐项显示 ✅ 已就绪 / ❌ 待开启，家属帮配手机 2 分钟可核验完毕）
                        VStack(alignment: .leading, spacing: 8) {
                            let snap = viewModel.capabilitySnapshot
                            if SystemAlarmScheduler.shared.isSupportedOnCurrentOS {
                                permissionStatusRow(
                                    title: "系统闹钟（突破静音/勿扰）",
                                    status: snap.map { $0.systemAlarmAuthorized ? .ready : .missing } ?? .info,
                                    actionKey: "系统闹钟"
                                )
                            }
                            permissionStatusRow(
                                title: "允许通知",
                                status: snap.map { $0.notificationsEnabled ? .ready : .missing } ?? .info,
                                actionKey: "通知"
                            )
                            permissionStatusRow(
                                title: "锁屏显示",
                                status: snap.map { $0.lockScreenEnabled ? .ready : .missing } ?? .info,
                                actionKey: "锁屏通知"
                            )
                            permissionStatusRow(
                                title: "通知声音",
                                status: snap.map { $0.soundEnabled ? .ready : .missing } ?? .info,
                                actionKey: "通知声音"
                            )
                            permissionStatusRow(
                                title: "后台 App 刷新",
                                status: snap.map { $0.backgroundRefreshEnabled ? .ready : .missing } ?? .info,
                                actionKey: "后台刷新"
                            )
                            permissionStatusRow(
                                title: "专注模式白名单 / 持续横幅",
                                status: .info,
                                actionKey: "专注模式"
                            )
                        }
                        .padding(.top, 4)
                    }
                    .padding(16)
                }

                // 2. 检查间隔设置（常用档位一键切换 + 自定义输入）
                M3Card(cornerRadius: 16) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("提醒设置")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        HStack(spacing: 8) {
                            ForEach([15, 20, 30, 60], id: \.self) { preset in
                                let isSel = viewModel.checkIntervalMinutes == preset
                                Button {
                                    DakaHaptics.light()
                                    intervalText = "\(preset)"
                                    intervalError = nil
                                    viewModel.saveCheckIntervalMinutes(preset)
                                } label: {
                                    Text("\(preset)分")
                                        .font(.system(size: 13, weight: isSel ? .bold : .medium))
                                        .foregroundColor(isSel ? DakaColors.onPrimaryContainer : DakaColors.onSurfaceVariant)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 8)
                                        .background(
                                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                                .fill(isSel ? DakaColors.primaryContainer : DakaColors.surfaceVariant)
                                        )
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        HStack(alignment: .bottom, spacing: 8) {
                            OutlinedLabeledField(
                                label: "自定义检查间隔(分钟)",
                                text: Binding(
                                    get: { intervalText },
                                    set: { newVal in
                                        let filtered = String(newVal.filter(\.isNumber).prefix(3))
                                        intervalText = filtered
                                        intervalError = nil
                                    }
                                ),
                                placeholder: "15",
                                keyboardType: .numberPad,
                                isError: intervalError != nil
                            )

                            Button {
                                guard let minutes = Int(intervalText) else {
                                    DakaHaptics.error()
                                    intervalError = "请输入数字"
                                    return
                                }
                                if minutes < 15 {
                                    DakaHaptics.error()
                                    intervalError = "最小间隔为15分钟"
                                    return
                                }
                                DakaHaptics.success()
                                viewModel.saveCheckIntervalMinutes(minutes)
                                intervalError = nil
                                DakaKeyboardHelper.dismiss()
                            } label: {
                                Text("保存")
                                    .padding(.vertical, 2)
                            }
                            .buttonStyle(PrimaryButtonStyle())
                        }

                        if let err = intervalError {
                            Text(err)
                                .font(.system(size: 12))
                                .foregroundColor(DakaColors.error)
                        }
                    }
                    .padding(20)
                }

                // 3. 打卡应用设置（方案 A：保持 1:1 弹窗外观，补齐仅提醒/快捷指令/网页链接覆盖全国平台）
                SignAppSettingsCardView(
                    selected: viewModel.selectedSignApp,
                    onSelect: { viewModel.selectSignApp($0) }
                )

                // 4. 提醒铃声设置（支持试听/停止）
                AlarmSoundCardView(
                    alarmSoundName: viewModel.alarmSoundName,
                    hasCustomAlarmSound: !viewModel.alarmSoundFileName.isEmpty,
                    isPreviewing: alarmService.isPreviewingSound,
                    onTogglePreview: {
                        DakaHaptics.light()
                        alarmService.togglePreviewAlarmSound()
                    },
                    onChooseAlarmSound: {
                        alarmService.stopPreviewAlarmSound()
                        showAudioPicker = true
                    },
                    onClearAlarmSound: {
                        DakaHaptics.light()
                        viewModel.clearAlarmSound()
                    }
                )

                // 5. 时间段设置
                TimePeriodSettingsCardView(
                    periods: viewModel.timePeriods,
                    onEditPeriod: { viewModel.editPeriod($0) },
                    onResetToDefault: { viewModel.resetPeriodsToDefault() },
                    onAddPeriod: { viewModel.addPeriod() },
                    onDeletePeriod: { viewModel.deletePeriod($0) }
                )

                // 6. 日程提醒（月历视图）
                TemporaryReminderCardView(
                    reminders: viewModel.tempReminders,
                    onAdd: { title, content, location, dt, advance, repeatType, weeklyDays in
                        viewModel.addTempReminder(
                            title: title,
                            content: content,
                            location: location,
                            dateTime: dt,
                            advanceMinutes: advance,
                            repeatType: repeatType,
                            weeklyDays: weeklyDays
                        )
                    },
                    onUpdate: { viewModel.updateTempReminder($0) },
                    onComplete: { viewModel.completeTempReminder(id: $0) },
                    onDelete: { viewModel.deleteTempReminder(id: $0) }
                )

                // 7. 家属/监护人通知设置
                GuardianNotificationCardView(
                    enabled: viewModel.guardianEnabled,
                    sendKey: viewModel.guardianSendKey,
                    guardianName: viewModel.guardianName,
                    lastPushSummary: viewModel.lastGuardianPushSummary,
                    isTesting: viewModel.isTestingGuardian,
                    onToggle: { viewModel.setGuardianEnabled($0) },
                    onSave: { name, key in
                        DakaHaptics.success()
                        DakaKeyboardHelper.dismiss()
                        viewModel.saveGuardianInfo(name: name, sendKey: key)
                    },
                    onTest: { key, name in
                        DakaHaptics.light()
                        DakaKeyboardHelper.dismiss()
                        viewModel.testGuardianNotification(sendKey: key, name: name)
                    },
                    onCopyFamilyGuide: {
                        let guide = """
                        麻烦帮我配置一下打卡防漏家属微信提醒（3步，1分钟搞定）：
                        1. 微信打开链接并用微信登录：https://sct.ftqq.com/r/20419
                        2. 扫码关注「方糖服务号 / Server酱」公众号
                        3. 在页面上复制你的 SendKey（SCT 开头那串字符）发给我即可
                        （平时不会打扰，只有我在打卡时段结束前15分钟还没打卡确认时，微信才会发提醒给你）
                        """
                        UIPasteboard.general.string = guide
                        DakaHaptics.success()
                        viewModel.showToast("已复制发给家属的引导文案，可直接粘贴到微信")
                    }
                )

                // 8. 关于、隐私政策与备案信息（满足 App Store 审核与工信部展示要求）
                M3Card(cornerRadius: 16) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text("关于「打卡提醒」")
                                .font(.system(size: 15, weight: .bold))
                                .foregroundColor(DakaColors.onSurface)
                            Spacer()
                            Text("v\(AppConstants.APP_VERSION) (Build \(AppConstants.APP_BUILD))")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }

                        Text("纯本地运行、无需账号、零云端上传。所有时段与近 30 天记录仅保存在您的本机设备。")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        HStack(spacing: 12) {
                            if let privacyURL = URL(string: AppConstants.PRIVACY_POLICY_URL) {
                                Link(destination: privacyURL) {
                                    Text("隐私政策 ↗")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundColor(DakaColors.primary)
                                }
                            }
                            if let supportURL = URL(string: AppConstants.SUPPORT_URL) {
                                Link(destination: supportURL) {
                                    Text("技术支持 ↗")
                                        .font(.system(size: 13, weight: .medium))
                                        .foregroundColor(DakaColors.primary)
                                }
                            }
                        }

                        if !AppConstants.ICP_FILING_NUMBER.isEmpty,
                           let beianURL = URL(string: AppConstants.MIIT_BEIAN_URL) {
                            Divider()
                            Link(destination: beianURL) {
                                HStack {
                                    Text("App 备案号：\(AppConstants.ICP_FILING_NUMBER)")
                                        .font(.system(size: 12, weight: .medium))
                                        .foregroundColor(DakaColors.onSurfaceVariant)
                                    Spacer()
                                    Text("工信部核验 ↗")
                                        .font(.system(size: 11))
                                        .foregroundColor(DakaColors.primary)
                                }
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .padding(16)
            .padding(.bottom, 40)
        }
        .scrollDismissesKeyboard(.interactively)
        .keyboardDoneToolbar()
        .background(DakaColors.background.ignoresSafeArea())
        .onAppear {
            intervalText = "\(viewModel.checkIntervalMinutes)"
        }
        .onDisappear {
            alarmService.stopPreviewAlarmSound()
        }
        .onChange(of: viewModel.checkIntervalMinutes) { newVal in
            intervalText = "\(newVal)"
        }
        .overlay {
            if let targetEnabled = pendingRemindersToggle {
                ZStack {
                    Color.black.opacity(0.45)
                        .ignoresSafeArea()
                        .onTapGesture {
                            pendingRemindersToggle = nil
                        }
                    CaptchaDialogView(
                        periodName: "",
                        isSubmitting: false,
                        title: targetEnabled ? "确认启用提醒" : "确认关闭提醒",
                        subtitle: targetEnabled
                            ? "请完成以下计算题以重新启用全部防漏提醒"
                            : "关闭后将停止全部闹钟与防漏提醒，为防误触请先完成计算题",
                        confirmButtonText: targetEnabled ? "确认启用" : "确认关闭",
                        onConfirm: { _ in
                            pendingRemindersToggle = nil
                            viewModel.setRemindersEnabled(targetEnabled)
                        },
                        onDismiss: {
                            pendingRemindersToggle = nil
                        }
                    )
                }
                .transition(.opacity)
                .zIndex(20)
            }
        }
        .fileImporter(
            isPresented: $showAudioPicker,
            allowedContentTypes: [.audio, .mp3, .mpeg4Audio, .wav],
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case let .success(urls):
                if let firstURL = urls.first {
                    viewModel.importCustomAlarmSound(from: firstURL)
                }
            case let .failure(err):
                viewModel.errorMessage = "选择音频失败：\(err.localizedDescription)"
            }
        }
    }

    private enum PermRowStatus {
        case ready, missing, info
    }

    private func permissionStatusRow(title: String, status: PermRowStatus, actionKey: String) -> some View {
        Button {
            DakaHaptics.light()
            onRequestPermission(actionKey)
        } label: {
            HStack(spacing: 10) {
                switch status {
                case .ready:
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundColor(DakaColors.primary)
                case .missing:
                    Image(systemName: "exclamationmark.circle.fill")
                        .foregroundColor(DakaColors.error)
                case .info:
                    Image(systemName: "gearshape.circle.fill")
                        .foregroundColor(DakaColors.onSurfaceVariant)
                }

                Text(title)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundColor(DakaColors.onSurface)

                Spacer()

                Text(status == .ready ? "已就绪" : (status == .missing ? "去开启" : "去核对"))
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(status == .ready ? DakaColors.primary : (status == .missing ? DakaColors.error : DakaColors.onSurfaceVariant))

                Image(systemName: "chevron.right")
                    .font(.system(size: 11))
                    .foregroundColor(DakaColors.onSurfaceVariant.opacity(0.6))
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(status == .missing ? DakaColors.errorContainer.opacity(0.55) : DakaColors.surfaceVariant.opacity(0.75))
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!viewModel.remindersEnabled)
        .opacity(viewModel.remindersEnabled ? 1.0 : 0.5)
    }
}

/// 打卡应用选择卡片（保持 Android 1:1 弹窗外观，补齐 iOS 覆盖全国任意地方平台的 3 种兜底方式）
struct SignAppSettingsCardView: View {
    let selected: SignAppOption
    let onSelect: (SignAppOption) -> Void

    @State private var choosing: Bool = false
    @State private var apps: [SignAppOption] = []
    @State private var loading: Bool = false
    @State private var search: String = ""
    @State private var error: String?

    var body: some View {
        M3Card(cornerRadius: 12) {
            VStack(alignment: .leading, spacing: 8) {
                Text("打卡应用")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundColor(DakaColors.onSurface)

                Text("当前：\(selected.displayCurrentName)")
                    .font(.system(size: 14))
                    .foregroundColor(DakaColors.onSurface)

                Text("提醒页或首页点击“去打卡”时打开所选平台（支持常见应用、快捷指令拉起任意地方 App、打卡网页或仅提醒不跳转），完成后仍需返回本应用确认。")
                    .font(.system(size: 13))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                Button {
                    choosing = true
                } label: {
                    Text("选择打卡应用")
                }
                .buttonStyle(OutlinedM3ButtonStyle())
            }
            .padding(16)
        }
        .fullScreenCover(isPresented: $choosing) {
            SignAppAlertDialogView(
                selected: selected,
                apps: apps,
                loading: loading,
                search: $search,
                error: error,
                onSelectApp: { app in
                    onSelect(app)
                    choosing = false
                },
                onCancel: {
                    choosing = false
                }
            )
            .modifier(ClearModalBackgroundModifier())
        }
        .onChange(of: choosing) { isChoosing in
            guard isChoosing else { return }
            loading = true
            error = nil
            search = ""
            apps = SignAppOption.queryInstalledApps()
            loading = false
        }
    }
}

private struct ClearModalBackgroundModifier: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 16.4, *) {
            content.presentationBackground(.clear)
        } else {
            content
        }
    }
}

private struct SignAppAlertDialogView: View {
    let selected: SignAppOption
    let apps: [SignAppOption]
    let loading: Bool
    @Binding var search: String
    let error: String?
    let onSelectApp: (SignAppOption) -> Void
    let onCancel: () -> Void

    @State private var expandShortcut: Bool = false
    @State private var shortcutInput: String = ""
    @State private var shortcutErr: String?

    @State private var expandWeb: Bool = false
    @State private var webUrlInput: String = ""
    @State private var webLabelInput: String = ""
    @State private var webErr: String?

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .ignoresSafeArea()
                .onTapGesture {
                    DakaKeyboardHelper.dismiss()
                    onCancel()
                }

            CenteredKeyboardSafeModal {
                M3Card(cornerRadius: 24, backgroundColor: DakaColors.background) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("选择打卡应用")
                            .font(.system(size: 20, weight: .semibold))
                            .foregroundColor(DakaColors.onSurface)

                        OutlinedLabeledField(
                            label: "搜索应用",
                            text: $search,
                            placeholder: "搜索已安装的常用应用"
                        )

                        if loading {
                            ProgressView()
                                .progressViewStyle(.linear)
                                .tint(DakaColors.primary)
                                .frame(maxWidth: .infinity)
                        }

                        if let error {
                            Text(error)
                                .font(.system(size: 13))
                                .foregroundColor(DakaColors.error)
                        }

                        let filtered = apps.filter {
                            search.isEmpty ||
                            $0.label.localizedCaseInsensitiveContains(search) ||
                            $0.packageName.localizedCaseInsensitiveContains(search)
                        }

                        ScrollView {
                            LazyVStack(alignment: .leading, spacing: 0) {
                                if search.isEmpty {
                                    // 方案 A 置顶通用选项 1：仅提醒，不自动跳转
                                    Button {
                                        DakaHaptics.success()
                                        onSelectApp(.manualOnlyOption)
                                    } label: {
                                        HStack {
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text("仅提醒，不自动跳转")
                                                    .font(.system(size: 15, weight: .medium))
                                                    .foregroundColor(DakaColors.onSurface)
                                                Text("适合使用独立监管机或习惯手动切桌面 App")
                                                    .font(.system(size: 11))
                                                    .foregroundColor(DakaColors.onSurfaceVariant)
                                            }
                                            Spacer()
                                            if selected.isManualOnly {
                                                Text("已选")
                                                    .font(.system(size: 12, weight: .semibold))
                                                    .foregroundColor(DakaColors.primary)
                                            }
                                        }
                                        .padding(.vertical, 10)
                                        .padding(.horizontal, 4)
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    Divider()

                                    // 方案 A 置顶通用选项 2：苹果快捷指令（打开全国任意小众地方独立 App）
                                    VStack(alignment: .leading, spacing: 8) {
                                        Button {
                                            withAnimation(.easeInOut(duration: 0.2)) {
                                                expandShortcut.toggle()
                                                if expandShortcut { expandWeb = false }
                                            }
                                        } label: {
                                            HStack {
                                                VStack(alignment: .leading, spacing: 2) {
                                                    Text("通过「快捷指令」打开任意地方 App")
                                                        .font(.system(size: 15, weight: .medium))
                                                        .foregroundColor(DakaColors.primary)
                                                    Text("列表中找不到当地独立打卡 App 时用此项")
                                                        .font(.system(size: 11))
                                                        .foregroundColor(DakaColors.onSurfaceVariant)
                                                }
                                                Spacer()
                                                Text(selected.isShortcut ? "已选" : (expandShortcut ? "收起" : "配置"))
                                                    .font(.system(size: 12, weight: .semibold))
                                                    .foregroundColor(DakaColors.primary)
                                            }
                                            .padding(.vertical, 10)
                                            .padding(.horizontal, 4)
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.plain)

                                        if expandShortcut {
                                            VStack(alignment: .leading, spacing: 8) {
                                                Text("步骤：打开系统「快捷指令」App → 新建 1 步操作「打开 App」选当地打卡软件 → 在下方填入同名指令即可。")
                                                    .font(.system(size: 11))
                                                    .foregroundColor(DakaColors.onSurfaceVariant)
                                                OutlinedLabeledField(
                                                    label: "快捷指令名称",
                                                    text: $shortcutInput,
                                                    placeholder: "例如：打开打卡",
                                                    isError: shortcutErr != nil
                                                )
                                                if let shortcutErr {
                                                    Text(shortcutErr)
                                                        .font(.system(size: 11))
                                                        .foregroundColor(DakaColors.error)
                                                }
                                                Button {
                                                    if let opt = SignAppOption.shortcutOption(name: shortcutInput) {
                                                        DakaHaptics.success()
                                                        DakaKeyboardHelper.dismiss()
                                                        onSelectApp(opt)
                                                    } else {
                                                        DakaHaptics.error()
                                                        shortcutErr = "请输入快捷指令名称"
                                                    }
                                                } label: {
                                                    Text("保存快捷指令")
                                                        .frame(maxWidth: .infinity)
                                                }
                                                .buttonStyle(PrimaryButtonStyle())
                                            }
                                            .padding(10)
                                            .background(RoundedRectangle(cornerRadius: 10).fill(DakaColors.surfaceVariant))
                                            .padding(.bottom, 8)
                                        }
                                    }
                                    Divider()

                                    // 方案 A 置顶通用选项 3：自定义打卡网页链接
                                    VStack(alignment: .leading, spacing: 8) {
                                        Button {
                                            withAnimation(.easeInOut(duration: 0.2)) {
                                                expandWeb.toggle()
                                                if expandWeb { expandShortcut = false }
                                            }
                                        } label: {
                                            HStack {
                                                VStack(alignment: .leading, spacing: 2) {
                                                    Text("自定义打卡网页链接")
                                                        .font(.system(size: 15, weight: .medium))
                                                        .foregroundColor(DakaColors.primary)
                                                    Text("适合各地 H5 / 浏览器网页打卡平台")
                                                        .font(.system(size: 11))
                                                        .foregroundColor(DakaColors.onSurfaceVariant)
                                                }
                                                Spacer()
                                                Text(selected.isWebURL ? "已选" : (expandWeb ? "收起" : "配置"))
                                                    .font(.system(size: 12, weight: .semibold))
                                                    .foregroundColor(DakaColors.primary)
                                            }
                                            .padding(.vertical, 10)
                                            .padding(.horizontal, 4)
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.plain)

                                        if expandWeb {
                                            VStack(alignment: .leading, spacing: 8) {
                                                OutlinedLabeledField(
                                                    label: "网页地址",
                                                    text: $webUrlInput,
                                                    placeholder: "https://...",
                                                    keyboardType: .URL,
                                                    isError: webErr != nil
                                                )
                                                OutlinedLabeledField(
                                                    label: "显示名称（可选）",
                                                    text: $webLabelInput,
                                                    placeholder: "例如：本地打卡平台"
                                                )
                                                if let webErr {
                                                    Text(webErr)
                                                        .font(.system(size: 11))
                                                        .foregroundColor(DakaColors.error)
                                                }
                                                Button {
                                                    if let opt = SignAppOption.webOption(urlString: webUrlInput, customLabel: webLabelInput) {
                                                        DakaHaptics.success()
                                                        DakaKeyboardHelper.dismiss()
                                                        onSelectApp(opt)
                                                    } else {
                                                        DakaHaptics.error()
                                                        webErr = "请输入有效的 http/https 网址"
                                                    }
                                                } label: {
                                                    Text("保存打卡网页")
                                                        .frame(maxWidth: .infinity)
                                                }
                                                .buttonStyle(PrimaryButtonStyle())
                                            }
                                            .padding(10)
                                            .background(RoundedRectangle(cornerRadius: 10).fill(DakaColors.surfaceVariant))
                                            .padding(.bottom, 8)
                                        }
                                    }
                                    Divider()

                                    Text("本机已检测到的常用应用")
                                        .font(.system(size: 11, weight: .semibold))
                                        .foregroundColor(DakaColors.onSurfaceVariant)
                                        .padding(.top, 10)
                                        .padding(.bottom, 4)
                                }

                                if !loading && error == nil && filtered.isEmpty {
                                    Text("没有找到匹配的常用应用，可使用上方「快捷指令」打开任意地方 App")
                                        .font(.system(size: 13))
                                        .foregroundColor(DakaColors.onSurfaceVariant)
                                        .padding(.vertical, 8)
                                }

                                ForEach(filtered) { app in
                                    Button {
                                        DakaHaptics.success()
                                        onSelectApp(app)
                                    } label: {
                                        HStack {
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(app.label)
                                                    .font(.system(size: 16))
                                                    .foregroundColor(DakaColors.onSurface)
                                                Text(app.packageName)
                                                    .font(.system(size: 12))
                                                    .foregroundColor(DakaColors.onSurfaceVariant)
                                            }
                                            Spacer()
                                            if selected.packageName == app.packageName {
                                                Text("已选")
                                                    .font(.system(size: 12, weight: .semibold))
                                                    .foregroundColor(DakaColors.primary)
                                            }
                                        }
                                        .padding(.vertical, 10)
                                        .padding(.horizontal, 4)
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    Divider()
                                }
                            }
                        }
                        .scrollDismissesKeyboard(.interactively)
                        .frame(maxHeight: 380)

                        HStack {
                            Spacer()
                            Button("取消") {
                                DakaKeyboardHelper.dismiss()
                                onCancel()
                            }
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(DakaColors.primary)
                            .padding(.vertical, 4)
                        }
                    }
                    .padding(24)
                }
                .padding(.horizontal, 20)
                .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
            }
        }
        .onAppear {
            if selected.isShortcut {
                shortcutInput = selected.shortcutName
            } else if selected.isWebURL {
                webUrlInput = selected.urlScheme
                webLabelInput = selected.label
            }
        }
    }
}

/// 提醒铃声设置卡片（1:1 复刻 AlarmSoundCard + 铃声试听）
struct AlarmSoundCardView: View {
    let alarmSoundName: String
    let hasCustomAlarmSound: Bool
    let isPreviewing: Bool
    let onTogglePreview: () -> Void
    let onChooseAlarmSound: () -> Void
    let onClearAlarmSound: () -> Void

    var body: some View {
        M3Card(cornerRadius: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("提醒铃声")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(DakaColors.onSurfaceVariant)
                    Spacer()
                    Button(action: onTogglePreview) {
                        HStack(spacing: 4) {
                            Image(systemName: isPreviewing ? "stop.circle.fill" : "play.circle.fill")
                                .font(.system(size: 13))
                            Text(isPreviewing ? "停止试听" : "试听铃声")
                                .font(.system(size: 12, weight: .semibold))
                        }
                        .foregroundColor(isPreviewing ? DakaColors.error : DakaColors.primary)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(
                            Capsule().fill(isPreviewing ? DakaColors.errorContainer : DakaColors.primaryContainer)
                        )
                    }
                    .buttonStyle(.plain)
                }

                Text(hasCustomAlarmSound ? (alarmSoundName.isEmpty ? "自定义铃声" : alarmSoundName) : "默认铃声 alarm.mp3")
                    .font(.system(size: 13))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                Text("可选择手机“文件”里的 MP3/音频文件作为应用内强提醒铃声。文件不可用时会自动回退默认铃声。")
                    .font(.system(size: 12))
                    .foregroundColor(DakaColors.onSurfaceVariant)
                    .lineSpacing(3)

                HStack(spacing: 8) {
                    Button(action: onChooseAlarmSound) {
                        Text("选择音频")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle())

                    Button(action: onClearAlarmSound) {
                        Text("恢复默认")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(OutlinedM3ButtonStyle(isEnabled: hasCustomAlarmSound))
                    .disabled(!hasCustomAlarmSound)
                }
            }
            .padding(20)
        }
    }
}

/// 家属/监护人通知卡片（1:1 复刻 GuardianNotificationCard + 引导复制/最近推送/iOS边界提示）
struct GuardianNotificationCardView: View {
    let enabled: Bool
    let sendKey: String
    let guardianName: String
    let lastPushSummary: String
    let isTesting: Bool
    let onToggle: (Bool) -> Void
    let onSave: (String, String) -> Void
    let onTest: (String, String) -> Void
    let onCopyFamilyGuide: () -> Void

    @State private var inputKey: String = ""
    @State private var inputName: String = ""
    @Environment(\.openURL) private var openURL

    var body: some View {
        M3Card(cornerRadius: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("家属/监护人通知")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                        Text("时段结束前15分钟未打卡时通知家属")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(get: { enabled }, set: { onToggle($0) }))
                        .labelsHidden()
                        .tint(DakaColors.primary)
                }

                if enabled {
                    OutlinedLabeledField(
                        label: "被监护人称呼",
                        text: $inputName,
                        placeholder: "例如：小明"
                    )

                    OutlinedLabeledField(
                        label: "家属的 SendKey",
                        text: $inputKey,
                        placeholder: "SCT..."
                    )

                    HStack(spacing: 8) {
                        Button(action: onCopyFamilyGuide) {
                            HStack(spacing: 4) {
                                Image(systemName: "doc.on.doc")
                                    .font(.system(size: 12))
                                Text("复制给家属的指引")
                                    .font(.system(size: 12, weight: .semibold))
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())

                        Button {
                            if let url = URL(string: "https://sct.ftqq.com/r/20419") {
                                openURL(url)
                            }
                        } label: {
                            Text("打开 Server酱")
                                .font(.system(size: 12, weight: .semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())
                    }

                    HStack(spacing: 8) {
                        Button {
                            onSave(inputName, inputKey)
                        } label: {
                            Text("保存")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())

                        let canTest = !inputKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !isTesting
                        Button {
                            onTest(inputKey, inputName)
                        } label: {
                            HStack(spacing: 6) {
                                if isTesting {
                                    ProgressView()
                                        .progressViewStyle(.circular)
                                        .tint(DakaColors.onPrimary)
                                        .scaleEffect(0.8)
                                }
                                Text(isTesting ? "发送中..." : "测试发送")
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle(isEnabled: canTest))
                        .disabled(!canTest)
                    }

                    if !lastPushSummary.isEmpty {
                        Text("最近推送：\(lastPushSummary)")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundColor(DakaColors.primary)
                    }

                    M3Card(cornerRadius: 10, backgroundColor: DakaColors.tertiaryContainer) {
                        Text("重要提示：iOS 端家属微信通知依赖后台存活，请勿在多任务界面上滑划掉本应用，并尽量关闭低电量模式。\n配置步骤：点上方“复制给家属的指引”发到微信，家属发回 SendKey 后填入保存并测试。")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onTertiaryContainer)
                            .lineSpacing(4)
                            .padding(12)
                    }
                }
            }
            .padding(20)
        }
        .onAppear {
            inputKey = sendKey
            inputName = guardianName
        }
        .onChange(of: sendKey) { inputKey = $0 }
        .onChange(of: guardianName) { inputName = $0 }
    }
}
