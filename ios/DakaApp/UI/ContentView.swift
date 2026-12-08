import SwiftUI
import UIKit

/// 主界面导航与弹窗容器（1:1 复刻 Android MainActivity）
struct ContentView: View {
    @ObservedObject var viewModel: DakaViewModel
    @ObservedObject var alarmService: AlarmManagerService

    @State private var selectedTab: Int = 0
    @State private var permissionSetupDismissed: Bool = false
    @State private var showPermissionSetupSheet: Bool = false
    @State private var activePermissionRequest: String?

    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: $selectedTab) {
                HomeScreen(
                    viewModel: viewModel,
                    alarmService: alarmService,
                    onOpenPermissionSetup: {
                        permissionSetupDismissed = false
                        showPermissionSetupSheet = true
                    },
                    onOpenSettingsTab: {
                        selectedTab = 1
                    }
                )
                .tabItem {
                    Image(systemName: "house.fill")
                    Text("首页")
                }
                .tag(0)

                SettingsScreen(
                    viewModel: viewModel,
                    alarmService: alarmService,
                    onRequestPermission: { permission in
                        activePermissionRequest = permission
                    }
                )
                .tabItem {
                    Image(systemName: "gearshape.fill")
                    Text("设置")
                }
                .tag(1)
            }
            .tint(DakaColors.primary)

            // 轻量 Toast 提示（对应 Android Toast，置于最高层确保不被遮挡）
            if let toast = viewModel.toastMessage {
                Text(toast)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundColor(.white)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(Capsule().fill(Color.black.opacity(0.82)))
                    .padding(.bottom, 70)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
                    .zIndex(120)
            }

            // 打卡算术验证码模态框（对应 CaptchaDialog）
            if viewModel.showCaptcha && viewModel.captchaPeriodIndex >= 0 {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture {
                        DakaKeyboardHelper.dismiss()
                        viewModel.cancelCaptcha()
                    }
                    .zIndex(20)

                CenteredKeyboardSafeModal {
                    let slotName = viewModel.manualSignRecords.first(where: { $0.periodIndex == viewModel.captchaPeriodIndex })?.periodName
                        ?? viewModel.timePeriods.first(where: { $0.index == viewModel.captchaPeriodIndex })?.name
                        ?? ""
                    CaptchaDialogView(
                        periodName: slotName,
                        isSubmitting: viewModel.isSubmittingSign,
                        enableActualTimePicker: viewModel.checkInRuleConfig.resolvedMode() != .fixed,
                        backdateBeforeMillis: viewModel.captchaBackdateBeforeMillis,
                        onConfirm: { _, customSignMillis in
                            viewModel.confirmManualSign(
                                periodIndex: viewModel.captchaPeriodIndex,
                                customSignTimeMillis: customSignMillis
                            )
                        },
                        onDismiss: {
                            DakaKeyboardHelper.dismiss()
                            viewModel.cancelCaptcha()
                        }
                    )
                }
                .zIndex(21)
            }

            // 编辑时间段模态框（对应 EditPeriodDialog）
            if let editingPeriod = viewModel.editingPeriod {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture {
                        DakaKeyboardHelper.dismiss()
                        viewModel.cancelEditPeriod()
                    }
                    .zIndex(22)

                CenteredKeyboardSafeModal {
                    EditPeriodDialogView(
                        period: editingPeriod,
                        allPeriods: viewModel.timePeriods,
                        onConfirm: { updated in
                            DakaKeyboardHelper.dismiss()
                            viewModel.savePeriod(updated)
                        },
                        onDismiss: {
                            DakaKeyboardHelper.dismiss()
                            viewModel.cancelEditPeriod()
                        }
                    )
                }
                .zIndex(23)
            }

            // 首次启动缺失权限引导弹窗（对应 MainActivity 到点弹窗尚未配置完成）
            if showPermissionSetupSheet && viewModel.remindersEnabled && !viewModel.missingPermissions.isEmpty && !permissionSetupDismissed && activePermissionRequest == nil {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture { permissionSetupDismissed = true }
                    .zIndex(24)

                CenteredKeyboardSafeModal {
                    permissionSetupDialog
                }
                .zIndex(25)
            }

            // 「启用提醒」总开关第二步：根层级全屏防误触算术验证码（覆盖 TabBar 并自动避让键盘）
            if let targetEnabled = viewModel.pendingRemindersToggleCaptcha {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture {
                        DakaKeyboardHelper.dismiss()
                        viewModel.cancelRemindersToggleFlow()
                    }
                    .zIndex(26)

                CenteredKeyboardSafeModal {
                    CaptchaDialogView(
                        periodName: "",
                        isSubmitting: false,
                        title: targetEnabled ? "确认启用提醒" : "确认关闭提醒",
                        subtitle: targetEnabled
                            ? "请完成以下计算题以重新启用全部防漏提醒"
                            : "关闭后将停止全部闹钟与防漏提醒，为防误触请先完成计算题",
                        confirmButtonText: targetEnabled ? "确认启用" : "确认关闭",
                        onConfirm: { _, _ in
                            DakaKeyboardHelper.dismiss()
                            viewModel.confirmRemindersToggleCaptcha()
                        },
                        onDismiss: {
                            DakaKeyboardHelper.dismiss()
                            viewModel.cancelRemindersToggleFlow()
                        }
                    )
                }
                .zIndex(27)
            }

            // 防早打冷却拦截模态框（对应 CooldownGuardDialog）
            if let guardInfo = viewModel.cooldownGuardInfo {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture {
                        viewModel.dismissCooldownGuard()
                    }
                    .zIndex(28)

                CenteredKeyboardSafeModal {
                    CooldownGuardDialogView(
                        info: guardInfo,
                        onCalibratePrevious: guardInfo.previousSlotIndex.map { prevIdx in
                            {
                                viewModel.openCalibrateSignTime(periodIndex: prevIdx)
                            }
                        },
                        onDismiss: {
                            viewModel.dismissCooldownGuard()
                        }
                    )
                }
                .zIndex(29)
            }

            // 已完成打卡项的时间校准模态框（对应 CalibrateSignTimeDialog）
            if let calRec = viewModel.calibratingRecord {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture {
                        DakaKeyboardHelper.dismiss()
                        viewModel.dismissCalibrateSignTime()
                    }
                    .zIndex(30)

                CenteredKeyboardSafeModal {
                    CalibrateSignTimeDialogView(
                        record: calRec,
                        onConfirm: { newMillis in
                            DakaKeyboardHelper.dismiss()
                            viewModel.confirmCalibrateSignTime(
                                periodIndex: calRec.periodIndex,
                                newSignTimeMillis: newMillis
                            )
                        },
                        onDismiss: {
                            DakaKeyboardHelper.dismiss()
                            viewModel.dismissCalibrateSignTime()
                        }
                    )
                }
                .zIndex(31)
            }

            // 全屏强提醒页：置于根级最高 ZStack 覆层，避免与子页 .sheet 碰撞导致关不掉
            if let payload = alarmService.activeAlarm {
                AlarmScreen(
                    payload: payload,
                    onGoSign: {
                        if payload.isScheduleReminder {
                            viewModel.completeTempReminder(id: payload.reminderId)
                            alarmService.stopAlarm(recordDismiss: false)
                        } else {
                            alarmService.openSignAppAndFinish(periodIndex: payload.periodIndex) { errMsg in
                                viewModel.showToast(errMsg)
                            }
                        }
                    },
                    onDismiss: {
                        alarmService.stopAlarm(recordDismiss: true, periodIndex: payload.periodIndex)
                    },
                    onSnooze: {
                        if payload.isScheduleReminder {
                            viewModel.snoozeTempReminder(id: payload.reminderId, minutes: 10)
                            alarmService.stopAlarm(recordDismiss: false)
                        }
                    }
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .transition(.opacity)
                .zIndex(100)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: viewModel.toastMessage)
        .animation(.easeInOut(duration: 0.18), value: alarmService.activeAlarm != nil)
        // 「启用提醒」总开关第一步：原生 Alert 二次确认（防误触滑关）
        .alert(
            viewModel.pendingRemindersToggleTarget == false ? "确认关闭全部提醒？" : "确认重新启用提醒？",
            isPresented: $viewModel.showRemindersToggleAlert
        ) {
            Button(viewModel.pendingRemindersToggleTarget == false ? "保持开启" : "取消", role: .cancel) {
                viewModel.cancelRemindersToggleFlow()
            }
            Button(
                viewModel.pendingRemindersToggleTarget == false ? "继续验证关闭" : "继续验证开启",
                role: viewModel.pendingRemindersToggleTarget == false ? .destructive : nil
            ) {
                viewModel.proceedRemindersToggleToCaptcha()
            }
        } message: {
            Text(
                viewModel.pendingRemindersToggleTarget == false
                    ? "关闭后将停止全部系统闹钟、本地通知和防漏巡检，极易错过重要打卡。如确认要关闭，下一步需完成算术验证。"
                    : "重新启用后将立即恢复所有未完成时段的防漏闹钟与提醒调度，下一步需完成算术验证。"
            )
        }
        // 温馨提示确认对话框（确认去官方平台打卡了吗？若未打可直接前往已选打卡平台）
        .alert("温馨提示", isPresented: $viewModel.showPreSignConfirm) {
            Button("已经打卡") {
                viewModel.confirmPreSign()
            }
            if !viewModel.selectedSignApp.isManualOnly {
                Button("还没打，\(viewModel.selectedSignApp.goSignButtonTitle)") {
                    let idx = viewModel.preSignPeriodIndex
                    viewModel.cancelPreSign()
                    if idx >= 0 {
                        viewModel.launchSelectedSignPlatform(forPeriodIndex: idx)
                    }
                }
            }
            Button("没有打卡", role: .cancel) {
                viewModel.cancelPreSign()
            }
        } message: {
            Text("确认已经去当地官方平台完成真实打卡了吗？")
        }
        // 通用提示 / 错误弹窗
        .alert(
            "提示",
            isPresented: Binding(
                get: { viewModel.errorMessage != nil },
                set: { if !$0 { viewModel.clearError() } }
            )
        ) {
            Button("确定", role: .cancel) {
                viewModel.clearError()
            }
        } message: {
            Text(viewModel.errorMessage ?? "未知错误")
        }
        // 单项权限说明与授权弹窗
        .alert(
            permissionAlertTitle(for: activePermissionRequest ?? ""),
            isPresented: Binding(
                get: { activePermissionRequest != nil },
                set: { if !$0 { activePermissionRequest = nil } }
            )
        ) {
            Button(activePermissionRequest == "后台增强" ? "暂不开启" : "稍后设置", role: .cancel) {
                activePermissionRequest = nil
            }
            Button(activePermissionRequest == "后台增强" ? "开启" : "去设置") {
                let target = activePermissionRequest ?? ""
                activePermissionRequest = nil
                handlePermissionAction(target)
            }
        } message: {
            Text(permissionExplanation(for: activePermissionRequest ?? ""))
        }
        .task {
            await viewModel.refreshCapabilityAndSchedule()
            if !viewModel.missingPermissions.isEmpty {
                showPermissionSetupSheet = true
            }
        }
    }

    private var permissionSetupDialog: some View {
        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(alignment: .leading, spacing: 12) {
                Text("到点提醒尚未配置完成")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                Text("以下权限或系统设置尚未完成，到时间可能无法响铃或锁屏提醒。请逐项设置，返回后会自动检查并恢复调度。")
                    .font(.system(size: 14))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                ForEach(viewModel.missingPermissions, id: \.self) { perm in
                    Button {
                        activePermissionRequest = perm
                    } label: {
                        Text("开启\(perm)")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(DakaColors.primary)
                            .padding(.vertical, 4)
                    }
                }

                HStack {
                    Spacer()
                    Button("稍后配置") {
                        permissionSetupDismissed = true
                    }
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(DakaColors.primary)
                }
            }
            .padding(24)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.2), radius: 16, x: 0, y: 8)
    }

    private func permissionAlertTitle(for permission: String) -> String {
        switch permission {
        case "系统闹钟": return "开启系统级闹钟（推荐）"
        case "后台刷新": return "开启后台 App 刷新"
        case "专注模式": return "配置专注模式与持续横幅"
        default: return "开启\(permission)"
        }
    }

    private func permissionExplanation(for permission: String) -> String {
        switch permission {
        case "系统闹钟":
            return "iOS 26 原生系统闹钟权限（AlarmKit）：授权后可在锁屏全屏弹出闹钟，并直接突破手机静音开关、睡眠与勿扰专注模式准时响铃。"
        case "通知", "通知声音", "锁屏通知":
            return "允许显示提醒通知、锁屏横幅和连续 90 秒接力响铃。建议在系统“设置 -> 通知 -> 打卡提醒”中开启“允许通知”“声音”“锁定屏幕”，并将“横幅样式”设为“持续显示”。"
        case "时效性通知":
            return "开启时效性通知有助于提醒在锁屏或摘要模式下及时送达，避免错过打卡窗口。"
        case "专注模式":
            return "若日常开启睡眠/勿扰等专注模式，请在“系统设置 -> 专注模式”中将“打卡提醒”加入允许通知的应用白名单。"
        case "后台刷新":
            return "允许系统在后台唤醒本应用检查打卡进度及触发 Server酱 家属通知。若开启低电量模式，系统会暂时挂起后台刷新。"
        default:
            return "开启前台实时巡检增强后，应用打开期间将按秒级巡检当前时段与到期通知；后台与锁屏定时响铃由 iOS 系统闹钟与本地通知统一接管。"
        }
    }

    private func handlePermissionAction(_ permission: String) {
        switch permission {
        case "通知":
            Task {
                let granted = await NotificationScheduler.shared.requestAuthorization()
                await viewModel.refreshCapabilityAndSchedule()
                if !granted {
                    openSystemAppSettings()
                }
            }
        case "系统闹钟":
            Task {
                let granted = await SystemAlarmScheduler.shared.requestAuthorizationIfAvailable()
                await viewModel.refreshCapabilityAndSchedule()
                if !granted {
                    openSystemAppSettings()
                }
            }
        case "后台增强":
            viewModel.setBackgroundEnhancementEnabled(true)
        default:
            openSystemAppSettings()
        }
    }

    private func openSystemAppSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }
}
