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
/// first fading to black, then colour drops that show time passing without
/// numbers, and a small Urgent button. Breaks are sacred: nothing else of the app shows meanwhile.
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
                // To black first (owner, 2026-11-29); the drops start after.
                context.duration = Painting.fadeIn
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

/// The break painting: the screens are black first, then one colour drop
/// per stretch of the pomodoro lands in turn across the break and blooms
/// into the colour already there; by the end it is a painting of the
/// pomodoro. Time passing shows only as drops arriving. No numbers.
struct BreakView: View {
    @ObservedObject var model: AppModel
    let primary: Bool
    /// Seconds into the break to draw, frozen (--render).
    var frozen: TimeInterval?
    @State private var appeared = false
    @State private var shownAt = Date()
    @State private var confirming = false

    var body: some View {
        ZStack {
            DropPage {
                DropsView(painting: painting, start: model.moment.phaseStart ?? shownAt, frozen: frozen)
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
                .opacity(appeared || frozen != nil ? 1 : 0)
                .offset(y: appeared || frozen != nil ? 0 : 12)
                .animation(.easeOut(duration: 4).delay(1.2), value: appeared)

                urgent
                    .padding(28)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            }
        }
        .onAppear { appeared = true }
    }

    /// The session's drops, seeded by its id, spread over the break.
    private var painting: Painting {
        let moment = model.moment
        var length: TimeInterval = 5 * 60
        if let start = moment.phaseStart, let end = moment.phaseEnd, end > start {
            length = end.timeIntervalSince(start)
        } else if let end = moment.phaseEnd, end > shownAt {
            length = end.timeIntervalSince(shownAt)
        }
        return Painting(kinds: moment.session?.drops, seed: moment.session?.id, length: length)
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
}

extension Color {
    static func rgb(_ red: Double, _ green: Double, _ blue: Double) -> Color { Color(.sRGB, red: red, green: green, blue: blue) }
}
