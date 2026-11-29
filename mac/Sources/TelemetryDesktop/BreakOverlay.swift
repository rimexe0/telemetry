import AppKit
import SwiftUI
import TelemetryCore

/// A borderless window that can take the keyboard, so typing in a break
/// does not reach the app underneath.
final class KeyWindow: NSWindow {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { true }
}

/// The break screen: on every screen and every space, above everything,
/// with a calm scene that shows time passing without numbers, and a small
/// Urgent button. Breaks are sacred: nothing else of the app shows meanwhile.
@MainActor
final class BreakOverlay {
    unowned let model: AppModel
    private var windows: [NSWindow] = []
    private var observers: [NSObjectProtocol] = []
    private(set) var showing = false

    init(model: AppModel) { self.model = model }

    func show() {
        guard !showing else { return }
        showing = true
        build(fade: true)
        observers.append(NotificationCenter.default.addObserver(forName: NSApplication.didChangeScreenParametersNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.rebuild() }
        })
        observers.append(NotificationCenter.default.addObserver(forName: NSApplication.didResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            // Another app took the keyboard: take it back while the break runs.
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 300_000_000)
                self?.takeKeyboard()
            }
        })
    }

    private func rebuild() {
        guard showing else { return }
        windows.forEach { $0.orderOut(nil) }
        windows = []
        build(fade: false)
    }

    private func build(fade: Bool) {
        let main = NSScreen.main ?? NSScreen.screens.first
        for screen in NSScreen.screens {
            let window = KeyWindow(contentRect: screen.frame, styleMask: [.borderless], backing: .buffered, defer: false)
            window.setFrame(screen.frame, display: false)
            window.level = .screenSaver
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
            window.isOpaque = false
            window.backgroundColor = .clear
            window.hasShadow = false
            window.isReleasedWhenClosed = false
            window.animationBehavior = .none
            let view = BreakView(model: model, primary: screen == main)
            window.contentView = NSHostingView(rootView: view)
            window.alphaValue = fade ? 0 : 1
            window.orderFrontRegardless()
            windows.append(window)
        }
        takeKeyboard()
        if fade {
            NSAnimationContext.runAnimationGroup { context in
                context.duration = 3.2
                context.timingFunction = CAMediaTimingFunction(controlPoints: 0.33, 0, 0.2, 1)
                windows.forEach { $0.animator().alphaValue = 1 }
            }
        }
    }

    private func takeKeyboard() {
        // A demo never holds the owner's keyboard.
        guard showing, model.demo == nil else { return }
        NSApp.activate(ignoringOtherApps: true)
        NSApp.presentationOptions = [.hideDock, .hideMenuBar, .disableProcessSwitching, .disableHideApplication]
        let main = NSScreen.main
        (windows.first { $0.screen == main } ?? windows.first)?.makeKeyAndOrderFront(nil)
    }

    func hide() {
        guard showing else { return }
        showing = false
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        observers = []
        NSApp.presentationOptions = []
        let closing = windows
        windows = []
        NSAnimationContext.runAnimationGroup({ context in
            context.duration = 2.6
            context.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.2, 1)
            closing.forEach { $0.animator().alphaValue = 0 }
        }, completionHandler: {
            closing.forEach { $0.orderOut(nil) }
        })
    }
}

/// A slow dusk: the sun sets across the break and the sky deepens, the
/// water breathes about six times a minute. No numbers.
struct BreakView: View {
    @ObservedObject var model: AppModel
    let primary: Bool
    @State private var appeared = false
    @State private var confirming = false

    var body: some View {
        ZStack {
            TimelineView(.animation(minimumInterval: 1 / 30)) { context in
                Canvas { canvas, size in
                    draw(&canvas, size: size, at: context.date)
                }
            }
            .ignoresSafeArea()
            if primary {
                VStack(spacing: 14) {
                    Text("Break")
                        .font(.system(size: 15, weight: .medium, design: .rounded))
                        .tracking(6)
                        .textCase(.uppercase)
                        .foregroundStyle(.white.opacity(0.55))
                    Text("Look away from the screen. Stand up, stretch, drink some water.")
                        .font(.system(size: 22, weight: .light, design: .rounded))
                        .foregroundStyle(.white.opacity(0.8))
                        .multilineTextAlignment(.center)
                }
                .padding(.top, 120)
                .frame(maxHeight: .infinity, alignment: .top)
                .opacity(appeared ? 1 : 0)
                .offset(y: appeared ? 0 : 12)
                .animation(.easeOut(duration: 4).delay(1.2), value: appeared)

                urgent
                    .padding(28)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            }
        }
        .onAppear { appeared = true }
    }

