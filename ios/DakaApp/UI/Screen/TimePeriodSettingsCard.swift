import SwiftUI

/// 打卡规则与时间段设置卡片（1:1 对齐 Android v1.15：固定时段 / 早中晚+间隔 / 全天按次 + 最晚极限时间预览表 + 三级冲刺强提醒开关）
struct TimePeriodSettingsCardView: View {
    let ruleConfig: CheckInRuleConfig
    let periods: [TimePeriodSettings.PeriodConfig]
    let onSaveRuleConfig: (CheckInRuleConfig, Bool) -> Void
    let onApplyWidePreset: () -> Void
    let onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Void
    let onResetToDefault: () -> Void
    let onAddPeriod: () -> Void
    let onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Void

    @State private var showResetConfirm: Bool = false
    @State private var periodToDelete: TimePeriodSettings.PeriodConfig?
    @State private var showCustomMinInput: Bool = false
    @State private var customMinText: String = ""
    @State private var showCustomMaxInput: Bool = false
    @State private var customMaxText: String = ""
    @State private var showFlexWindowEditor: Bool = false
    @State private var flexStartHourText: String = "08"
    @State private var flexStartMinText: String = "00"
    @State private var flexEndHourText: String = "23"
    @State private var flexEndMinText: String = "59"
    @State private var ruleInputError: String?

