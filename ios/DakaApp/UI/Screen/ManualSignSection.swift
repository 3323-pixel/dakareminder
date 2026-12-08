import SwiftUI

/// 手动打卡卡片、防早打冷却拦截弹窗、实际打卡时间选择器与校准时间弹窗（1:1 对齐 Android v1.15）
struct ManualSignSectionView: View {
    let records: [ManualSignManager.PeriodRecord]
    let totalCount: Int
    let currentDate: Date
    let ruleConfig: CheckInRuleConfig
    let selectedSignApp: SignAppOption
    let onSignRequest: (Int) -> Void
    let onLaunchPlatform: (Int) -> Void
    let onCalibrateTime: (Int) -> Void

    var body: some View {
        let targetCount = records.count
        let nowMs = DateUtils.millis(currentDate)
        let isIntervalMode = ruleConfig.resolvedMode() != .fixed
        let maxAchievable = records.filter { rec in
            rec.completed || (!rec.impossibleToday && !rec.missedWindow && nowMs < (rec.latestDeadlineMillis ?? Int64.max))
        }.count

        M3Card {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("今日打卡")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(DakaColors.primary)
                        Text(ruleConfig.summarySubtitle())
                            .font(.system(size: 11, weight: .medium))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                    }
                    Spacer()
                    Text("\(totalCount) / \(targetCount)")
                        .font(.system(size: 22, weight: .bold).monospacedDigit())
                        .foregroundColor(progressColor(totalCount: totalCount, targetCount: targetCount))
                }

                // 间隔模式顶部生死线 / 名额降级实时警示条
                if isIntervalMode && targetCount > 0 && totalCount < targetCount {
                    if maxAchievable < targetCount {
                        let nextAvail = records.first { rec in
                            !rec.completed && !rec.impossibleToday && !rec.missedWindow && nowMs < (rec.latestDeadlineMillis ?? Int64.max)
                        }
                        M3Card(cornerRadius: 10, backgroundColor: DakaColors.errorContainer) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("⚠️ 已错过前序最晚极限时间，今日最多仅能打 \(maxAchievable)/\(targetCount) 次")
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundColor(DakaColors.onErrorContainer)
                                if let nextAvail, let survMs = nextAvail.survivalDeadlineMillis, survMs > 0 {
                                    let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survMs)
                                    let backdateTip = ruleConfig.resolvedMode() == .periodInterval
                                        ? "（如刚才已在截止前于官方平台打过，可点击对应项「补记已打」）"
                                        : ""
                                    Text("请务必在 \(limHm) 前完成「\(nextAvail.periodName)」，避免再少一次！\(backdateTip)")
                                        .font(.system(size: 11))
                                        .foregroundColor(DakaColors.onErrorContainer.opacity(0.92))
                                } else {
                                    let backdateTip = ruleConfig.resolvedMode() == .periodInterval
                                        ? "如实际已在截止前打卡，可点击「补记已打」补录。"
                                        : ""
                                    Text("今日剩余可打卡时间窗口已结束。\(backdateTip)")
                                        .font(.system(size: 11))
                                        .foregroundColor(DakaColors.onErrorContainer.opacity(0.92))
                                }
                            }
                            .padding(10)
                        }
                    } else if let nextTarget = records.first(where: { !$0.completed && !$0.impossibleToday && !$0.missedWindow }),
                              let survMs = nextTarget.survivalDeadlineMillis,
                              survMs > nowMs {
                        let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survMs)
                        let remainMin = max(Int64(1), (survMs - nowMs + 59_999) / 60_000)
                        let isUrgent = remainMin <= 30
                        M3Card(
                            cornerRadius: 10,
                            backgroundColor: isUrgent ? DakaColors.errorContainer : DakaColors.tertiaryContainer
                        ) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(
                                    isUrgent
                                        ? "🚨 紧急！「\(nextTarget.periodName)」最晚极限 \(limHm)（仅剩 \(remainMin) 分钟）"
                                        : "⏱ 「\(nextTarget.periodName)」最晚极限时间：\(limHm)"
                                )
                                .font(.system(size: 12, weight: .bold))
                                .foregroundColor(isUrgent ? DakaColors.onErrorContainer : DakaColors.onTertiaryContainer)

                                Text(
                                    isUrgent
                                        ? "超过 \(limHm) 今日将无法打满 \(targetCount) 次，请立即前往打卡并确认！"
                                        : "在 \(limHm) 前完成本次打卡，今日才能打满 \(targetCount) 次"
                                )
                                .font(.system(size: 11))
                                .foregroundColor(
                                    (isUrgent ? DakaColors.onErrorContainer : DakaColors.onTertiaryContainer).opacity(0.9)
                                )
                            }
                            .padding(10)
                        }
                    }
                }

                Divider()

                ForEach(records) { record in
                    ManualSignPeriodItemView(
                        record: record,
                        currentDate: currentDate,
                        ruleConfig: ruleConfig,
                        selectedSignApp: selectedSignApp,
                        onSign: { onSignRequest(record.periodIndex) },
                        onLaunchPlatform: { onLaunchPlatform(record.periodIndex) },
                        onCalibrateTime: { onCalibrateTime(record.periodIndex) }
                    )
                }
            }
            .padding(16)
        }
    }

    private func progressColor(totalCount: Int, targetCount: Int) -> Color {
        if totalCount == targetCount && targetCount > 0 {
            return DakaColors.primary
        } else if totalCount == 0 {
            return DakaColors.error
        } else {
            return DakaColors.tertiary
        }
    }
}

