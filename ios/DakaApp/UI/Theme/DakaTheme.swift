import SwiftUI
import UIKit

/// 1:1 对齐 Android Material 3 DakaTheme 配色与通用组件样式
enum DakaColors {
    static let primary = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x81/255, green: 0xC7/255, blue: 0x84/255, alpha: 1)
            : UIColor(red: 0x4C/255, green: 0xAF/255, blue: 0x50/255, alpha: 1) // #4CAF50
    })

    static let onPrimary = Color.white

    static let primaryContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x1B/255, green: 0x43/255, blue: 0x1E/255, alpha: 1)
            : UIColor(red: 0xC8/255, green: 0xE6/255, blue: 0xC9/255, alpha: 1)
    })

    static let onPrimaryContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xC8/255, green: 0xE6/255, blue: 0xC9/255, alpha: 1)
            : UIColor(red: 0x09/255, green: 0x2E/255, blue: 0x0C/255, alpha: 1)
    })

    static let tertiary = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xEF/255, green: 0xB8/255, blue: 0xC8/255, alpha: 1)
            : UIColor(red: 0x7D/255, green: 0x52/255, blue: 0x60/255, alpha: 1) // #7D5260
    })

    static let onTertiary = Color.white

    static let tertiaryContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x63/255, green: 0x3B/255, blue: 0x48/255, alpha: 1)
            : UIColor(red: 0xFF/255, green: 0xD8/255, blue: 0xE4/255, alpha: 1)
    })

    static let onTertiaryContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xFF/255, green: 0xD8/255, blue: 0xE4/255, alpha: 1)
            : UIColor(red: 0x31/255, green: 0x11/255, blue: 0x1D/255, alpha: 1)
    })

    static let error = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xF2/255, green: 0xB8/255, blue: 0xB5/255, alpha: 1)
            : UIColor(red: 0xB3/255, green: 0x26/255, blue: 0x1E/255, alpha: 1)
    })

    static let errorContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x8C/255, green: 0x1D/255, blue: 0x18/255, alpha: 1)
            : UIColor(red: 0xF9/255, green: 0xDE/255, blue: 0xDC/255, alpha: 1)
    })

    static let onErrorContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xF9/255, green: 0xDE/255, blue: 0xDC/255, alpha: 1)
            : UIColor(red: 0x41/255, green: 0x0E/255, blue: 0x0B/255, alpha: 1)
    })

    static let background = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x1C/255, green: 0x1B/255, blue: 0x1F/255, alpha: 1)
            : UIColor(red: 0xFF/255, green: 0xFB/255, blue: 0xFE/255, alpha: 1) // #FFFBFE
    })

    static let cardContainer = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x2B/255, green: 0x29/255, blue: 0x30/255, alpha: 1)
            : UIColor(red: 0xF4/255, green: 0xF0/255, blue: 0xF7/255, alpha: 1)
    })

    static let surfaceVariant = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x3A/255, green: 0x36/255, blue: 0x40/255, alpha: 1)
            : UIColor(red: 0xE7/255, green: 0xE0/255, blue: 0xEC/255, alpha: 1)
    })

    static let onSurface = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xE6/255, green: 0xE1/255, blue: 0xE5/255, alpha: 1)
            : UIColor(red: 0x1C/255, green: 0x1B/255, blue: 0x1F/255, alpha: 1) // #1C1B1F
    })

    static let onSurfaceVariant = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0xCA/255, green: 0xC4/255, blue: 0xD0/255, alpha: 1)
            : UIColor(red: 0x49/255, green: 0x45/255, blue: 0x4F/255, alpha: 1)
    })

    static let outline = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark
            ? UIColor(red: 0x93/255, green: 0x8F/255, blue: 0x99/255, alpha: 1)
            : UIColor(red: 0x79/255, green: 0x74/255, blue: 0x7E/255, alpha: 1)
    })
}

struct M3Card<Content: View>: View {
    var cornerRadius: CGFloat = 12
    var backgroundColor: Color = DakaColors.cardContainer
    @ViewBuilder let content: () -> Content