    @ViewBuilder
    private var urgent: some View {
        if confirming {
            VStack(alignment: .trailing, spacing: 10) {
                Text("End the break for something urgent? Distractions stay closed.")
                    .font(.system(size: 13))
                    .foregroundStyle(.white.opacity(0.85))
                if let error = model.lastError {
                    Text(error).font(.system(size: 12)).foregroundStyle(.white.opacity(0.6))
                }
                HStack(spacing: 8) {
                    Button("Keep resting") { confirming = false }
                        .quietButton()
                    Button("End break") { model.urgent() }
                        .quietButton()
                }
            }
            .padding(14)
            .card(cornerRadius: 14)
            .environment(\.colorScheme, .dark)
            .transition(.opacity)
        } else {
            Button("Urgent") { withAnimation(.easeInOut(duration: 0.4)) { confirming = true } }
                .buttonStyle(.plain)
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.white.opacity(0.35))
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .overlay(Capsule().stroke(.white.opacity(0.18)))
        }
    }

    private func progress(at date: Date) -> Double {
        model.moment.progress(at: date) ?? 0
    }

    private func draw(_ canvas: inout GraphicsContext, size: CGSize, at date: Date) {
        let p = progress(at: date)
        let t = date.timeIntervalSinceReferenceDate
        let horizon = size.height * 0.64
        // Sky: from a soft evening blue toward deep dusk as the break goes.
        let top = blend((0.10, 0.16, 0.30), (0.03, 0.04, 0.10), p)
        let low = blend((0.55, 0.42, 0.52), (0.20, 0.12, 0.24), p)
        canvas.fill(Path(CGRect(origin: .zero, size: CGSize(width: size.width, height: horizon))),
                    with: .linearGradient(Gradient(colors: [top, low]), startPoint: .zero, endPoint: CGPoint(x: 0, y: horizon)))
        // Sun: sinks from a third of the way down to just under the horizon.
        let breath = 0.5 + 0.5 * sin(t * 2 * .pi / 10)
        let sunY = size.height * 0.30 + (horizon - size.height * 0.30 + 40) * p
        let center = CGPoint(x: size.width * 0.5, y: sunY)
        let radius = min(size.width, size.height) * 0.07
        let glow = radius * (3.2 + 0.5 * breath)
        canvas.fill(Path(ellipseIn: CGRect(x: center.x - glow, y: center.y - glow, width: glow * 2, height: glow * 2)),
                    with: .radialGradient(Gradient(colors: [Color.rgb(1, 0.78, 0.55).opacity(0.35 * (1 - p * 0.6)), .clear]),
                                          center: center, startRadius: radius * 0.5, endRadius: glow))
        var sunLayer = canvas
        sunLayer.clip(to: Path(CGRect(x: 0, y: 0, width: size.width, height: horizon)))
        sunLayer.fill(Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)),
                      with: .color(blend((1, 0.86, 0.66), (0.96, 0.50, 0.36), p)))
        // Water: darker below, with slow bands of light under the sun.
        let waterTop = blend((0.16, 0.20, 0.34), (0.05, 0.06, 0.13), p)
        canvas.fill(Path(CGRect(x: 0, y: horizon, width: size.width, height: size.height - horizon)),
                    with: .linearGradient(Gradient(colors: [waterTop, Color.rgb(0.02, 0.03, 0.07)]),
                                          startPoint: CGPoint(x: 0, y: horizon), endPoint: CGPoint(x: 0, y: size.height)))
        for band in 0..<26 {
            let depth = Double(band) / 26
            let y = horizon + 6 + depth * depth * (size.height - horizon)
            let drift = sin(t * 0.25 + Double(band) * 1.7) * 18
            let width = (radius * 2.6) * (1 - depth * 0.55) * (0.75 + 0.25 * sin(t * 0.4 + Double(band)))
            let rect = CGRect(x: center.x - width / 2 + drift, y: y, width: width, height: 2 + depth * 3)
            canvas.fill(Path(roundedRect: rect, cornerRadius: 2),
                        with: .color(Color.rgb(1, 0.80, 0.62).opacity((0.22 - depth * 0.18) * (1 - p * 0.7) * (0.7 + 0.3 * breath))))
        }
        // A few stars come out as it gets dark.
        if p > 0.35 {
            for star in 0..<40 {
                let seed = Double(star) * 12.9898
                let x = (sin(seed) * 43758.5453).truncatingRemainder(dividingBy: 1).magnitude * size.width
                let y = (sin(seed * 1.3) * 24634.6345).truncatingRemainder(dividingBy: 1).magnitude * horizon * 0.7
                let twinkle = 0.6 + 0.4 * sin(t * 0.8 + seed)
                let alpha = min(1, (p - 0.35) / 0.4) * 0.6 * twinkle
                canvas.fill(Path(ellipseIn: CGRect(x: x, y: y, width: 1.6, height: 1.6)), with: .color(.white.opacity(alpha)))
            }
        }
    }
}

private func blend(_ a: (Double, Double, Double), _ b: (Double, Double, Double), _ amount: Double) -> Color {
    let k = min(1, max(0, amount))
    return Color(.sRGB, red: a.0 + (b.0 - a.0) * k, green: a.1 + (b.1 - a.1) * k, blue: a.2 + (b.2 - a.2) * k)
}

extension Color {
    static func rgb(_ red: Double, _ green: Double, _ blue: Double) -> Color { Color(.sRGB, red: red, green: green, blue: blue) }
}