struct ManualSignPeriodItemView: View {
    let record: ManualSignManager.PeriodRecord
    let currentDate: Date
    let ruleConfig: CheckInRuleConfig
    let selectedSignApp: SignAppOption
    let onSign: () -> Void
    let onLaunchPlatform: () -> Void
    let onCalibrateTime: () -> Void

    var body: some View {
        let nowMs = DateUtils.millis(currentDate)
        let mode = ruleConfig.resolvedMode()
        let isIntervalMode = mode != .fixed
        let minGapMin = ruleConfig.effectiveMinIntervalMinutes()

        let isImpossible = !record.completed && record.impossibleToday
        let isPastDeadline: Bool = {
            if record.completed { return false }
            if record.missedWindow { return true }
            if let deadline = record.latestDeadlineMillis, deadline > 0 {
                return nowMs >= deadline
            }
            return false
        }()
        let waitingPrev = !record.completed && !isImpossible && !isPastDeadline && (record.waitingPreviousName != nil)
        let inCooldown: Bool = {
            guard !record.completed, !isImpossible, !isPastDeadline,
                  let earliest = record.earliestAllowedSignMillis else { return false }
            return nowMs < earliest
        }()
        let waitingBaseStart: Bool = {
            guard !record.completed, !isImpossible, !isPastDeadline, !waitingPrev, !inCooldown else { return false }
            guard mode == .periodInterval, record.periodIndex > 0, minGapMin > 0 else { return false }
            let baseStartMs = CheckInRuleEngine.combineMillis(
                day: currentDate,
                hour: record.baseStartHour,
                minute: record.baseStartMinute
            )
            return nowMs < baseStartMs
        }()

        let isReadyNow: Bool = {
            if record.completed || isImpossible || isPastDeadline || waitingPrev || inCooldown || waitingBaseStart {
                return false
            }
            if record.exactStartTriggerMillis > 0 {
                return nowMs >= record.exactStartTriggerMillis
            }
            return true
        }()

        let canBackdatePastPeriod = (mode == .periodInterval) && isPastDeadline && !isImpossible

        let actionText: String = {
            if isImpossible { return "今日不可达" }
            if canBackdatePastPeriod { return "补记已打" }
            if isPastDeadline { return "已过时段" }
            if waitingPrev { return "待前序完成" }
            if inCooldown, let unlockMs = record.earliestAllowedSignMillis {
                return "\(CheckInRuleEngine.formatMillisHm(unlockMs))可打"
            }
            if waitingBaseStart {
                return String(format: "%02d:%02d开始", record.baseStartHour, record.baseStartMinute)
            }
            if isReadyNow { return "确认已打" }
            return "提前确认"
        }()

        // 冷却期内允许点击弹出详细防早打说明与一键校准入口；补记已打也允许点击
        let isButtonInteractive: Bool = {
            if record.completed { return false }
            if canBackdatePastPeriod { return true }
            if inCooldown { return true }
            if isImpossible || isPastDeadline || waitingPrev || waitingBaseStart { return false }
            return true
        }()

        let isPrimaryVisual = isReadyNow || (!isIntervalMode && !isPastDeadline) || (mode == .flexibleQuota && record.periodIndex == 0 && !isPastDeadline && !isImpossible)

        let cardBg: Color = {
            if record.completed { return DakaColors.primaryContainer }
            if isReadyNow { return DakaColors.errorContainer }
            return DakaColors.surfaceVariant
        }()

        M3Card(cornerRadius: 12, backgroundColor: cardBg) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 6) {
                            Text(record.periodName)
                                .font(.system(size: 16, weight: .bold))
                                .foregroundColor(DakaColors.onSurface)

                            if !record.completed {
                                if isReadyNow {
                                    if isIntervalMode,
                                       let survMs = record.survivalDeadlineMillis,
                                       survMs > nowMs,
                                       (survMs - nowMs) <= 30 * 60_000 {
                                        let remMin = max(Int64(1), (survMs - nowMs + 59_999) / 60_000)
                                        statusBadge(text: "🚨 极限剩\(remMin)分", bg: DakaColors.error, fg: .white)
                                    } else {
                                        statusBadge(text: isIntervalMode ? "当前可打" : "当前时段", bg: DakaColors.error, fg: .white)
                                    }
                                } else if inCooldown, let unlockMs = record.earliestAllowedSignMillis {
                                    statusBadge(
                                        text: "⏳ \(CheckInRuleEngine.formatMillisHm(unlockMs)) 解锁",
                                        bg: DakaColors.tertiaryContainer,
                                        fg: DakaColors.onTertiaryContainer
                                    )
                                } else if isImpossible || isPastDeadline {
                                    statusBadge(
                                        text: isIntervalMode ? "已过极限" : "已过时段",
                                        bg: DakaColors.errorContainer,
                                        fg: DakaColors.onErrorContainer
                                    )
                                }
                            }
                        }

