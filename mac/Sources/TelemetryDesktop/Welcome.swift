import AppKit
import ApplicationServices
import Combine
import SwiftUI
import TelemetryCore

/// The welcome's permission ticks: checked quietly every few seconds while
/// the window is open, never otherwise. nil until the first check.
@MainActor
final class PermissionWatch: ObservableObject {
    @Published private(set) var accessibility: Bool?
    @Published private(set) var shortcuts: Bool?
    private weak var focus: FocusController?
    private var timer: Timer?
    private var watching: AnyCancellable?
    private var ticks = 0

    init(focus: FocusController) { self.focus = focus }

    /// A fixed state, for --render.
    init(accessibility: Bool, shortcuts: Bool) {
        self.accessibility = accessibility
        self.shortcuts = shortcuts
    }

    func start() {
        guard timer == nil, let focus else { return }
        watching = focus.$available.combineLatest(focus.$checked).sink { [weak self] available, checked in
            guard checked, self?.shortcuts != available else { return }
            self?.shortcuts = available
        }
        refresh()
        timer = Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.refresh() }
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
        watching = nil
    }

    private func refresh() {
        let trusted = AXIsProcessTrusted()
        if accessibility != trusted { accessibility = trusted }
        // The Shortcuts list starts a process: every other tick.
        if ticks % 2 == 0 { focus?.check() }
        ticks += 1
    }

    /// The system's own question, and the Settings pane where the switch is.
    static func askAccessibility(demo: Bool) {
        if !demo {
            _ = AXIsProcessTrustedWithOptions(["AXTrustedCheckOptionPrompt": true] as CFDictionary)
        }
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }
}

/// The first-run window: what Telemetry is for, what it does, a day with
/// it, the Mac's permissions, and where the owner's own setup is made. It
/// creates nothing.
struct WelcomeView: View {
    @ObservedObject var watch: PermissionWatch
    let demo: Bool
    /// Drawn in its final state, without animation (--render).
    var still = false
    var close: () -> Void = {}
    @State var page = 0
    @State private var forward = true

    static let pages = 5
    static let size = NSSize(width: 520, height: 530)

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .topLeading) {
                content
                    .id(page)
                    .transition(.asymmetric(
                        insertion: .offset(x: forward ? 36 : -36).combined(with: .opacity),
                        removal: .offset(x: forward ? -36 : 36).combined(with: .opacity)))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            footer
        }
        .padding(.horizontal, 32)
        .padding(.top, 40)
        .padding(.bottom, 24)
        .frame(width: Self.size.width, height: Self.size.height)
        .background(WelcomeBackdrop(page: page))
        .onAppear { if !still { watch.start() } }
        .onDisappear { watch.stop() }
    }

    @ViewBuilder
    private var content: some View {
        switch page {
        case 0: IntroPage(still: still)
        case 1: FeaturesPage(still: still)
        case 2: DayPage(still: still)
        case 3: PermissionsPage(watch: watch, demo: demo, still: still)
        default: SetupPage(still: still)
        }
    }

    private var footer: some View {
        HStack {
            Button("Back") { go(-1) }
                .buttonStyle(.plain)
                .font(.system(size: 12))
                .foregroundStyle(Palette.muted)
                .opacity(page == 0 ? 0 : 1)
                .disabled(page == 0)
            Spacer()
            HStack(spacing: 6) {
                ForEach(0..<Self.pages, id: \.self) { index in
                    Capsule()
                        .fill(index == page ? Color.primary : Palette.line)
                        .frame(width: index == page ? 16 : 6, height: 6)
                }
            }
            .animation(.easeInOut(duration: 0.7), value: page)
            Spacer()
            Button(nextTitle) { page == Self.pages - 1 ? close() : go(1) }
                .primaryButton()
                .keyboardShortcut(.defaultAction)
        }
    }

    private var nextTitle: String {
        switch page {
        case 2: return "Set it up"
        case 3: return "Continue"
        case Self.pages - 1: return "Done"
        default: return "Next"
        }
    }

    private func go(_ step: Int) {
        forward = step > 0
        withAnimation(.easeInOut(duration: 0.7)) {
            page = min(max(page + step, 0), Self.pages - 1)
        }
    }
}

/// A faint green light from below on the first page that settles as the
/// pages turn.
private struct WelcomeBackdrop: View {
    let page: Int
    var body: some View {
        GeometryReader { geometry in
            Ellipse()
                .fill(EllipticalGradient(colors: [Palette.done.opacity(0.28), .clear], center: .center,
                                         startRadiusFraction: 0, endRadiusFraction: 0.5))
                .frame(width: geometry.size.width * 1.3, height: geometry.size.height * 0.7)
                .position(x: geometry.size.width / 2, y: page == 0 ? geometry.size.height * 0.18 : -geometry.size.height * 0.1)
                .opacity(page == 0 ? 1 : 0.45)
                .animation(.easeInOut(duration: 1.6), value: page)
        }
        .allowsHitTesting(false)
    }
}

private struct StepLabel: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.system(size: 11, weight: .medium))
            .tracking(1.2)
            .textCase(.uppercase)
            .foregroundStyle(Palette.muted)
    }
}