    var body: some View {
        let mode = ruleConfig.resolvedMode()
        let isIntervalMode = mode != .fixed
        let survivalPreview = CheckInRuleEngine.computeFullTargetSurvivalDeadlines(
            config: ruleConfig,
            configuredPeriods: periods
        )

        M3Card(cornerRadius: 16) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("打卡规则与时间段")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(DakaColors.onSurfaceVariant)

                    Spacer()

                    if mode != .flexibleQuota {
                        Button {
                            DakaHaptics.warning()
                            showResetConfirm = true
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "arrow.clockwise")
                                    .font(.system(size: 12, weight: .semibold))
                                Text("重置")
                                    .font(.system(size: 12, weight: .semibold))
                            }
                            .foregroundColor(DakaColors.primary)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                        }
                    }
                }

                // 1. 规则模式三选一
                HStack(spacing: 6) {
                    ForEach(CheckInRuleMode.allCases, id: \.rawValue) { candidate in
                        let isSel = mode == candidate
                        Button {
                            guard candidate != mode else { return }
                            DakaHaptics.light()
                            var next = ruleConfig
                            next.mode = candidate.storageValue
                            if candidate != .fixed && next.minIntervalMinutes <= 0 {
                                next.minIntervalMinutes = CheckInRuleConfig.DEFAULT_MIN_INTERVAL_MINUTES
                            }
                            ruleInputError = nil
                            onSaveRuleConfig(next, candidate == .periodInterval)
                        } label: {
                            Text(candidate.displayName)
                                .font(.system(size: 12, weight: isSel ? .bold : .medium))
                                .foregroundColor(isSel ? DakaColors.onPrimaryContainer : DakaColors.onSurfaceVariant)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(
                                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                                        .fill(isSel ? DakaColors.primaryContainer : DakaColors.surfaceVariant)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }

                Text(modeDescription(mode))
                    .font(.system(size: 11))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                // 2. 间隔规则参数区（早中晚+间隔 / 全天按次）
                if isIntervalMode {
                    Divider()

                    // 2a. 最短间隔（必满）
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("相邻两次最短间隔（必满）")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundColor(DakaColors.onSurface)
                            Spacer()
                            Text(CheckInRuleEngine.formatDurationShort(ruleConfig.minIntervalMinutes))
                                .font(.system(size: 12, weight: .bold))
                                .foregroundColor(DakaColors.primary)
                        }

                        let minPresets: [(label: String, mins: Int)] = [
                            ("3小时", 180),
                            ("4小时", 240),
                            ("4时5分", 245)
                        ]
                        HStack(spacing: 6) {
                            ForEach(minPresets, id: \.mins) { item in
                                let isSel = !showCustomMinInput && ruleConfig.minIntervalMinutes == item.mins
                                chipButton(title: item.label, isSelected: isSel) {
                                    showCustomMinInput = false
                                    ruleInputError = nil
                                    var next = ruleConfig
                                    next.minIntervalMinutes = item.mins
                                    onSaveRuleConfig(next, false)
                                }
                            }
                            let isCustomMin = showCustomMinInput || !minPresets.contains(where: { $0.mins == ruleConfig.minIntervalMinutes })
                            chipButton(title: "自定义", isSelected: isCustomMin) {
                                customMinText = "\(ruleConfig.minIntervalMinutes)"
                                showCustomMinInput.toggle()
                                ruleInputError = nil
                            }
                        }

                        if showCustomMinInput {
                            HStack(spacing: 8) {
                                OutlinedLabeledField(
                                    label: "最短间隔(分钟，如240=4小时)",
                                    text: Binding(
                                        get: { customMinText },
                                        set: { customMinText = String($0.filter(\.isNumber).prefix(3)) }
                                    ),
                                    placeholder: "240",
                                    keyboardType: .numberPad
                                )
                                Button("保存") {
                                    guard let val = Int(customMinText), (30...CheckInRuleConfig.MAX_INTERVAL_CONFIG_MINUTES).contains(val) else {
                                        DakaHaptics.error()
                                        ruleInputError = "最短间隔请输入 30~720 分钟"
                                        return
                                    }
                                    var next = ruleConfig
                                    next.minIntervalMinutes = val
                                    showCustomMinInput = false
                                    ruleInputError = nil
                                    DakaKeyboardHelper.dismiss()
                                    onSaveRuleConfig(next, false)
                                }
                                .buttonStyle(PrimaryButtonStyle())
                            }
                        }
                    }

                    // 2b. 最长间隔（可选）
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("相邻两次最长间隔（可选）")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundColor(DakaColors.onSurface)
                            Spacer()
                            Text(CheckInRuleEngine.formatDurationShort(ruleConfig.maxIntervalMinutes))
                                .font(.system(size: 12, weight: .bold))
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }

                        let maxPresets: [(label: String, mins: Int)] = [
                            ("不限", 0),
                            ("4小时", 240),
                            ("6小时", 360)
                        ]
                        HStack(spacing: 6) {
                            ForEach(maxPresets, id: \.mins) { item in
                                let isSel = !showCustomMaxInput && ruleConfig.maxIntervalMinutes == item.mins
                                chipButton(title: item.label, isSelected: isSel) {
                                    showCustomMaxInput = false
                                    ruleInputError = nil
                                    var next = ruleConfig
                                    next.maxIntervalMinutes = item.mins
                                    onSaveRuleConfig(next, false)
                                }
                            }
                            let isCustomMax = showCustomMaxInput || !maxPresets.contains(where: { $0.mins == ruleConfig.maxIntervalMinutes })
                            chipButton(title: "自定义", isSelected: isCustomMax) {
                                customMaxText = ruleConfig.maxIntervalMinutes > 0 ? "\(ruleConfig.maxIntervalMinutes)" : "300"
                                showCustomMaxInput.toggle()
                                ruleInputError = nil
                            }
                        }

                        if showCustomMaxInput {
                            HStack(spacing: 8) {
                                OutlinedLabeledField(
                                    label: "最长间隔(分钟，0表示不限)",
                                    text: Binding(
                                        get: { customMaxText },
                                        set: { customMaxText = String($0.filter(\.isNumber).prefix(3)) }
                                    ),
                                    placeholder: "300",
                                    keyboardType: .numberPad
                                )
                                Button("保存") {
                                    guard let val = Int(customMaxText), (0...CheckInRuleConfig.MAX_INTERVAL_CONFIG_MINUTES).contains(val) else {
                                        DakaHaptics.error()
                                        ruleInputError = "最长间隔请输入 0~720 分钟"
                                        return
                                    }
                                    var next = ruleConfig
                                    next.maxIntervalMinutes = val
                                    showCustomMaxInput = false
                                    ruleInputError = nil
                                    DakaKeyboardHelper.dismiss()
                                    onSaveRuleConfig(next, false)
                                }
                                .buttonStyle(PrimaryButtonStyle())
                            }
                        }
                    }

                    // 2c. 全天按次专属配置（目标次数 + 每日可打卡总窗口）
                    if mode == .flexibleQuota {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("每日目标打卡次数")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundColor(DakaColors.onSurface)

                            HStack(spacing: 6) {
                                ForEach([2, 3, 4, 5], id: \.self) { cnt in
                                    chipButton(title: "\(cnt)次", isSelected: ruleConfig.dailyTargetCount == cnt) {
                                        var next = ruleConfig
                                        next.dailyTargetCount = cnt
                                        onSaveRuleConfig(next, false)
                                    }
                                }
                            }
                        }

                        VStack(alignment: .leading, spacing: 8) {
                            let windowStr = String(
                                format: "%02d:%02d - %02d:%02d",
                                ruleConfig.dayStartHour,
                                ruleConfig.dayStartMinute,
                                ruleConfig.dayEndHour,
                                ruleConfig.dayEndMinute
                            )
                            HStack {
                                Text("每日可打卡总窗口")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(DakaColors.onSurface)
                                Spacer()
                                Button {
                                    flexStartHourText = String(format: "%02d", ruleConfig.dayStartHour)
                                    flexStartMinText = String(format: "%02d", ruleConfig.dayStartMinute)
                                    flexEndHourText = String(format: "%02d", ruleConfig.dayEndHour)
                                    flexEndMinText = String(format: "%02d", ruleConfig.dayEndMinute)
                                    showFlexWindowEditor.toggle()
                                } label: {
                                    HStack(spacing: 4) {
                                        Text(windowStr)
                                            .font(.system(size: 12, weight: .bold).monospacedDigit())
                                        Image(systemName: "pencil")
                                            .font(.system(size: 11, weight: .semibold))
                                    }
                                    .foregroundColor(DakaColors.primary)
                                }
                                .buttonStyle(.plain)
                            }

                            HStack(spacing: 6) {
                                let winPresets: [(String, Int, Int, Int, Int)] = [
                                    ("08:00-23:59", 8, 0, 23, 59),
                                    ("06:00-22:00", 6, 0, 22, 0),
                                    ("08:00-20:00", 8, 0, 20, 0)
                                ]
                                ForEach(winPresets, id: \.0) { preset in
                                    let isSel = ruleConfig.dayStartHour == preset.1 &&
                                        ruleConfig.dayStartMinute == preset.2 &&
                                        ruleConfig.dayEndHour == preset.3 &&
                                        ruleConfig.dayEndMinute == preset.4
                                    chipButton(title: preset.0, isSelected: isSel) {
                                        var next = ruleConfig
                                        next.dayStartHour = preset.1
                                        next.dayStartMinute = preset.2
                                        next.dayEndHour = preset.3
                                        next.dayEndMinute = preset.4
                                        showFlexWindowEditor = false
                                        onSaveRuleConfig(next, false)
                                    }
                                }
                            }

                            if showFlexWindowEditor {
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack(spacing: 6) {
                                        Text("起")
                                            .font(.system(size: 12, weight: .semibold))
                                        miniTwoDigitBox(text: $flexStartHourText)
                                        Text(":")
                                        miniTwoDigitBox(text: $flexStartMinText)
                                        Text("止")
                                            .font(.system(size: 12, weight: .semibold))
                                            .padding(.leading, 6)
                                        miniTwoDigitBox(text: $flexEndHourText)
                                        Text(":")
                                        miniTwoDigitBox(text: $flexEndMinText)

                                        Button("确定") {
                                            saveFlexWindow()
                                        }
                                        .buttonStyle(PrimaryButtonStyle())
                                    }
                                }
                                .padding(10)
                                .background(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .fill(DakaColors.surfaceVariant)
                                )
                            }
                        }
                    }

                    if let err = ruleInputError {
                        Text(err)
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.error)
                    }

                    // 2d. 满 N 次最晚极限时间预览表 + 30/15/5 分钟冲刺强提醒开关
                    if !survivalPreview.isEmpty {
                        M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text("⏱ 打满今日 \(survivalPreview.count) 次最晚极限时间（倒推生死线）")
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundColor(DakaColors.onSurface)

                                ForEach(Array(survivalPreview.enumerated()), id: \.element.spec.stableId) { idx, item in
                                    let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(item.deadlineMillis)
                                    let isLast = idx == survivalPreview.count - 1
                                    HStack {
                                        Text(item.spec.name)
                                            .font(.system(size: 12, weight: .medium))
                                            .foregroundColor(DakaColors.onSurface)
                                        Spacer()
                                        Text(isLast ? "当日截止 \(limHm)" : "最晚 \(limHm)（超时少一次）")
                                            .font(.system(size: 12, weight: .bold).monospacedDigit())
                                            .foregroundColor(isLast ? DakaColors.primary : DakaColors.error)
                                    }
                                }

                                Divider()

                                Toggle(
                                    isOn: Binding(
                                        get: { ruleConfig.urgentDeadlineAlertEnabled },
                                        set: { enabled in
                                            DakaHaptics.light()
                                            var next = ruleConfig
                                            next.urgentDeadlineAlertEnabled = enabled
                                            onSaveRuleConfig(next, false)
                                        }
                                    )
                                ) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("临近极限时间冲刺强提醒")
                                            .font(.system(size: 13, weight: .semibold))
                                            .foregroundColor(DakaColors.onSurface)
                                        Text("在每档最晚极限前 30 / 15 / 5 分钟额外触发三级系统闹钟与通知预警")
                                            .font(.system(size: 11))
                                            .foregroundColor(DakaColors.onSurfaceVariant)
                                    }
                                }
                                .tint(DakaColors.primary)
                            }
                            .padding(12)
                        }
                    }
                }

                // 3. 时段列表（固定时段 & 早中晚+间隔 共用）
                if mode != .flexibleQuota {
                    if mode == .periodInterval && periods != CheckInRuleConfig.WIDE_THREE_PERIODS {
                        Button {
                            DakaHaptics.medium()
                            onApplyWidePreset()
                        } label: {
                            Text("一键套用标准早/中/晚极限时段（08:00-12:00 / 12:00-18:00 / 18:00-23:59）")
                                .font(.system(size: 12, weight: .semibold))
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())
                    }

                    ForEach(periods) { period in
                        PeriodConfigItemView(
                            period: period,
                            canDelete: periods.count > 1,
                            onEdit: { onEditPeriod(period) },
                            onDelete: {
                                DakaHaptics.warning()
                                periodToDelete = period
                            }
                        )
                    }

                    if periods.count < TimePeriodSettings.MAX_PERIODS {
                        Button(action: onAddPeriod) {
                            Text("新增时间段（不允许跨天/重叠）")
                                .font(.system(size: 13, weight: .semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                    }

                    M3Card(cornerRadius: 10, backgroundColor: DakaColors.tertiaryContainer) {
                        Text(
                            mode == .periodInterval
                                ? "💡 提示：每个时段的结束点即为该次最晚极限（如上午 08:00-12:00 表示超过 12:00 未打将失去早卡名额）；系统会自动结合 4 小时间隔倒推并锁定冷却期。"
                                : "💡 提示：点击每个时间段可以自定义起止时间范围"
                        )
                        .font(.system(size: 11))
                        .foregroundColor(DakaColors.onTertiaryContainer)
                        .padding(12)
                    }
                }
            }
            .padding(20)
        }
        .alert("重置为默认时间段？", isPresented: $showResetConfirm) {
            Button("取消", role: .cancel) {}
            Button("确认重置", role: .destructive) {
                DakaHaptics.warning()
                onResetToDefault()
            }
        } message: {
            Text(
                mode == .periodInterval
                    ? "将恢复早/中/晚标准极限时段（08:00-12:00 / 12:00-18:00 / 18:00-23:59），并重置今日打卡记录。"
                    : "将恢复默认的早上/下午/晚上三个时段，并重置今日打卡记录。"
            )
        }
        .alert(
            "删除时间段",
            isPresented: Binding(
                get: { periodToDelete != nil },
                set: { if !$0 { periodToDelete = nil } }
            ),
            presenting: periodToDelete
        ) { target in
            Button("取消", role: .cancel) {
                periodToDelete = nil
            }
            Button("删除", role: .destructive) {
                DakaHaptics.warning()
                onDeletePeriod(target)
                periodToDelete = nil
            }
        } message: { target in
            Text("确定要删除「\(target.name)」(\(target.getTimeRange())) 吗？")
        }
    }

    private func modeDescription(_ mode: CheckInRuleMode) -> String {
        switch mode {
        case .fixed:
            return "传统模式：在设定的固定时间段内完成打卡，不限制相邻两次打卡的时间间隔。"
        case .periodInterval:
            return "分段+间隔模式：按早/中/晚时段打卡，且相邻两次打卡必须满设定间隔（如 4 小时），系统自动防早打并在临近极限时间前强提醒。"
        case .flexibleQuota:
            return "全天按次模式：不划分固定早中晚，在每日总窗口内打满目标次数且相邻两次满足间隔要求即可。"
        }
    }

    private func chipButton(title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            DakaHaptics.light()
            action()
        } label: {
            Text(title)
                .font(.system(size: 12, weight: isSelected ? .bold : .medium))
                .foregroundColor(isSelected ? DakaColors.onPrimaryContainer : DakaColors.onSurfaceVariant)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(isSelected ? DakaColors.primaryContainer : DakaColors.surfaceVariant)
                )
        }
        .buttonStyle(.plain)
    }

    private func miniTwoDigitBox(text: Binding<String>) -> some View {
        TextField("00", text: Binding(
            get: { text.wrappedValue },
            set: { val in
                text.wrappedValue = TwoDigitInputHelper.sanitize(oldValue: text.wrappedValue, newValue: val)
                ruleInputError = nil
            }
        ))
        .keyboardType(.numberPad)
        .font(.system(size: 14, weight: .bold).monospacedDigit())
        .multilineTextAlignment(.center)
        .padding(.vertical, 6)
        .frame(width: 42)
        .background(
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(DakaColors.background)
        )
    }

    private func saveFlexWindow() {
        flexStartHourText = TwoDigitInputHelper.zeroPadded(flexStartHourText)
        flexStartMinText = TwoDigitInputHelper.zeroPadded(flexStartMinText)
        flexEndHourText = TwoDigitInputHelper.zeroPadded(flexEndHourText)
        flexEndMinText = TwoDigitInputHelper.zeroPadded(flexEndMinText)

        guard let sh = Int(flexStartHourText), (0...22).contains(sh),
              let sm = Int(flexStartMinText), (0...59).contains(sm),
              let eh = Int(flexEndHourText), (1...23).contains(eh),
              let em = Int(flexEndMinText), (0...59).contains(em) else {
            DakaHaptics.error()
            ruleInputError = "起止时间格式无效，请检查小时(00-23)与分钟(00-59)"
            return
        }
        if eh * 60 + em <= sh * 60 + sm + 60 {
            DakaHaptics.error()
            ruleInputError = "每日截止时间需至少晚于开始时间 1 小时"
            return
        }
        var next = ruleConfig
        next.dayStartHour = sh
        next.dayStartMinute = sm
        next.dayEndHour = eh
        next.dayEndMinute = em
        showFlexWindowEditor = false
        ruleInputError = nil
        DakaKeyboardHelper.dismiss()
        onSaveRuleConfig(next, false)
    }
}

