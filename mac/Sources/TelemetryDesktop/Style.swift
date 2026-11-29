import AppKit
import SwiftUI

/// The panel's palette (web/src: --bg, --fg, --muted, --line, --done).
enum Palette {
    static let done = Color(red: 0x2f / 255, green: 0x8f / 255, blue: 0x5b / 255)
    static let muted = Color(nsColor: NSColor(name: nil) { appearance in
        appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
            ? NSColor(red: 0xaa / 255, green: 0xa9 / 255, blue: 0xa4 / 255, alpha: 1)
            : NSColor(red: 0x63 / 255, green: 0x64 / 255, blue: 0x5f / 255, alpha: 1)
    })
    static let line = Color(nsColor: NSColor(name: nil) { appearance in
        appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
            ? NSColor(red: 0x45 / 255, green: 0x46 / 255, blue: 0x47 / 255, alpha: 1)
            : NSColor(red: 0xc4 / 255, green: 0xc5 / 255, blue: 0xbf / 255, alpha: 1)
    })
    static let notice = Color(red: 0.93, green: 0.62, blue: 0.22)
    static let calm = Color(red: 0.36, green: 0.55, blue: 0.86)
}

/// Offscreen rendering (--render) cannot draw glass, materials or AppKit
/// controls; it draws plain shapes instead.
@MainActor var flatStyle = false

/// A button drawn by SwiftUI alone, for offscreen rendering.
struct FlatButtonStyle: ButtonStyle {
    let prominent: Bool
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12, weight: prominent ? .semibold : .regular))
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .foregroundStyle(prominent ? Color.white : Color.primary)
            .background(Capsule().fill(prominent ? Color.accentColor : Palette.line.opacity(0.6)))
    }
}

extension View {
    /// A card: Liquid Glass on macOS 26 and later, a material before.
    @ViewBuilder
    func card(cornerRadius: CGFloat = 12, tint: Color? = nil) -> some View {
        if flatStyle {
            self.background(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous).fill((tint ?? Palette.line).opacity(0.28)))
        } else {
            glassCard(cornerRadius: cornerRadius, tint: tint)
        }
    }

    @ViewBuilder
    private func glassCard(cornerRadius: CGFloat, tint: Color?) -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26, *) {
            self.glassEffect(tint.map { Glass.regular.tint($0.opacity(0.25)) } ?? Glass.regular, in: .rect(cornerRadius: cornerRadius))
        } else {
            self.background(.regularMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        }
        #else
        self.background(.regularMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        #endif
    }

    /// The one button that matters on a row.
    @ViewBuilder
    func primaryButton() -> some View {
        if flatStyle {
            self.buttonStyle(FlatButtonStyle(prominent: true))
        } else {
            nativePrimary()
        }
    }

    @ViewBuilder
    private func nativePrimary() -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26, *) {
            self.buttonStyle(.glassProminent).controlSize(.small)
        } else {
            self.buttonStyle(.borderedProminent).controlSize(.small)
        }
        #else
        self.buttonStyle(.borderedProminent).controlSize(.small)
        #endif
    }

    @ViewBuilder
    func quietButton() -> some View {
        if flatStyle {
            self.buttonStyle(FlatButtonStyle(prominent: false))
        } else {
            nativeQuiet()
        }
    }

    @ViewBuilder
    private func nativeQuiet() -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26, *) {
            self.buttonStyle(.glass).controlSize(.small)
        } else {
            self.buttonStyle(.bordered).controlSize(.small)
        }
        #else
        self.buttonStyle(.bordered).controlSize(.small)
        #endif
    }
}

/// Three dots for a task's levels.
struct LevelDots: View {
    let level: Int
    var body: some View {
        HStack(spacing: 3) {
            ForEach(0..<3, id: \.self) { index in
                Circle()
                    .fill(index < level ? Palette.done : Palette.line)
                    .frame(width: 6, height: 6)
            }
        }
        .accessibilityLabel("Level \(level) of 3")
    }
}

/// The thin progress line of a running session; it moves too slowly to
/// watch.
struct QuietProgress: View {
    let value: Double
    var tint: Color = Palette.calm
    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .leading) {
                Capsule().fill(Palette.line.opacity(0.5))
                Capsule().fill(tint.opacity(0.8)).frame(width: max(3, geometry.size.width * value))
            }
        }
        .frame(height: 3)
        .animation(.easeInOut(duration: 1.5), value: value)
    }
}