private struct PageTitle: View {
    let text: String
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(text).font(.system(size: 26, weight: .semibold, design: .rounded))
            Rectangle().fill(Color.primary.opacity(0.85)).frame(height: 1.5)
        }
        .padding(.bottom, 14)
    }
}

/// Fades a row in and lifts it a little, after a delay.
private struct Arrive: ViewModifier {
    let still: Bool
    let delay: Double
    var duration = 1.0
    @State private var shown = false
    func body(content: Content) -> some View {
        content
            .opacity(still || shown ? 1 : 0)
            .offset(y: still || shown ? 0 : 8)
            .onAppear {
                guard !still else { return }
                withAnimation(.easeOut(duration: duration).delay(delay)) { shown = true }
            }
    }
}

private extension View {
    func arrive(_ still: Bool, after delay: Double, for duration: Double = 1.0) -> some View {
        modifier(Arrive(still: still, delay: delay, duration: duration))
    }
}

// MARK: Pages

/// What it is for. The ring draws itself slowly, a ripple leaves it once,
/// and it keeps turning very slowly while the light breathes.
private struct IntroPage: View {
    let still: Bool
    @State private var drawn = false
    @State private var turning = false
    @State private var breathing = false
    @State private var ripple = false
    @State private var words = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepLabel(text: "1 of 5")
            ring
                .frame(maxWidth: .infinity)
                .frame(height: 210)
            Text("Start the work\nyou meant to do.")
                .font(.system(size: 32, weight: .semibold, design: .rounded))
                .lineSpacing(2)
                .opacity(still || words ? 1 : 0)
                .offset(y: still || words ? 0 : 10)
                .blur(radius: still || words ? 0 : 6)
            Text("Telemetry helps you start your tasks, stay with them, and come back when you drift. Distractions are earned by the work, never free by default.")
                .font(.system(size: 14))
                .foregroundStyle(Palette.muted)
                .lineSpacing(3)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 12)
                .arrive(still, after: 2.6, for: 1.8)
        }
        .onAppear {
            guard !still else { return }
            withAnimation(.easeInOut(duration: 3.4).delay(0.4)) { drawn = true }
            withAnimation(.easeOut(duration: 3.2).delay(3.0)) { ripple = true }
            withAnimation(.easeOut(duration: 2.0).delay(1.8)) { words = true }
            withAnimation(.linear(duration: 120).repeatForever(autoreverses: false)) { turning = true }
            withAnimation(.easeInOut(duration: 4.5).repeatForever(autoreverses: true).delay(1)) { breathing = true }
        }
    }

    private var ring: some View {
        let shown = still || drawn
        return ZStack {
            Circle()
                .fill(RadialGradient(colors: [Palette.done.opacity(breathing ? 0.42 : 0.26), .clear], center: .center, startRadius: 0, endRadius: 110))
                .frame(width: 220, height: 220)
                .blur(radius: 18)
            Circle()
                .stroke(Palette.line.opacity(0.6), lineWidth: 1)
                .frame(width: 96, height: 96)
            Circle()
                .stroke(Palette.done.opacity(0.6), lineWidth: 1)
                .frame(width: 96, height: 96)
                .scaleEffect(ripple ? 2.1 : 1)
                .opacity(ripple || still ? 0 : (drawn ? 0.9 : 0))
            Circle()
                .trim(from: 0, to: shown ? 0.76 : 0.001)
                .stroke(Color.primary, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .frame(width: 96, height: 96)
                .rotationEffect(.degrees(-90 + 35))
                .rotationEffect(.degrees(turning ? 360 : 0))
            Circle()
                .fill(Palette.done)
                .frame(width: 8, height: 8)
                .opacity(shown ? 1 : 0)
                .scaleEffect(breathing ? 1.15 : 0.9)
        }
    }
}

private struct FeaturesPage: View {
    let still: Bool
    private let rows: [(String, String, String)] = [
        ("timer", "Tasks and pomodoros", "One click to start. Half a pomodoro is enough to begin."),
        ("sparkles", "Earned distractions", "Closed each morning. Work and habits open them."),
        ("leaf", "Real breaks", "The screen rests with you. Nothing else shows."),
        ("checkmark.circle", "Habits", "Yours, ticked by you or by where you go."),
        ("moon", "Evening review", "What happened today, and tomorrow's plan."),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepLabel(text: "2 of 5").padding(.bottom, 10)
            PageTitle(text: "What it does")
            VStack(alignment: .leading, spacing: 16) {
                ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                    HStack(alignment: .top, spacing: 14) {
                        Image(systemName: row.0)
                            .font(.system(size: 15))
                            .foregroundStyle(index == 1 ? Palette.notice : Palette.done)
                            .frame(width: 22)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.1).font(.system(size: 14, weight: .semibold))
                            Text(row.2).font(.system(size: 13)).foregroundStyle(Palette.muted)
                        }
                    }
                    .arrive(still, after: 0.25 + Double(index) * 0.18)
                }
            }
        }
    }
}

