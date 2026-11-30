import AppKit
import SwiftUI
import TelemetryCore

/// A panel that takes no focus: the owner's app keeps the keyboard.
final class QuietPanel: NSPanel {
    init(size: NSSize) {
        super.init(contentRect: NSRect(origin: .zero, size: size), styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        level = .statusBar
        collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        isOpaque = false
        backgroundColor = .clear
        hasShadow = true
        hidesOnDeactivate = false
        isMovableByWindowBackground = false
        isReleasedWhenClosed = false
        animationBehavior = .none
    }
    override var canBecomeKey: Bool { true }
}

/// The wind-down: in the last minutes of a work session a panel drops from
/// the menu bar with "Was this for <task>?" and what the session saw. Never
/// in a break. "Later" leaves it in the menu bar panel.
@MainActor
final class WindDownPanel {
    unowned let model: AppModel
    private var panel: QuietPanel?
    private var shownFor: Int64?
    private var later: Set<Int64> = []

    init(model: AppModel) { self.model = model }

    func update() {
        guard let question = Rules.questionToShow(model.earn, moment: model.moment, at: model.clock, answered: model.answered),
              !later.contains(question.sessionId), !model.breakOverlay.showing else {
            hide()
            return
        }
        if shownFor == question.sessionId { return }
        show(question)
    }

    func dismissForNow(_ question: Question) {
        later.insert(question.sessionId)
        hide()
    }

    private func show(_ question: Question) {
        hide(animated: false)
        shownFor = question.sessionId
        let view = WindDownView(model: model, question: question, panel: self)
        let host = NSHostingView(rootView: view)
        let size = host.fittingSize
        let panel = QuietPanel(size: NSSize(width: 340, height: max(size.height, 160)))
        panel.contentView = host
        guard let screen = (NSScreen.main ?? NSScreen.screens.first)?.visibleFrame else { return }
        let final = NSRect(x: screen.maxX - panel.frame.width - 12, y: screen.maxY - panel.frame.height - 8,
                           width: panel.frame.width, height: panel.frame.height)
        panel.setFrame(final.offsetBy(dx: 0, dy: 24), display: false)
        panel.alphaValue = 0
        panel.orderFrontRegardless()
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.9
            context.timingFunction = CAMediaTimingFunction(controlPoints: 0.2, 0.9, 0.25, 1)
            panel.animator().setFrame(final, display: true)
            panel.animator().alphaValue = 1
        }
        self.panel = panel
    }

    func hide(animated: Bool = true) {
        guard let panel else { return }
        self.panel = nil
        shownFor = nil
        guard animated else {
            panel.orderOut(nil)
            return
        }
        NSAnimationContext.runAnimationGroup({ context in
            context.duration = 0.6
            panel.animator().alphaValue = 0
            panel.animator().setFrame(panel.frame.offsetBy(dx: 0, dy: 16), display: true)
        }, completionHandler: { panel.orderOut(nil) })
    }
}

struct WindDownView: View {
    @ObservedObject var model: AppModel
    let question: Question
    let panel: WindDownPanel

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Was this for \(question.task ?? "the task")?")
                .font(.system(size: 15, weight: .semibold))
            if !question.seenItems.isEmpty {
                VStack(alignment: .leading, spacing: 3) {
                    ForEach(question.seenItems.prefix(4), id: \.self) { item in
                        HStack {
                            Text(item.name).lineLimit(1)
                            Spacer()
                            Text("\(Int(item.minutes.rounded())) min").monospacedDigit().foregroundStyle(Palette.muted)
                        }
                        .font(.system(size: 12))
                    }
                }
            }
            VStack(alignment: .leading, spacing: 2) {
                ForEach(Rules.insightLines(question.insights), id: \.self) { line in
                    Text(line).font(.system(size: 12)).foregroundStyle(Palette.muted)
                }
            }
            HStack(spacing: 6) {
                Button("Yes") { model.answer(question, "yes") }.primaryButton()
                Button("Partly") { model.answer(question, "partly") }.quietButton()
                Button("No") { model.answer(question, "no") }.quietButton()
                Spacer()
                Button("Later") { panel.dismissForNow(question) }
                    .buttonStyle(.plain)
                    .font(.system(size: 12))
                    .foregroundStyle(Palette.muted)
            }
        }
        .padding(16)
        .frame(width: 340, alignment: .leading)
        .card(cornerRadius: 16)
    }
}

/// The slow light at a session's start: a bloom from the menu bar that
/// spreads and fades, and the session's name for a moment. Never during
/// a break.
@MainActor
final class SessionEffects {
    private var window: NSWindow?

    func start(title: String, minutes: Int?, warm: Bool) {
        window?.orderOut(nil)
        guard let screen = NSScreen.main else { return }
        let window = NSWindow(contentRect: screen.frame, styleMask: [.borderless], backing: .buffered, defer: false)
        window.setFrame(screen.frame, display: false)
        window.level = .statusBar
        window.ignoresMouseEvents = true
        window.isOpaque = false
        window.backgroundColor = .clear
        window.hasShadow = false
        window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
        window.isReleasedWhenClosed = false
        let subtitle = minutes.map { "\($0) min" }
        window.contentView = NSHostingView(rootView: StartBloom(title: title, subtitle: subtitle, warm: warm))
        window.orderFrontRegardless()
        self.window = window
        DispatchQueue.main.asyncAfter(deadline: .now() + 4.2) { [weak self, weak window] in
            window?.orderOut(nil)
            if self?.window === window { self?.window = nil }
        }
    }
}