                        Text(subtitleText(mode: mode, isImpossible: isImpossible, isPastDeadline: isPastDeadline, minGapMin: minGapMin))
                            .font(.system(size: 12).monospacedDigit())
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        if inCooldown && !waitingPrev, let unlockMs = record.earliestAllowedSignMillis {
                            let remMin = max(Int64(1), (unlockMs - nowMs + 59_999) / 60_000)
                            Text("距上次未满\(CheckInRuleEngine.formatDurationShort(minGapMin))，还需等待 \(remMin) 分钟")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundColor(DakaColors.tertiary)
                        } else if let prevName = record.waitingPreviousName, !record.completed && !isPastDeadline && !isImpossible {
                            Text("需先完成「\(prevName)」后自动推算解锁时间")
                                .font(.system(size: 11))
                                .foregroundColor(DakaColors.onSurfaceVariant.opacity(0.85))
                        }

                        if record.completed, let signTime = record.signTime {
                            HStack(spacing: 8) {
                                Text("已于 \(formatSignTime(signTime)) 打卡")
                                    .font(.system(size: 11, weight: .semibold).monospacedDigit())
                                    .foregroundColor(DakaColors.primary)

                                if isIntervalMode {
                                    Button(action: onCalibrateTime) {
                                        HStack(spacing: 2) {
                                            Image(systemName: "clock.arrow.circlepath")
                                                .font(.system(size: 10, weight: .semibold))
                                            Text("校准时间")
                                                .font(.system(size: 11, weight: .semibold))
                                        }
                                        .foregroundColor(DakaColors.primary)
                                        .padding(.horizontal, 7)
                                        .padding(.vertical, 3)
                                        .background(
                                            Capsule().strokeBorder(DakaColors.primary.opacity(0.6), lineWidth: 1)
                                        )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }

                    Spacer(minLength: 4)

                    if record.completed {
                        Image(systemName: "checkmark.circle.fill")
                            .resizable()
                            .frame(width: 28, height: 28)
                            .foregroundColor(DakaColors.primary)
                    } else if !isReadyNow || selectedSignApp.isManualOnly {
                        if inCooldown || canBackdatePastPeriod {
                            Button(action: onSign) {
                                Text(actionText)
                                    .font(.system(size: 12, weight: .semibold))
                            }
                            .buttonStyle(OutlinedM3ButtonStyle(isEnabled: true))
                        } else {
                            Button(action: onSign) {
                                Text(actionText)
                                    .font(.system(size: 13, weight: .semibold))
                            }
                            .buttonStyle(PrimaryButtonStyle(isEnabled: isButtonInteractive && isPrimaryVisual))
                            .disabled(!isButtonInteractive)
                        }
                    }
                }

                // 当前可打且配置了外部平台时，并排提供「去官方平台」与「确认已打」
                if isReadyNow && !record.completed && !selectedSignApp.isManualOnly {
                    HStack(spacing: 8) {
                        Button(action: onLaunchPlatform) {
                            HStack(spacing: 4) {
                                Image(systemName: "arrow.up.forward.app")
                                    .font(.system(size: 12, weight: .semibold))
                                Text(selectedSignApp.goSignButtonTitle)
                                    .font(.system(size: 13, weight: .semibold))
                                    .lineLimit(1)
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())

                        Button(action: onSign) {
                            Text(actionText)
                                .font(.system(size: 13, weight: .semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle(isEnabled: true))
                    }
                }
            }
            .padding(14)
        }
    }

    private func statusBadge(text: String, bg: Color, fg: Color) -> some View {
        Text(text)
            .font(.system(size: 10, weight: .semibold).monospacedDigit())
            .foregroundColor(fg)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .fill(bg)
            )
    }

    private func subtitleText(
        mode: CheckInRuleMode,
        isImpossible: Bool,
        isPastDeadline: Bool,
        minGapMin: Int
    ) -> String {
        switch mode {
        case .fixed:
            return record.timeRange
        case .periodInterval:
            if record.completed {
                return "时段 \(record.baseTimeRange)"
            }
            if isImpossible {
                return "时段 \(record.baseTimeRange) · 距上次打卡间隔不足\(CheckInRuleEngine.formatDurationShort(minGapMin))"
            }
            if let surv = record.survivalDeadlineMillis, surv > 0 {
                let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(surv)
                if isPastDeadline {
                    return "时段 \(record.baseTimeRange) · 已超最晚极限 \(limHm)"
                }
                return "有效 \(record.timeRange) · 最晚极限 \(limHm)"
            }
            return record.timeRange
        case .flexibleQuota:
            if record.completed {
                return "已完成本次打卡"
            }
            if isImpossible {
                return "距今日截止已不足\(CheckInRuleEngine.formatDurationShort(minGapMin))，今日无法补满"
            }
            if let surv = record.survivalDeadlineMillis, surv > 0 {
                let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(surv)
                return "最晚极限 \(limHm)（超时将少打一次）"
            }
            return record.timeRange
        }
    }

    private func formatSignTime(_ millis: Int64) -> String {
        DateUtils.timeFormatter.string(from: DateUtils.dateFromMillis(millis))
    }
}

/// 算术验证码题库（保证两数均 >= 1 且总和严格 <= 10）
enum CaptchaMathGenerator {
    static let validPairs: [(Int, Int)] = {
        var pairs: [(Int, Int)] = []
        for a in 1...9 {
            for b in 1...(10 - a) {
                pairs.append((a, b))
            }
        }
        return pairs
    }()

