import SwiftUI

/// 打卡时间段设置卡片与编辑对话框（1:1 复刻 TimePeriodSettingsCard.kt + 防误触确认）
struct TimePeriodSettingsCardView: View {
    let periods: [TimePeriodSettings.PeriodConfig]
    let onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Void
    let onResetToDefault: () -> Void
    let onAddPeriod: () -> Void
    let onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Void

    @State private var showResetConfirm: Bool = false
    @State private var periodToDelete: TimePeriodSettings.PeriodConfig?

    var body: some View {
        M3Card(cornerRadius: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("打卡时间段")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(DakaColors.onSurfaceVariant)

                    Spacer()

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
                    Text("💡 提示：点击每个时间段可以自定义时间范围")
                        .font(.system(size: 11))
                        .foregroundColor(DakaColors.onTertiaryContainer)
                        .padding(12)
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
            Text("将恢复默认的早上/下午/晚上三个时段，并重置今日打卡记录。")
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