private struct DayPage: View {
    let still: Bool
    private let steps: [(String, String, Bool)] = [
        ("Morning", "Your plan opens. One click to confirm.", false),
        ("Start a task", "Everything goes quiet.", false),
        ("Break", "Away from the screen. Nothing pings you.", true),
        ("Earned time", "Open it when you want, after a break.", false),
        ("Evening", "The day in a few lines, then tomorrow.", false),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepLabel(text: "3 of 5").padding(.bottom, 10)
            PageTitle(text: "A day with it")
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                    HStack(alignment: .top, spacing: 14) {
                        VStack(spacing: 0) {
                            Circle()
                                .stroke(step.2 ? Color.rgb(0.54, 0.48, 0.84) : Color.primary, lineWidth: 1.5)
                                .frame(width: 9, height: 9)
                                .padding(.top, 4)
                            if index < steps.count - 1 {
                                Rectangle().fill(Palette.line).frame(width: 1).frame(maxHeight: .infinity)
                            }
                        }
                        .frame(width: 12)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(step.0).font(.system(size: 14, weight: .semibold))
                            Text(step.1).font(.system(size: 13)).foregroundStyle(Palette.muted)
                        }
                        .padding(.bottom, 14)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .arrive(still, after: 0.25 + Double(index) * 0.22)
                }
            }
        }
    }
}

private struct PermissionsPage: View {
    @ObservedObject var watch: PermissionWatch
    let demo: Bool
    let still: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepLabel(text: "This Mac").padding(.bottom, 10)
            PageTitle(text: "Permissions")
            VStack(alignment: .leading, spacing: 10) {
                PermissionRow(title: "Accessibility",
                              why: "To see the app and window in front, so blocked apps can be hidden.",
                              granted: watch.accessibility) {
                    Button("Allow") { PermissionWatch.askAccessibility(demo: demo) }.quietButton()
                }
                .arrive(still, after: 0.2)
                PermissionRow(title: "Focus in work sessions",
                              why: "Quiets notifications while you work. Only a Shortcut can turn Focus on.",
                              granted: watch.shortcuts) {
                    Button("Open Shortcuts") { NSWorkspace.shared.open(URL(fileURLWithPath: "/System/Applications/Shortcuts.app")) }.quietButton()
                } detail: {
                    if watch.shortcuts == false {
                        VStack(alignment: .leading, spacing: 3) {
                            ForEach(Array(FocusController.steps.enumerated()), id: \.offset) { index, step in
                                Text("\(index + 1). \(step)")
                                    .font(.system(size: 11))
                                    .foregroundStyle(Palette.muted)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        .padding(.top, 4)
                    }
                }
                .arrive(still, after: 0.4)
            }
            Text("A tick appears once each is done. Nothing else is needed on this Mac.")
                .font(.system(size: 11))
                .foregroundStyle(Palette.muted)
                .padding(.top, 12)
                .arrive(still, after: 0.6)
        }
    }
}

private struct PermissionRow<Action: View, Detail: View>: View {
    let title: String
    let why: String
    let granted: Bool?
    @ViewBuilder let action: Action
    @ViewBuilder let detail: Detail

    init(title: String, why: String, granted: Bool?, @ViewBuilder action: () -> Action, @ViewBuilder detail: () -> Detail = { EmptyView() }) {
        self.title = title
        self.why = why
        self.granted = granted
        self.action = action()
        self.detail = detail()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.system(size: 13, weight: .semibold))
                    Text(why).font(.system(size: 12)).foregroundStyle(Palette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                ZStack {
                    if granted == true {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(Palette.done)
                            .transition(.scale(scale: 0.4).combined(with: .opacity))
                    } else if granted == false {
                        action.transition(.opacity)
                    }
                }
                .frame(minWidth: 28)
                .animation(.spring(response: 0.9, dampingFraction: 0.7), value: granted)
            }
            if granted != true { detail }
        }
        .padding(12)
        .card()
    }
}

private struct SetupPage: View {
    let still: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StepLabel(text: "Your setup").padding(.bottom, 10)
            PageTitle(text: "Make it yours")
            Text("Telemetry starts empty. Your goals, tasks, habits and what earns distractions are yours to add; this app makes none of them.")
                .font(.system(size: 13))
                .foregroundStyle(Palette.muted)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.bottom, 14)
                .arrive(still, after: 0.15)
            VStack(alignment: .leading, spacing: 10) {
                place("iphone", "On the phone", "Telemetry → Setup walks through goals, tasks, habits and earning.")
                    .arrive(still, after: 0.35)
                place("macwindow", "In the panel", "Tasks for goals and tasks, Habits for habits, Settings → Earn for what opens distractions and the pomodoro lengths.")
                    .arrive(still, after: 0.55)
            }
            Text("Open this again from the menu bar: What Telemetry does.")
                .font(.system(size: 11))
                .foregroundStyle(Palette.muted)
                .padding(.top, 12)
                .arrive(still, after: 0.75)
        }
    }

    private func place(_ icon: String, _ title: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon).font(.system(size: 15)).foregroundStyle(Palette.done).frame(width: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.system(size: 13, weight: .semibold))
                Text(text).font(.system(size: 12)).foregroundStyle(Palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .card()
    }
}
