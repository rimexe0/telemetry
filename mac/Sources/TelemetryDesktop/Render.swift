import AppKit
import SwiftUI
import TelemetryCore

/// `--render <dir>`: draws the panel in every demo scenario, the plan, the
/// wind-down card, the welcome's pages and break frames to PNG files without starting the app,
/// for looking at layouts where no window may open. Glass and materials
/// are drawn flat here.
@MainActor
enum Render {
    static func run(into path: String) async {
        let directory = URL(fileURLWithPath: path)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        flatStyle = true
        for scheme in [ColorScheme.dark, .light] {
            let suffix = scheme == .dark ? "dark" : "light"
            for scenario in Demo.scenarios {
                let model = AppModel(backend: DemoBackend(scenario: scenario), helper: HelperSupervisor(), demo: scenario)
                model.headless = true
                await model.poll()
                // The next habit to tick comes from the window's data.
                await model.store.refresh(["habits", "review"])
                write(PanelView(model: model), "panel-\(scenario)-\(suffix)", scheme, directory)
                if scenario == "winddown", let question = model.earn?.question {
                    write(WindDownView(model: model, question: question, panel: WindDownPanel(model: model)), "winddown-\(suffix)", scheme, directory)
                }
                if scenario == "break" && scheme == .dark {
                    // The break painting at its start (black), early, in the middle and at the end.
                    for (name, seconds) in [("0-black", 1.0), ("1-early", 50.0), ("2-middle", 150.0), ("3-end", 299.0)] {
                        write(BreakView(model: model, primary: true, frozen: seconds).frame(width: 1440, height: 900), "break-\(name)", scheme, directory)
                    }
                    write(StartBloom(title: "Japanese", subtitle: "25 min", warm: false).frame(width: 1440, height: 900), "start", scheme, directory)
                }
            }
            await renderWindow(scheme: scheme, suffix: suffix, directory: directory)
            // The welcome's pages, with Accessibility granted and the
            // Shortcuts missing.
            for page in 0..<WelcomeView.pages {
                write(WelcomeView(watch: PermissionWatch(accessibility: true, shortcuts: false), demo: true, still: true, page: page),
                      "welcome-\(page + 1)-\(suffix)", scheme, directory)
            }
        }
    }

    private static func write<V: View>(_ view: V, _ name: String, _ scheme: ColorScheme, _ directory: URL) {
        let framed = view
            .environment(\.colorScheme, scheme)
            .background(scheme == .dark ? Color(white: 0.12) : Color(white: 0.96))
        let renderer = ImageRenderer(content: framed)
        renderer.scale = 2
        guard let image = renderer.cgImage,
              let data = NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:]) else {
            print("could not render \(name)")
            return
        }
        try? data.write(to: directory.appendingPathComponent(name + ".png"))
        print("rendered \(name) \(image.width)x\(image.height)")
    }

    /// The main window's pages on made-up data, drawn by AppKit in a window
    /// that is never shown, so native forms, lists and toolbars draw as
    /// they are. The glass sidebar is drawn as a plain list.
    private static func renderWindow(scheme: ColorScheme, suffix: String, directory: URL) async {
        let model = AppModel(backend: DemoBackend(scenario: "work"), helper: HelperSupervisor(), demo: "work")
        model.headless = true
        await model.poll()
        await model.store.refreshAll()
        let nav = model.navigation
        var shots: [(String, () -> Void)] = []
        for place in Place.allCases where place != .settings && place != .setup {
            shots.append((place.rawValue, { nav.place = place }))
        }
        shots.append(("plan-tomorrow", { nav.place = .plan; nav.planDay = Days.shift(model.store.today, by: 1) }))
        shots.append(("tasks-edit", { nav.planDay = nil; nav.place = .tasks; nav.editingTasks = true }))
        shots.append(("habits-edit", { nav.editingTasks = false; nav.place = .habits; nav.editingHabits = true }))
        for tab in SettingsTab.allCases {
            shots.append(("settings-\(tab.rawValue.lowercased())", { nav.editingHabits = false; nav.place = .settings; nav.settingsTab = tab }))
        }
        for (index, step) in SetupFlow.steps.enumerated() {
            shots.append(("setup-\(index + 1)-\(step.lowercased())", { nav.place = .setup; nav.setupStep = index }))
        }
        let window = offscreenWindow(MainView(model: model, flat: true), scheme: scheme, size: NSSize(width: 960, height: 1180))
        for (name, go) in shots {
            go()
            await settle()
            snapshot(window, "main-\(name)-\(suffix)", directory)
        }
        // A day's plan with no tasks at all, and Today on a recovery day.
        model.store.tasks = []
        nav.place = .plan
        nav.planDay = nil
        await settle()
        snapshot(window, "main-plan-no-tasks-\(suffix)", directory)
        let dead = AppModel(backend: DemoBackend(scenario: "dead"), helper: HelperSupervisor(), demo: "dead")
        dead.headless = true
        await dead.poll()
        await dead.store.refreshAll()
        let deadWindow = offscreenWindow(MainView(model: dead, flat: true), scheme: scheme, size: NSSize(width: 960, height: 1180))
        await settle()
        snapshot(deadWindow, "main-today-dead-\(suffix)", directory)
    }

    private static func offscreenWindow<V: View>(_ view: V, scheme: ColorScheme, size: NSSize) -> NSWindow {
        let controller = NSHostingController(rootView: view)
        controller.sceneBridgingOptions = [.toolbars, .title]
        let window = NSWindow(contentViewController: controller)
        window.styleMask = [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView]
        window.toolbarStyle = .unified
        window.appearance = NSAppearance(named: scheme == .dark ? .darkAqua : .aqua)
        window.title = "Telemetry"
        window.setContentSize(size)
        window.setFrameOrigin(NSPoint(x: -10000, y: -10000))
        return window
    }

    private static func settle() async {
        try? await Task.sleep(nanoseconds: 700_000_000)
    }

    private static func snapshot(_ window: NSWindow, _ name: String, _ directory: URL) {
        guard let view = window.contentView?.superview ?? window.contentView else { return }
        view.layoutSubtreeIfNeeded()
        guard let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) else { return }
        view.cacheDisplay(in: view.bounds, to: rep)
        try? rep.representation(using: .png, properties: [:])?.write(to: directory.appendingPathComponent(name + ".png"))
        print("rendered \(name) \(rep.pixelsWide)x\(rep.pixelsHigh)")
    }
}
