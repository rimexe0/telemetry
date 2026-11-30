import AppKit
import SwiftUI
import TelemetryCore

/// How the app was started:
///   telemetry-desktop run <collector flags>   the launchd job: menu bar + supervised collector
///   telemetry-desktop                          menu bar only, reading a collector already running
///   telemetry-desktop --demo <scenario> [--show panel,plan,review,welcome,main]   made-up data, to look at the UI
struct Options {
    var demo: String?
    var show: [String] = []
    var helperArguments: [String]?
    var snapshot: String?
    var quitAfter: TimeInterval?
    var openPanel = false

    static func parse(_ arguments: [String]) -> Options {
        var options = Options()
        var index = 1
        if arguments.count > 1, arguments[1] == "run" {
            options.helperArguments = Array(arguments[1...])
            return options
        }
        while index < arguments.count {
            switch arguments[index] {
            case "--demo" where index + 1 < arguments.count:
                options.demo = arguments[index + 1]
                index += 1
            case "--show" where index + 1 < arguments.count:
                options.show = arguments[index + 1].split(separator: ",").map(String.init)
                index += 1
            case "--snapshot" where index + 1 < arguments.count:
                options.snapshot = arguments[index + 1]
                index += 1
            case "--quit-after" where index + 1 < arguments.count:
                options.quitAfter = TimeInterval(arguments[index + 1])
                index += 1
            case "--open-panel":
                options.openPanel = true
            default:
                break
            }
            index += 1
        }
        return options
    }
}

struct TelemetryApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        MenuBarExtra {
            PanelView(model: delegate.model)
        } label: {
            MenuBarLabel(model: delegate.model)
        }
        .menuBarExtraStyle(.window)
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    let options = Options.parse(CommandLine.arguments)
    let model: AppModel

    override init() {
        let helper = HelperSupervisor()
        let backend: Backend = options.demo.map { DemoBackend(scenario: $0) } ?? LocalBackend()
        model = AppModel(backend: backend, helper: helper, demo: options.demo)
        super.init()
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        if let arguments = options.helperArguments {
            model.helper.start(arguments: arguments)
        }
        if options.demo != nil {
            // Demo mode never runs the owner's Focus Shortcuts.
            model.focus.dryRun = true
        }
        model.start()
        appLog("menu bar started\(options.demo.map { " (demo \($0))" } ?? "")")
        if let quitAfter = options.quitAfter {
            DispatchQueue.main.asyncAfter(deadline: .now() + quitAfter) { exit(0) }
        }
        if let directory = options.snapshot, options.demo != nil {
            Snapshot.schedule(directory: directory, after: 5, openPanel: options.openPanel)
        }
        for view in options.show {
            switch view {
            case "panel": model.windows.showPanelWindow()
            case "plan": model.windows.showPlan(day: Rules.dayString(Date()))
            case "review": model.windows.showReview()
            case "main": model.windows.showMain()
            case "welcome": model.windows.showWelcome()
            default: break
            }
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }

    /// A click on the Dock icon opens the main window.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        if !hasVisibleWindows { model.windows.showMain() }
        return true
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        // The collector stops with the app.
        if case .running = model.helper.state {
            model.helper.shutdown()
            return .terminateLater
        }
        return .terminateNow
    }
}
