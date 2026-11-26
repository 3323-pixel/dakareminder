import SwiftUI

/// 手动打卡卡片与算术验证码弹窗（整合当前时段闪烁提示 + 直达外部平台 + 验证码闭环）
struct ManualSignSectionView: View {
    let records: [ManualSignManager.PeriodRecord]
    let totalCount: Int
    let currentDate: Date
    let selectedSignApp: SignAppOption
    let onSignRequest: (Int) -> Void
    let onLaunchPlatform: (Int) -> Void

    var body: some View {
        let targetCount = records.count
        M3Card {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("今日打卡")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(DakaColors.primary)
                    Spacer()
                    Text("\(totalCount) / \(targetCount)")
                        .font(.system(size: 22, weight: .bold).monospacedDigit())
                        .foregroundColor(progressColor(totalCount: totalCount, targetCount: targetCount))
                }

                Divider()

                ForEach(records) { record in
                    ManualSignPeriodItemView(
                        record: record,
                        currentDate: currentDate,
                        selectedSignApp: selectedSignApp,
                        onSign: { onSignRequest(record.periodIndex) },
                        onLaunchPlatform: { onLaunchPlatform(record.periodIndex) }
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
    let selectedSignApp: SignAppOption
    let onSign: () -> Void
    let onLaunchPlatform: () -> Void

    var body: some View {
        let inPeriod = isInPeriodRange(currentDate: currentDate, timeRange: record.timeRange)
        let canConfirm = !isPastPeriod(currentDate: currentDate, timeRange: record.timeRange)
        let actionText: String = {
            if inPeriod { return "确认已打" }
            if canConfirm { return "提前确认" }
            return "已过时段"
        }()

        let cardBg: Color = {
            if record.completed { return DakaColors.primaryContainer }
            if inPeriod { return DakaColors.errorContainer }
            return DakaColors.surfaceVariant
        }()

        M3Card(cornerRadius: 12, backgroundColor: cardBg) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 8) {
                            Text(record.periodName)
                                .font(.system(size: 16, weight: .bold))
                                .foregroundColor(DakaColors.onSurface)

                            if inPeriod && !record.completed {
                                Text("当前时段")
                                    .font(.system(size: 10, weight: .semibold))
                                    .foregroundColor(.white)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(
                                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                                            .fill(DakaColors.error)
                                    )
                            }
                        }

                        Text(record.timeRange)
                            .font(.system(size: 12).monospacedDigit())
                            .foregroundColor(DakaColors.onSurfaceVariant)

                        if record.completed, let signTime = record.signTime {
                            Text("已于 \(formatSignTime(signTime)) 确认")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundColor(DakaColors.primary)
                        }
                    }

                    Spacer()

                    if record.completed {
                        Image(systemName: "checkmark.circle.fill")
                            .resizable()
                            .frame(width: 28, height: 28)
                            .foregroundColor(DakaColors.primary)
                    } else if !inPeriod || selectedSignApp.isManualOnly {
                        Button(action: onSign) {
                            Text(actionText)
                                .font(.system(size: 13, weight: .semibold))
                        }
                        .buttonStyle(PrimaryButtonStyle(isEnabled: canConfirm))
                        .disabled(!canConfirm)
                    }
                }

                // 当前未完成时段且配置了外部平台时，并排提供「去官方平台」与「确认已打」
                if inPeriod && !record.completed && !selectedSignApp.isManualOnly {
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
                        .buttonStyle(PrimaryButtonStyle(isEnabled: canConfirm))
                        .disabled(!canConfirm)
                    }
                }
            }
            .padding(14)
        }
    }

    private func formatSignTime(_ millis: Int64) -> String {
        DateUtils.timeFormatter.string(from: DateUtils.dateFromMillis(millis))
    }

    private func parseTimeRange(_ timeRange: String) -> (startSec: Int, endSec: Int)? {
        let parts = timeRange.split(separator: "-")
        guard parts.count == 2 else { return nil }
        let sParts = parts[0].trimmingCharacters(in: .whitespaces).split(separator: ":")
        let eParts = parts[1].trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard sParts.count == 2, eParts.count == 2,
              let sh = Int(sParts[0]), let sm = Int(sParts[1]),
              let eh = Int(eParts[0]), let em = Int(eParts[1]) else {
            return nil
        }
        return (sh * 3600 + sm * 60, eh * 3600 + em * 60)
    }

    private func isInPeriodRange(currentDate: Date, timeRange: String) -> Bool {
        guard let range = parseTimeRange(timeRange) else { return false }
        let hm = DateUtils.hourMinute(from: currentDate)
        let nowSec = hm.hour * 3600 + hm.minute * 60 + hm.second
        return nowSec >= range.startSec && nowSec <= range.endSec
    }

    private func isPastPeriod(currentDate: Date, timeRange: String) -> Bool {
        guard let range = parseTimeRange(timeRange) else { return false }
        let hm = DateUtils.hourMinute(from: currentDate)
        let nowSec = hm.hour * 3600 + hm.minute * 60 + hm.second
        return nowSec > range.endSec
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

/// 算术验证码弹窗（1:1 复刻 CaptchaDialog + iOS 自动聚焦/震动抖动/键盘确认）
struct CaptchaDialogView: View {
    let periodName: String
    let isSubmitting: Bool
    var title: String = "打卡验证"
    var subtitle: String? = nil
    var confirmButtonText: String = "确认打卡"
    let onConfirm: (Int) -> Void
    let onDismiss: () -> Void

    @State private var num1: Int
    @State private var num2: Int
    @State private var userAnswer: String = ""
    @State private var showError: Bool = false
    @State private var shakeAttempts: CGFloat = 0
    @FocusState private var answerFocused: Bool

    init(
        periodName: String = "",
        isSubmitting: Bool = false,
        title: String = "打卡验证",
        subtitle: String? = nil,
        confirmButtonText: String = "确认打卡",
        onConfirm: @escaping (Int) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.periodName = periodName
        self.isSubmitting = isSubmitting
        self.title = title
        self.subtitle = subtitle
        self.confirmButtonText = confirmButtonText
        self.onConfirm = onConfirm
        self.onDismiss = onDismiss
        let pair = CaptchaMathGenerator.nextPair()
        _num1 = State(initialValue: pair.0)
        _num2 = State(initialValue: pair.1)
    }

    private var correctAnswer: Int { num1 + num2 }
    private var canSubmit: Bool { !userAnswer.trimmingCharacters(in: .whitespaces).isEmpty && !isSubmitting }
    private var resolvedSubtitle: String {
        if let subtitle, !subtitle.isEmpty { return subtitle }
        return periodName.isEmpty ? "请完成以下计算题以确认打卡" : "请完成以下计算题以确认「\(periodName)」打卡"
    }

    var body: some View {
        M3Card(cornerRadius: 16, backgroundColor: DakaColors.background) {
            VStack(spacing: 16) {
                Text(title)
                    .font(.system(size: 20, weight: .bold))
                    .foregroundColor(DakaColors.onSurface)

                Text(resolvedSubtitle)
                    .font(.system(size: 14))
                    .foregroundColor(DakaColors.onSurfaceVariant)
                    .multilineTextAlignment(.center)

                Text("\(num1) + \(num2) = ?")
                    .font(.system(size: 32, weight: .bold).monospacedDigit())
                    .foregroundColor(DakaColors.primary)
                    .padding(22)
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
                    .focused($answerFocused)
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
            .padding(24)
        }
        .padding(.horizontal, 24)
        .shadow(color: .black.opacity(0.25), radius: 20, x: 0, y: 10)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Button("收起键盘") {
                    answerFocused = false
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
                answerFocused = true
            }
        }
    }

    private func submitAnswer() {
        if let val = Int(userAnswer.trimmingCharacters(in: .whitespaces)), val == correctAnswer {
            DakaHaptics.success()
            answerFocused = false
            onConfirm(correctAnswer)
        } else {
            DakaHaptics.error()
            showError = true
            userAnswer = ""
            withAnimation(.default) {
                shakeAttempts += 1
            }
            answerFocused = true
        }
    }
}

private struct CaptchaShakeEffect: GeometryEffect {
    var animatableData: CGFloat
    func effectValue(size: CGSize) -> ProjectionTransform {
        let offset = sin(animatableData * .pi * 4) * 8
        return ProjectionTransform(CGAffineTransform(translationX: offset, y: 0))
    }
}