    var body: some View {
        content()
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(backgroundColor)
            )
    }
}

struct PrimaryButtonStyle: ButtonStyle {
    var isEnabled: Bool = true
    var cornerRadius: CGFloat = 20

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 14, weight: .semibold))
            .foregroundColor(isEnabled ? DakaColors.onPrimary : DakaColors.onSurfaceVariant.opacity(0.6))
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(isEnabled ? DakaColors.primary : DakaColors.surfaceVariant)
            )
            .opacity(configuration.isPressed ? 0.85 : 1.0)
    }
}

struct OutlinedM3ButtonStyle: ButtonStyle {
    var isEnabled: Bool = true
    var cornerRadius: CGFloat = 20

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 14, weight: .medium))
            .foregroundColor(isEnabled ? DakaColors.primary : DakaColors.onSurfaceVariant.opacity(0.5))
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(isEnabled ? DakaColors.outline : DakaColors.outline.opacity(0.35), lineWidth: 1)
            )
            .opacity(configuration.isPressed ? 0.75 : 1.0)
    }
}

struct OutlinedLabeledField: View {
    let label: String
    @Binding var text: String
    var placeholder: String = ""
    var keyboardType: UIKeyboardType = .default
    var isError: Bool = false

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label)
                .font(.system(size: 12, weight: .medium))
                .foregroundColor(isError ? DakaColors.error : DakaColors.onSurfaceVariant)
            TextField(placeholder.isEmpty ? label : placeholder, text: $text)
                .keyboardType(keyboardType)
                .textInputAutocapitalization(.never)
                .disableAutocorrection(true)
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(isError ? DakaColors.error : DakaColors.outline.opacity(0.6), lineWidth: 1)
                        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(DakaColors.background))
                )
        }
    }
}

/// 真机触觉反馈工具
enum DakaHaptics {
    static func light() {
        let gen = UIImpactFeedbackGenerator(style: .light)
        gen.impactOccurred()
    }

    static func medium() {
        let gen = UIImpactFeedbackGenerator(style: .medium)
        gen.impactOccurred()
    }

    static func success() {
        let gen = UINotificationFeedbackGenerator()
        gen.notificationOccurred(.success)
    }

    static func warning() {
        let gen = UINotificationFeedbackGenerator()
        gen.notificationOccurred(.warning)
    }

    static func error() {
        let gen = UINotificationFeedbackGenerator()
        gen.notificationOccurred(.error)
    }
}

/// 键盘收起与工具栏辅助
enum DakaKeyboardHelper {
    static func dismiss() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
}

struct KeyboardDoneToolbarModifier: ViewModifier {
    func body(content: Content) -> some View {
        content.toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("完成") {
                    DakaKeyboardHelper.dismiss()
                }
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(DakaColors.primary)
            }
        }
    }
}

extension View {
    func keyboardDoneToolbar() -> some View {
        modifier(KeyboardDoneToolbarModifier())
    }
}

/// 居中且防键盘遮挡的模态弹窗容器（适配小屏及 iPhone 11 弹出数字键盘场景）
struct CenteredKeyboardSafeModal<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        GeometryReader { geo in
            ScrollView(showsIndicators: false) {
                VStack {
                    Spacer(minLength: 16)
                    content()
                    Spacer(minLength: 16)
                }
                .frame(maxWidth: .infinity, minHeight: geo.size.height)
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }
}

/// 两位数时间输入辅助：已有两位数字时直接输入新数字自动覆盖，失焦补零
enum TwoDigitInputHelper {
    static func sanitize(oldValue: String, newValue: String) -> String {
        let digits = newValue.filter(\.isNumber)
        if digits.count <= 2 {
            return digits
        }
        let oldDigits = oldValue.filter(\.isNumber)
        if oldDigits.count == 2 && digits.hasPrefix(oldDigits) {
            return String(digits.suffix(1))
        }
        return String(digits.prefix(2))
    }

    static func zeroPadded(_ value: String) -> String {
        let digits = value.filter(\.isNumber)
        guard !digits.isEmpty, let num = Int(digits) else { return value }
        return String(format: "%02d", num)
    }
}
