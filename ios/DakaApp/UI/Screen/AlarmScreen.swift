import SwiftUI

/// 全屏闹钟强提醒页面（1:1 复刻 Android AlarmActivity / AlarmScreen + 小屏与实时时钟适配）
struct AlarmScreen: View {
    let payload: AlarmManagerService.AlarmPayload
    let onGoSign: () -> Void
    let onDismiss: () -> Void
    let onSnooze: () -> Void

    @ObservedObject private var alarmService = AlarmManagerService.shared
    @State private var breathe: Bool = false
    @State private var now: Date = Date()

    private let clockTimer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        ZStack {
            Color(red: 0x16/255, green: 0x1A/255, blue: 0x2E/255)
                .ignoresSafeArea()

            LinearGradient(
                colors: [
                    Color(red: 0x21/255, green: 0x96/255, blue: 0xF3/255).opacity(0.85),
                    Color(red: 0x9C/255, green: 0x27/255, blue: 0xB0/255).opacity(0.75)
                ],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            .ignoresSafeArea()

            VStack(spacing: 20) {
                ZStack {
                    Text(DateUtils.clockFormatter.string(from: now))
                        .font(.system(size: 20, weight: .semibold).monospacedDigit())
                        .foregroundColor(.white.opacity(0.9))
                        .padding(.horizontal, 16)
                        .padding(.vertical, 6)
                        .background(Capsule().fill(Color.white.opacity(0.16)))

                    HStack {
                        Spacer()
                        Button {
                            DakaHaptics.medium()
                            onDismiss()
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "xmark")
                                    .font(.system(size: 13, weight: .bold))
                                Text("关闭")
                                    .font(.system(size: 13, weight: .semibold))
                            }
                            .foregroundColor(.white)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(Capsule().fill(Color.white.opacity(0.24)))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("关闭提醒界面")
                    }
                }
                .padding(.top, 8)

                if alarmService.shouldWarnLowVolume {
                    HStack(spacing: 6) {
                        Image(systemName: "speaker.slash.fill")
                            .font(.system(size: 13))
                        Text("当前媒体音量 \(alarmService.outputVolumePercent)%，请按音量+调高")
                            .font(.system(size: 13, weight: .medium))
                    }
                    .foregroundColor(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(Capsule().fill(Color.red.opacity(0.75)))
                }

                Spacer(minLength: 12)

                ZStack {
                    Circle()
                        .fill(Color.white.opacity(0.2))
                        .frame(width: 112, height: 112)

                    Text("🔔")
                        .font(.system(size: 64))
                        .scaleEffect(breathe ? 1.06 : 1.0)
                        .animation(
                            .easeInOut(duration: 1.0).repeatForever(autoreverses: true),
                            value: breathe
                        )
                }

                Text(payload.title)
                    .font(.system(size: 40, weight: .bold))
                    .foregroundColor(.white)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.65)

                if !payload.isScheduleReminder {
                    Text("当前已打卡 \(payload.signCount) 次")
                        .font(.system(size: 22, weight: .medium))
                        .foregroundColor(.white.opacity(0.92))
                }

                ScrollView(showsIndicators: false) {
                    Text(payload.message)
                        .font(.system(size: 18))
                        .foregroundColor(.white.opacity(0.88))
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 8)
                }
                .frame(maxHeight: 120)

                Spacer(minLength: 12)

                VStack(spacing: 14) {
                    let signApp = SettingsRepository.shared.signApp
                    let goTitle: String = {
                        if payload.isScheduleReminder { return "完成本次" }
                        if signApp.isManualOnly { return "去官方平台打卡" }
                        if signApp.isWebURL { return "打开打卡网页" }
                        return "去「\(signApp.shortDisplayName)」打卡"
                    }()
                    Button {
                        DakaHaptics.success()
                        onGoSign()
                    } label: {
                        Text(goTitle)
                            .font(.system(size: 22, weight: .bold))
                            .lineLimit(1)
                            .minimumScaleFactor(0.72)
                            .foregroundColor(.white)
                            .padding(.horizontal, 12)
                            .frame(maxWidth: .infinity)
                            .frame(height: 62)
                            .background(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(Color(red: 0x4C/255, green: 0xAF/255, blue: 0x50/255))
                            )
                    }

                    if payload.canSnooze {
                        Button {
                            DakaHaptics.warning()
                            onSnooze()
                        } label: {
                            Text("10分钟后提醒")
                                .font(.system(size: 18, weight: .bold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity)
                                .frame(height: 54)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .strokeBorder(Color.white.opacity(0.8), lineWidth: 1.5)
                                )
                        }
                    }

                    if !payload.isScheduleReminder {
                        Button {
                            DakaHaptics.medium()
                            onDismiss()
                        } label: {
                            Text("我知道了")
                                .font(.system(size: 20, weight: .bold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity)
                                .frame(height: 60)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(Color.white.opacity(0.22))
                                )
                        }
                    }
                }
                .padding(.bottom, 8)
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 20)
        }
        .onAppear {
            breathe = true
            now = Date()
            alarmService.refreshOutputVolume()
        }
        .onReceive(clockTimer) { date in
            now = date
        }
    }
}