    static func nextPair() -> (Int, Int) {
        validPairs.randomElement() ?? (3, 4)
    }
}

/// 算术验证码弹窗（支持间隔模式下「实际打卡时间」快捷选择与过点「补记已打」自定义 HH:mm）
struct CaptchaDialogView: View {
    let periodName: String
    let isSubmitting: Bool
    var title: String = "打卡验证"
    var subtitle: String? = nil
    var confirmButtonText: String = "确认打卡"
    var enableActualTimePicker: Bool = false
    var backdateBeforeMillis: Int64? = nil
    let onConfirm: (Int, Int64?) -> Void
    let onDismiss: () -> Void

    private enum TimePreset: Int, CaseIterable {
        case justNow = 0
        case fiveMinAgo = 5
        case tenMinAgo = 10
        case custom = -1

        var label: String {
            switch self {
            case .justNow: return "刚刚"
            case .fiveMinAgo: return "5分前"
            case .tenMinAgo: return "10分前"
            case .custom: return "自定义"
            }
        }
    }

    private enum FocusField: Hashable {
        case customHour, customMinute, answer
    }

    @State private var num1: Int
    @State private var num2: Int
    @State private var userAnswer: String = ""
    @State private var showError: Bool = false
    @State private var timeErrorMessage: String? = nil
    @State private var shakeAttempts: CGFloat = 0
    @State private var selectedTimePreset: TimePreset
    @State private var customHourText: String
    @State private var customMinuteText: String
    @FocusState private var focusedField: FocusField?