struct PeriodConfigItemView: View {
    let period: TimePeriodSettings.PeriodConfig
    let canDelete: Bool
    let onEdit: () -> Void
    let onDelete: () -> Void

    var body: some View {
        M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
            HStack {
                Button(action: onEdit) {
                    HStack(spacing: 12) {
                        Image(systemName: "info.circle.fill")
                            .font(.system(size: 20))
                            .foregroundColor(DakaColors.primary)

                        VStack(alignment: .leading, spacing: 4) {
                            Text(period.name)
                                .font(.system(size: 16, weight: .medium))
                                .foregroundColor(DakaColors.onSurface)
                            Text(period.getTimeRange())
                                .font(.system(size: 14).monospacedDigit())
                                .foregroundColor(DakaColors.onSurfaceVariant)
                        }

                        Spacer()

                        Image(systemName: "pencil")
                            .font(.system(size: 16))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                Button(action: onDelete) {
                    Image(systemName: "trash.fill")
                        .font(.system(size: 16))
                        .foregroundColor(canDelete ? DakaColors.error : DakaColors.onSurfaceVariant.opacity(0.35))
                        .padding(.leading, 10)
                        .padding(.vertical, 6)
                }
                .buttonStyle(.plain)
                .disabled(!canDelete)
            }
            .padding(16)
        }
    }
}

/// 编辑时间段弹窗（1:1 复刻 EditPeriodDialog，智能覆盖两位数字 + 失焦补零 + 弹窗内冲突校验）
struct EditPeriodDialogView: View {
    let period: TimePeriodSettings.PeriodConfig
    let allPeriods: [TimePeriodSettings.PeriodConfig]
    let onConfirm: (TimePeriodSettings.PeriodConfig) -> Void
    let onDismiss: () -> Void