struct StartBloom: View {
    let title: String
    let subtitle: String?
    let warm: Bool
    @State private var spread = false
    @State private var label = false

    var body: some View {
        GeometryReader { geometry in
            let tint = warm ? Color.rgb(1, 0.72, 0.42) : Palette.calm
            let origin = CGPoint(x: geometry.size.width - 160, y: 0)
            ZStack {
                Circle()
                    .fill(RadialGradient(colors: [tint.opacity(0.45), tint.opacity(0.12), .clear], center: .center, startRadius: 0, endRadius: 400))
                    .frame(width: 800, height: 800)
                    .scaleEffect(spread ? 2.6 : 0.05)
                    .opacity(spread ? 0 : 1)
                    .position(origin)
                    .blur(radius: 30)
                Circle()
                    .stroke(tint.opacity(0.5), lineWidth: 1.5)
                    .frame(width: 300, height: 300)
                    .scaleEffect(spread ? 3.2 : 0.02)
                    .opacity(spread ? 0 : 0.9)
                    .position(origin)
                VStack(spacing: 4) {
                    Text(title).font(.system(size: 20, weight: .medium, design: .rounded))
                    if let subtitle {
                        Text(subtitle).font(.system(size: 13)).foregroundStyle(.secondary).monospacedDigit()
                    }
                }
                .padding(.horizontal, 22)
                .padding(.vertical, 14)
                .card(cornerRadius: 18)
                .opacity(label ? 1 : 0)
                .scaleEffect(label ? 1 : 0.94)
                .position(x: geometry.size.width / 2, y: geometry.size.height * 0.32)
            }
        }
        .onAppear {
            withAnimation(.easeOut(duration: 3.2)) { spread = true }
            withAnimation(.easeOut(duration: 0.9).delay(0.3)) { label = true }
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.4) {
                withAnimation(.easeIn(duration: 1.2)) { label = false }
            }
        }
    }
}

/// The main window and the welcome: ordinary windows with a Dock icon
/// while they are open.
@MainActor
final class Windows: NSObject, NSWindowDelegate {
    unowned let model: AppModel
    private var main: NSWindow?
    private var panel: NSWindow?
    private var welcome: NSWindow?
    private var welcomeChecked = false

    init(model: AppModel) { self.model = model }

    var anyOpen: Bool { [main, panel, welcome].contains { $0?.isVisible == true } }

    /// What Telemetry does: the first-run pages and the Mac's permissions.
    func showWelcome() {
        let watch = PermissionWatch(focus: model.focus)
        welcome = present(welcome, title: "Welcome", size: WelcomeView.size) {
            AnyView(WelcomeView(watch: watch, demo: model.demo != nil) { [weak self] in self?.welcome?.close() })
        }
    }

    /// Opens the welcome by itself once, on the first launch; remembered on
    /// this Mac. Demo mode never opens or remembers it by itself.
    func welcomeOnFirstLaunch() {
        guard !welcomeChecked else { return }
        let seen = UserDefaults.standard.bool(forKey: WelcomeRule.seenKey)
        if seen || model.demo != nil {
            welcomeChecked = true
            return
        }
        guard WelcomeRule.opensByItself(seen: seen, demo: false, polled: model.polled, phase: model.moment.phase) else { return }
        welcomeChecked = true
        UserDefaults.standard.set(true, forKey: WelcomeRule.seenKey)
        showWelcome()
    }

    /// The main window on a place: from the menu bar, the Dock, or the
    /// morning's plan.
    func showMain(_ place: Place? = nil) {
        if let place { model.navigation.place = place }
        if let main {
            NSApp.setActivationPolicy(.regular)
            main.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            return
        }
        let controller = NSHostingController(rootView: MainView(model: model))
        controller.sceneBridgingOptions = [.toolbars, .title]
        let window = NSWindow(contentViewController: controller)
        window.styleMask = [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView]
        window.toolbarStyle = .unified
        window.setContentSize(NSSize(width: 900, height: 640))
        window.contentMinSize = NSSize(width: 700, height: 480)
        window.title = "Telemetry"
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.setFrameAutosaveName("TelemetryMain")
        if window.frame.origin == .zero { window.center() }
        main = window
        NSApp.setActivationPolicy(.regular)
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    func showPlan(day: String) {
        model.navigation.planDay = day
        showMain(.plan)
    }

    func showReview() {
        model.navigation.activityDay = nil
        showMain(.activity)
    }

    /// The menu bar panel in a window of its own, for demo screenshots.
    func showPanelWindow() {
        panel = present(panel, title: "Telemetry", size: NSSize(width: 360, height: 640)) {
            AnyView(PanelView(model: model).frame(width: 360))
        }
    }

    private func present(_ existing: NSWindow?, title: String, size: NSSize, content: () -> AnyView) -> NSWindow {
        let window = existing ?? {
            let window = NSWindow(contentRect: NSRect(origin: .zero, size: size),
                                  styleMask: [.titled, .closable, .fullSizeContentView], backing: .buffered, defer: false)
            window.titlebarAppearsTransparent = true
            window.isReleasedWhenClosed = false
            window.delegate = self
            window.center()
            return window
        }()
        window.title = title
        window.contentView = NSHostingView(rootView: content())
        NSApp.setActivationPolicy(.regular)
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        return window
    }

    func windowWillClose(_ notification: Notification) {
        DispatchQueue.main.async { [weak self] in
            guard let self, !self.anyOpen, !Rules.planDue(self.model.earn) else { return }
            NSApp.setActivationPolicy(.accessory)
        }
    }
}
