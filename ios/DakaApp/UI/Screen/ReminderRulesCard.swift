import SwiftUI

/// 提醒规则卡片（1:1 复刻 Android ReminderRulesCard.kt）
struct ReminderRulesCardView: View {
    let currentDate: Date
    let timePeriods: [TimePeriodSettings.PeriodConfig]
    let completedIndices: Set<Int>

    var body: some View {
        let periods = timePeriods.isEmpty ? TimePeriodSettings.DEFAULT_PERIODS : timePeriods

        M3Card {
            VStack(alignment: .leading, spacing: 8) {
                Text("提醒规则")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundColor(DakaColors.onSurfaceVariant)

                ForEach(periods) { period in
                    let isActive = period.isActive(at: currentDate)
                    let isCompleted = completedIndices.contains(period.index)
                    let shouldNotify = !isCompleted

                    RuleItemRow(
                        timeRange: "\(period.getStartTime()) - \(period.getEndTime())",
                        shouldNotify: shouldNotify,
                        isActive: isActive,
                        periodName: period.name
                    )
                }
            }
            .padding(16)
        }
    }
}

private struct RuleItemRow: View {
    let timeRange: String
    let shouldNotify: Bool
    let isActive: Bool
    let periodName: String

    @State private var pulse: Bool = false

    var body: some View {
        let activeUncompleted = isActive && shouldNotify
        let bgColor: Color = {
            if activeUncompleted { return DakaColors.errorContainer }
            if !shouldNotify { return DakaColors.surfaceVariant }
            return DakaColors.background
        }()

        HStack {
            VStack(alignment: .leading, spacing: 2) {
                if !periodName.isEmpty {
                    Text(periodName)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundColor(activeUncompleted ? DakaColors.onErrorContainer : DakaColors.onSurfaceVariant)
                }
                Text(timeRange)
                    .font(.system(size: 13))
                    .foregroundColor(activeUncompleted ? DakaColors.onErrorContainer : DakaColors.onSurface)
            }

            Spacer()

            if !shouldNotify {
                Text("已完成")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundColor(DakaColors.primary)
            } else if isActive {
                Text("当前时段")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(DakaColors.error)
            } else {
                Text("待打卡")
                    .font(.system(size: 11))
                    .foregroundColor(DakaColors.onSurfaceVariant)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(bgColor)
        )
        .opacity(activeUncompleted ? (pulse ? 0.35 : 1.0) : 1.0)
        .animation(
            activeUncompleted
                ? .linear(duration: 1.0).repeatForever(autoreverses: true)
                : .default,
            value: pulse
        )
        .onAppear {
            pulse = activeUncompleted
        }
        .onChange(of: activeUncompleted) { newVal in
            pulse = newVal
        }
    }
}