    private enum Field: Hashable {
        case name, startHour, startMinute, endHour, endMinute
    }

    @State private var name: String
    @State private var startHourText: String
    @State private var startMinuteText: String
    @State private var endHourText: String
    @State private var endMinuteText: String
    @State private var errorMessage: String?
    @State private var previousField: Field?
    @FocusState private var focusedField: Field?

    init(
        period: TimePeriodSettings.PeriodConfig,
        allPeriods: [TimePeriodSettings.PeriodConfig] = [],
        onConfirm: @escaping (TimePeriodSettings.PeriodConfig) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.period = period
        self.allPeriods = allPeriods
        self.onConfirm = onConfirm
        self.onDismiss = onDismiss
        _name = State(initialValue: period.name)
        _startHourText = State(initialValue: String(format: "%02d", period.startHour))
        _startMinuteText = State(initialValue: String(format: "%02d", period.startMinute))
        _endHourText = State(initialValue: String(format: "%02d", period.endHour))
        _endMinuteText = State(initialValue: String(format: "%02d", period.endMinute))
    }

    var body: some View {
        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(alignment: .leading, spacing: 14) {
                Text("编辑时间段")
                    .font(.system(size: 20, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                OutlinedLabeledField(label: "时段名称", text: $name)
                    .focused($focusedField, equals: .name)

                Divider()

                Text("开始时间")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                HStack(spacing: 8) {
                    twoDigitField(title: "时", text: $startHourText, field: .startHour, nextField: .startMinute)
                    Text(":").font(.system(size: 22, weight: .bold)).padding(.top, 14)
                    twoDigitField(title: "分", text: $startMinuteText, field: .startMinute, nextField: .endHour)
                }

                Text("结束时间")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                HStack(spacing: 8) {
                    twoDigitField(title: "时", text: $endHourText, field: .endHour, nextField: .endMinute)
                    Text(":").font(.system(size: 22, weight: .bold)).padding(.top, 14)
                    twoDigitField(title: "分", text: $endMinuteText, field: .endMinute, nextField: nil)
                }

                if let err = errorMessage {
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundColor(DakaColors.error)
                }

                HStack(spacing: 8) {
                    Button(action: onDismiss) {
                        Text("取消")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(OutlinedM3ButtonStyle())

                    Button {
                        validateAndSubmit()
                    } label: {
                        Text("确定")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                }
                .padding(.top, 4)
            }
            .padding(24)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
        .keyboardDoneToolbar()
        .onChange(of: focusedField) { newField in
            if let prev = previousField, prev != newField {
                padFieldIfNeeded(prev)
            }
            previousField = newField
        }
    }

    private func padFieldIfNeeded(_ field: Field) {
        switch field {
        case .startHour: startHourText = TwoDigitInputHelper.zeroPadded(startHourText)
        case .startMinute: startMinuteText = TwoDigitInputHelper.zeroPadded(startMinuteText)
        case .endHour: endHourText = TwoDigitInputHelper.zeroPadded(endHourText)
        case .endMinute: endMinuteText = TwoDigitInputHelper.zeroPadded(endMinuteText)
        case .name: break
        }
    }

    private func twoDigitField(
        title: String,
        text: Binding<String>,
        field: Field,
        nextField: Field?
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.system(size: 12))
                .foregroundColor(DakaColors.onSurfaceVariant)
            TextField("00", text: Binding(
                get: { text.wrappedValue },
                set: { val in
                    let oldVal = text.wrappedValue
                    let sanitized = TwoDigitInputHelper.sanitize(oldValue: oldVal, newValue: val)
                    text.wrappedValue = sanitized
                    errorMessage = nil
                    if sanitized.count == 2 && sanitized != oldVal {
                        focusedField = nextField
                    }
                }
            ))
            .keyboardType(.numberPad)
            .font(.system(size: 16, weight: .semibold).monospacedDigit())
            .focused($focusedField, equals: field)
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        focusedField == field ? DakaColors.primary : DakaColors.outline.opacity(0.6),
                        lineWidth: focusedField == field ? 1.5 : 1
                    )
            )
        }
        .frame(maxWidth: .infinity)
    }

