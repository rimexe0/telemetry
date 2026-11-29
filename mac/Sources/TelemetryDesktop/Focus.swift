import AppKit
import Foundation
import TelemetryCore

/// Turns the Mac's Focus on and off with the decision's `focus` flag, by
/// running the owner's two Shortcuts. macOS has no public way for an app to
/// set Focus itself; the Shortcuts' Set Focus action does.
@MainActor
final class FocusController: ObservableObject {
    nonisolated static let on = "Telemetry Focus On"
    nonisolated static let off = "Telemetry Focus Off"

    /// The Shortcuts are missing and the owner has not hidden the setup row.
    @Published private(set) var needsSetup = false
    @Published private(set) var checked = false
    /// Both Shortcuts exist.
    @Published private(set) var available = false
    private var applied: Bool?
    private let hiddenKey = "FocusSetupHidden"
    var dryRun = false

    func check() {
        Task.detached {
            let names = Self.run(["list"]).output.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
            let found = names.contains(Self.on) && names.contains(Self.off)
            await MainActor.run {
                // Only Shortcuts that just appeared get the current state
                // again; checking repeatedly never re-runs them.
                if found && !self.available { self.applied = nil }
                self.available = found
                self.checked = true
                self.needsSetup = !found && !UserDefaults.standard.bool(forKey: self.hiddenKey)
            }
        }
    }

    /// The owner said not now: the row is said once and not again.
    func hideSetup() {
        UserDefaults.standard.set(true, forKey: hiddenKey)
        needsSetup = false
    }

    /// Runs the matching Shortcut when the flag changes.
    func apply(_ wanted: Bool) {
        guard available, applied != wanted, !dryRun else { return }
        applied = wanted
        let name = wanted ? Self.on : Self.off
        Task.detached {
            let result = Self.run(["run", name])
            if result.status != 0 { appLog("shortcut \(name) failed: \(result.output)") }
        }
    }

    nonisolated static func run(_ arguments: [String]) -> (status: Int32, output: String) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
        process.arguments = arguments
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        do { try process.run() } catch { return (-1, error.localizedDescription) }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        return (process.terminationStatus, String(decoding: data, as: UTF8.self))
    }

    /// The exact steps, shown once in the panel.
    static let steps = [
        "Open Shortcuts and make a new shortcut named “\(on)”.",
        "Add the action Set Focus: turn Do Not Disturb (or your Work Focus) On, Until Turned Off.",
        "Make a second shortcut named “\(off)” with Set Focus: turn it Off.",
        "In System Settings → Focus, choose once which apps may still notify you.",
    ]
}

/// The morning: on the first unlock of the day with today's plan not
/// confirmed, the plan window opens and the Dock icon bounces until the plan
/// is confirmed. Nothing is blocked by it.
@MainActor
final class MorningController {
    unowned let model: AppModel
    private var bouncing = false
    private var attention: Int?
    private var observers: [NSObjectProtocol] = []
    private let promptedKey = "MorningPromptedDay"
    /// Demo mode keeps the day in memory, never in the owner's settings.
    private var demoPrompted: String?
    private var prompted: String? {
        get { model.demo == nil ? UserDefaults.standard.string(forKey: promptedKey) : demoPrompted }
        set { if model.demo == nil { UserDefaults.standard.set(newValue, forKey: promptedKey) } else { demoPrompted = newValue } }
    }
    private var unlocked = true

    init(model: AppModel) { self.model = model }

    func start() {
        let distributed = DistributedNotificationCenter.default()
        observers.append(distributed.addObserver(forName: .init("com.apple.screenIsUnlocked"), object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.unlocked = true; self?.update(unlock: true) }
        })
        observers.append(distributed.addObserver(forName: .init("com.apple.screenIsLocked"), object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.unlocked = false }
        })
        observers.append(NotificationCenter.default.addObserver(forName: NSApplication.didResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            // Activating the app ends a bounce; it starts again once the
            // owner moves on without confirming.
            Task { @MainActor in self?.requestAttention(after: 1.5) }
        })
    }

    /// Called every tick, and with unlock at an unlock.
    func update(unlock: Bool = false) {
        let due = Rules.planDue(model.earn) && model.moment.phase != .rest
        guard due, let day = model.earn?.day else {
            if bouncing { stopBouncing() }
            return
        }
        // The first unlock of the day; the app starting counts, since it
        // starts at login.
        if prompted != day && (unlock || unlocked) {
            prompted = day
            model.windows.showPlan(day: day)
            startBouncing()
        } else if prompted == day && !bouncing && !unlock {
            // Still not confirmed after a restart: keep asking, quietly.
            startBouncing(openWindow: false)
        }
    }

    private func startBouncing(openWindow: Bool = true) {
        bouncing = true
        NSApp.setActivationPolicy(.regular)
        requestAttention(after: 0.5)
    }

    private func requestAttention(after delay: TimeInterval) {
        guard bouncing else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self, self.bouncing, !NSApp.isActive else { return }
            if let attention = self.attention { NSApp.cancelUserAttentionRequest(attention) }
            self.attention = NSApp.requestUserAttention(.criticalRequest)
        }
    }

    private func stopBouncing() {
        bouncing = false
        if let attention { NSApp.cancelUserAttentionRequest(attention) }
        attention = nil
        // Back to the menu bar only, unless a window of ours is open.
        if !model.windows.anyOpen { NSApp.setActivationPolicy(.accessory) }
    }
}