    init(
        periodName: String = "",
        isSubmitting: Bool = false,
        title: String = "打卡验证",
        subtitle: String? = nil,
        confirmButtonText: String = "确认打卡",
        enableActualTimePicker: Bool = false,
        backdateBeforeMillis: Int64? = nil,
        onConfirm: @escaping (Int, Int64?) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.periodName = periodName
        self.isSubmitting = isSubmitting
        self.title = backdateBeforeMillis != nil ? "补记已打验证" : title
        self.subtitle = subtitle
        self.confirmButtonText = backdateBeforeMillis != nil ? "确认补记" : confirmButtonText
        self.enableActualTimePicker = enableActualTimePicker || (backdateBeforeMillis != nil)
        self.backdateBeforeMillis = backdateBeforeMillis
        self.onConfirm = onConfirm
        self.onDismiss = onDismiss

        let pair = CaptchaMathGenerator.nextPair()
        _num1 = State(initialValue: pair.0)
        _num2 = State(initialValue: pair.1)

        if let cutoff = backdateBeforeMillis {
            let suggestedMs = max(cutoff - 10 * 60_000, CheckInRuleEngine.combineMillis(day: Date(), hour: 8, minute: 0))
            let hm = CheckInRuleEngine.hourMinute(fromMillis: suggestedMs)
            _selectedTimePreset = State(initialValue: .custom)
            _customHourText = State(initialValue: String(format: "%02d", hm.hour))
            _customMinuteText = State(initialValue: String(format: "%02d", hm.minute))
        } else {
            let hm = DateUtils.hourMinute(from: Date())
            _selectedTimePreset = State(initialValue: .justNow)
            _customHourText = State(initialValue: String(format: "%02d", hm.hour))
            _customMinuteText = State(initialValue: String(format: "%02d", hm.minute))
        }
    }

    private var correctAnswer: Int { num1 + num2 }
    private var canSubmit: Bool { !userAnswer.trimmingCharacters(in: .whitespaces).isEmpty && !isSubmitting }
    private var resolvedSubtitle: String {
        if let subtitle, !subtitle.isEmpty { return subtitle }
        if let cutoff = backdateBeforeMillis {
            let limHm = CheckInRuleEngine.formatSurvivalDeadlineHm(cutoff)
            return "请填写「\(periodName)」在官方平台的真实打卡时间（须早于 \(limHm)）并完成计算题"
        }
        return periodName.isEmpty ? "请完成以下计算题以确认打卡" : "请完成以下计算题以确认「\(periodName)」打卡"
    }

