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
                write(PanelView(model: model), "panel-\(scenario)-\(suffix)", scheme, directory)
                if scenario == "winddown", let question = model.earn?.question {
                    write(WindDownView(model: model, question: question, panel: WindDownPanel(model: model)), "winddown-\(suffix)", scheme, directory)
                }
                if scenario == "plan" {
                    write(PlanPreview(model: model), "plan-\(suffix)", scheme, directory)
                }
                if scenario == "break" && scheme == .dark {
                    // The break painting at its start (black), early, in the middle and at the end.
                    for (name, seconds) in [("0-black", 1.0), ("1-early", 50.0), ("2-middle", 150.0), ("3-end", 299.0)] {
                        write(BreakView(model: model, primary: true, frozen: seconds).frame(width: 1440, height: 900), "break-\(name)", scheme, directory)
                    }
                    write(StartBloom(title: "Japanese", subtitle: "25 min", warm: false).frame(width: 1440, height: 900), "start", scheme, directory)
                }
            }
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
}

/// The plan with its tasks already in, as the window shows it once loaded.
private struct PlanPreview: View {
    @ObservedObject var model: AppModel
    var body: some View {
        PlanView(model: model, day: model.earn?.day ?? "", morning: true,
                 plan: DayPlan(day: model.earn?.day, items: model.tasks.map {
                     PlanItem(taskId: $0.id, title: $0.title, minutes: $0.target ?? 30, minMinutes: 10, maxMinutes: 120)
                 }))
    }
}