    private func validateAndSubmit() {
        padFieldIfNeeded(.startHour)
        padFieldIfNeeded(.startMinute)
        padFieldIfNeeded(.endHour)
        padFieldIfNeeded(.endMinute)

        guard let sh = Int(startHourText), (0...23).contains(sh) else {
            DakaHaptics.error()
            errorMessage = "开始小时必须在0-23之间"
            return
        }
        guard let sm = Int(startMinuteText), (0...59).contains(sm) else {
            DakaHaptics.error()
            errorMessage = "开始分钟必须在0-59之间"
            return
        }
        guard let eh = Int(endHourText), (0...23).contains(eh) else {
            DakaHaptics.error()
            errorMessage = "结束小时必须在0-23之间"
            return
        }
        guard let em = Int(endMinuteText), (0...59).contains(em) else {
            DakaHaptics.error()
            errorMessage = "结束分钟必须在0-59之间"
            return
        }

        let newConfig = TimePeriodSettings.PeriodConfig(
            stableId: period.stableId,
            index: period.index,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            startHour: sh,
            startMinute: sm,
            endHour: eh,
            endMinute: em
        )

        if let err = TimePeriodSettings.validatePeriodStatic(newConfig) {
            DakaHaptics.error()
            errorMessage = err
            return
        }
        if !allPeriods.isEmpty, let overlapErr = TimePeriodSettings.validateNoOverlap(newConfig, all: allPeriods) {
            DakaHaptics.error()
            errorMessage = overlapErr
            return
        }

        DakaHaptics.success()
        onConfirm(newConfig)
    }
}