    var body: some View {
        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(spacing: 14) {
                Text(title)
                    .font(.system(size: 20, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                Text(resolvedSubtitle)
                    .font(.system(size: 13))
                    .foregroundColor(DakaColors.onSurfaceVariant)
                    .multilineTextAlignment(.center)

                if enableActualTimePicker {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(backdateBeforeMillis != nil ? "官方平台实际打卡时间（必填）" : "官方平台实际打卡时间（用于精确推算下次4小时解锁）")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        if backdateBeforeMillis == nil {
                            HStack(spacing: 6) {
                                ForEach(TimePreset.allCases, id: \.rawValue) { preset in
                                    let isSel = selectedTimePreset == preset
                                    Button {
                                        DakaHaptics.light()
                                        selectedTimePreset = preset
                                        timeErrorMessage = nil
                                    } label: {
                                        Text(preset.label)
                                            .font(.system(size: 12, weight: isSel ? .bold : .medium))
                                            .foregroundColor(isSel ? DakaColors.onPrimaryContainer : DakaColors.onSurfaceVariant)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 7)
                                            .background(
                                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                                    .fill(isSel ? DakaColors.primaryContainer : DakaColors.surfaceVariant)
                                            )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }

                        if selectedTimePreset == .custom || backdateBeforeMillis != nil {
                            HStack(spacing: 8) {
                                compactTimeField(
                                    placeholder: "时",
                                    text: $customHourText,
                                    field: .customHour,
                                    nextField: .customMinute
                                )
                                Text(":")
                                    .font(.system(size: 18, weight: .bold))
                                compactTimeField(
                                    placeholder: "分",
                                    text: $customMinuteText,
                                    field: .customMinute,
                                    nextField: .answer
                                )
                            }
                        }

                        if let tErr = timeErrorMessage {
                            Text(tErr)
                                .font(.system(size: 11))
                                .foregroundColor(DakaColors.error)
                        }
                    }
                    .padding(10)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(DakaColors.surfaceVariant.opacity(0.55))
                    )
                }

                Text("\(num1) + \(num2) = ?")
                    .font(.system(size: 30, weight: .bold).monospacedDigit())
                    .foregroundColor(DakaColors.primary)
                    .padding(18)
                    .frame(maxWidth: .infinity)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(DakaColors.primaryContainer)
                    )

                VStack(alignment: .leading, spacing: 4) {
                    Text("请输入答案")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(showError ? DakaColors.error : DakaColors.onSurfaceVariant)
                    TextField("请输入计算结果", text: Binding(
                        get: { userAnswer },
                        set: { newValue in
                            userAnswer = String(newValue.filter(\.isNumber).prefix(2))
                            showError = false
                        }
                    ))
                    .keyboardType(.numberPad)
                    .focused($focusedField, equals: .answer)
                    .font(.system(size: 18, weight: .semibold).monospacedDigit())
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(showError ? DakaColors.error : DakaColors.outline.opacity(0.6), lineWidth: 1)
                            .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(DakaColors.background))
                    )
                    .modifier(CaptchaShakeEffect(animatableData: shakeAttempts))
                }

                if showError {
                    Text("答案错误，已清空，请重新输入")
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
                        submitAnswer()
                    } label: {
                        Text(isSubmitting ? "提交中..." : confirmButtonText)
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle(isEnabled: canSubmit))
                    .disabled(!canSubmit)
                }
            }
            .padding(22)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Button("收起键盘") {
                    focusedField = nil
                }
                .foregroundColor(DakaColors.onSurfaceVariant)
                Spacer()
                Button(confirmButtonText) {
                    submitAnswer()
                }
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(canSubmit ? DakaColors.primary : DakaColors.onSurfaceVariant.opacity(0.4))
                .disabled(!canSubmit)
            }
        }
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                focusedField = .answer
            }
        }
    }

    private func compactTimeField(
        placeholder: String,
        text: Binding<String>,
        field: FocusField,
        nextField: FocusField?
    ) -> some View {
        TextField(placeholder, text: Binding(
            get: { text.wrappedValue },
            set: { val in
                let oldVal = text.wrappedValue
                let sanitized = TwoDigitInputHelper.sanitize(oldValue: oldVal, newValue: val)
                text.wrappedValue = sanitized
                timeErrorMessage = nil
                if sanitized.count == 2 && sanitized != oldVal {
                    focusedField = nextField
                }
            }
        ))
        .keyboardType(.numberPad)
        .focused($focusedField, equals: field)
        .font(.system(size: 16, weight: .bold).monospacedDigit())
        .multilineTextAlignment(.center)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(DakaColors.background)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(focusedField == field ? DakaColors.primary : DakaColors.outline.opacity(0.5), lineWidth: 1)
                )
        )
    }

    private enum TimePickOutcome {
        case ok(Int64?)
        case invalid(String)
    }

    private func resolveSelectedTimestamp() -> TimePickOutcome {
        guard enableActualTimePicker else { return .ok(nil) }
        let now = Date()
        let nowMs = DateUtils.millis(now)
        if backdateBeforeMillis == nil {
            switch selectedTimePreset {
            case .justNow:
                return .ok(nil)
            case .fiveMinAgo:
                let startOfDay = CheckInRuleEngine.combineMillis(day: now, hour: 0, minute: 0)
                return .ok(max(startOfDay, nowMs - 5 * 60_000))
            case .tenMinAgo:
                let startOfDay = CheckInRuleEngine.combineMillis(day: now, hour: 0, minute: 0)
                return .ok(max(startOfDay, nowMs - 10 * 60_000))
            case .custom:
                break
            }
        }
        customHourText = TwoDigitInputHelper.zeroPadded(customHourText)
        customMinuteText = TwoDigitInputHelper.zeroPadded(customMinuteText)
        guard let h = Int(customHourText), (0...23).contains(h) else {
            return .invalid("小时须在 00-23 之间")
        }
        guard let m = Int(customMinuteText), (0...59).contains(m) else {
            return .invalid("分钟须在 00-59 之间")
        }
        let candidateMs = CheckInRuleEngine.combineMillis(day: now, hour: h, minute: m, second: 0)
        return .ok(candidateMs)
    }

    private func submitAnswer() {
        guard let val = Int(userAnswer.trimmingCharacters(in: .whitespaces)), val == correctAnswer else {
            DakaHaptics.error()
            showError = true
            userAnswer = ""
            withAnimation(.default) {
                shakeAttempts += 1
            }
            focusedField = .answer
            return
        }

        switch resolveSelectedTimestamp() {
        case .ok(let customMs):
            DakaHaptics.success()
            focusedField = nil
            onConfirm(correctAnswer, customMs)
        case .invalid(let errMsg):
            DakaHaptics.error()
            timeErrorMessage = errMsg
        }
    }
}

/// 防早打冷却期拦截弹窗（显示上次时间、精确解锁时刻及一键校准上次时间入口）
struct CooldownGuardDialogView: View {
    let info: DakaViewModel.CooldownGuardInfo
    let onCalibratePrevious: (() -> Void)?
    let onDismiss: () -> Void

    var body: some View {
        let nowMs = DateUtils.millis()
        let prevHm = CheckInRuleEngine.formatMillisHm(info.previousSignMillis)
        let unlockHm = CheckInRuleEngine.formatMillisHm(info.unlockAtMillis)
        let durText = CheckInRuleEngine.formatDurationShort(info.requiredMinutes)
        let remainMin = max(Int64(1), (info.unlockAtMillis - nowMs + 59_999) / 60_000)

        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Image(systemName: "hourglass.badge.plus")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundColor(DakaColors.error)
                    Text("未满\(durText)间隔，请勿早打")
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(DakaColors.onSurface)
                }

                M3Card(cornerRadius: 12, backgroundColor: DakaColors.errorContainer) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("上次打卡时间：\(prevHm)")
                            .font(.system(size: 13, weight: .medium).monospacedDigit())
                            .foregroundColor(DakaColors.onErrorContainer)
                        Text("规则最短间隔：\(durText)")
                            .font(.system(size: 13, weight: .medium))
                            .foregroundColor(DakaColors.onErrorContainer)
                        Text("最早可打时间：\(unlockHm)（还需等 \(remainMin) 分钟）")
                            .font(.system(size: 14, weight: .bold).monospacedDigit())
                            .foregroundColor(DakaColors.onErrorContainer)
                    }
                    .padding(12)
                }

                Text("「\(info.slotName)」当前处于间隔冷却保护中。提前前往官方平台打卡可能导致该次记录不计入有效次数，请等待 \(unlockHm) 系统闹钟响起后再打卡。")
                    .font(.system(size: 13))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                VStack(spacing: 8) {
                    if let onCalibratePrevious {
                        Button(action: onCalibratePrevious) {
                            Text("上次时间记晚了？去校准上次时间")
                                .font(.system(size: 13, weight: .semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(OutlinedM3ButtonStyle())
                    }

                    Button(action: onDismiss) {
                        Text("我知道了，等 \(unlockHm) 再打")
                            .font(.system(size: 14, weight: .semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                }
            }
            .padding(22)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
    }
}

/// 已完成打卡项的时间校准弹窗（双向校验前后间隔并立即重算后续闹钟）
struct CalibrateSignTimeDialogView: View {
    let record: ManualSignManager.PeriodRecord
    let onConfirm: (Int64) -> Void
    let onDismiss: () -> Void

    private enum Field: Hashable {
        case hour, minute
    }

    @State private var hourText: String
    @State private var minuteText: String
    @State private var errorText: String?
    @FocusState private var focusedField: Field?

    init(
        record: ManualSignManager.PeriodRecord,
        onConfirm: @escaping (Int64) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.record = record
        self.onConfirm = onConfirm
        self.onDismiss = onDismiss
        let baseMs = record.signTime ?? DateUtils.millis()
        let hm = CheckInRuleEngine.hourMinute(fromMillis: baseMs)
        _hourText = State(initialValue: String(format: "%02d", hm.hour))
        _minuteText = State(initialValue: String(format: "%02d", hm.minute))
    }

    var body: some View {
        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(alignment: .leading, spacing: 14) {
                Text("校准「\(record.periodName)」打卡时间")
                    .font(.system(size: 19, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                Text("请填写您在官方平台完成该次打卡的真实时间（HH:mm），保存后将自动重新推算下一次可打时刻与提醒闹钟。")
                    .font(.system(size: 13))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                HStack(spacing: 8) {
                    timeInputBox(title: "小时 (00-23)", text: $hourText, field: .hour, next: .minute)
                    Text(":")
                        .font(.system(size: 22, weight: .bold))
                        .padding(.top, 16)
                    timeInputBox(title: "分钟 (00-59)", text: $minuteText, field: .minute, next: nil)
                }

                if let err = errorText {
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
                        submit()
                    } label: {
                        Text("保存并重算")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                }
                .padding(.top, 4)
            }
            .padding(22)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
        .keyboardDoneToolbar()
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                focusedField = .hour
            }
        }
    }

    private func timeInputBox(title: String, text: Binding<String>, field: Field, next: Field?) -> some View {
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
                    errorText = nil
                    if sanitized.count == 2 && sanitized != oldVal {
                        focusedField = next
                    }
                }
            ))
            .keyboardType(.numberPad)
            .focused($focusedField, equals: field)
            .font(.system(size: 18, weight: .bold).monospacedDigit())
            .multilineTextAlignment(.center)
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

    private func submit() {
        hourText = TwoDigitInputHelper.zeroPadded(hourText)
        minuteText = TwoDigitInputHelper.zeroPadded(minuteText)
        guard let h = Int(hourText), (0...23).contains(h) else {
            DakaHaptics.error()
            errorText = "小时必须在 00-23 之间"
            return
        }
        guard let m = Int(minuteText), (0...59).contains(m) else {
            DakaHaptics.error()
            errorText = "分钟必须在 00-59 之间"
            return
        }
        let targetMs = CheckInRuleEngine.combineMillis(day: Date(), hour: h, minute: m, second: 0)
        focusedField = nil
        onConfirm(targetMs)
    }
}

private struct CaptchaShakeEffect: GeometryEffect {
    var animatableData: CGFloat
    func effectValue(size: CGSize) -> ProjectionTransform {
        let offset = sin(animatableData * .pi * 4) * 8
        return ProjectionTransform(CGAffineTransform(translationX: offset, y: 0))
    }
}
