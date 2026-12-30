import AppKit
import SwiftUI
import TelemetryCore

/// The browser extension: Easy (no admin password, the browser's own
/// prompt or Load unpacked) or Strict (installed by system policy, as the
/// installer does, so it can't be switched off). Either way a browser is
/// hidden while its extension is quiet, as before.
struct ExtensionSetup: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @AppStorage("ExtensionSetup") private var mode = "easy"
    @State private var strictOn = BrowserPolicy.installed

    var body: some View {
        Section {
            Picker("How", selection: $mode) {
                Text("Easy: no administrator password").tag("easy")
                Text("Strict: installed by system policy").tag("strict")
            }
            .pickerStyle(.radioGroup)
        } header: {
            Text("Browser extension")
        } footer: {
            Text("Either way, a browser is hidden while its extension isn't running.")
        }
        if mode == "strict" {
            Section {
                Text("Installs the extension for Helium, Chrome, Chromium, Brave, Edge, Ardia, LibreWolf and Firefox by system policy. It can't be removed or switched off in the browser. Asks for your administrator password.")
                    .foregroundStyle(.secondary)
                LabeledContent(strictOn ? "Installed by policy" : "Not installed by policy") {
                    Button(strictOn ? "Install again" : "Install") {
                        BrowserPolicy.install(model: model) { ok in
                            strictOn = BrowserPolicy.installed
                            store.say(ok ? "The policy is written. Restart the browser once." : "The policy was not written.")
                        }
                    }
                    .disabled(model.demo != nil)
                }
            }
        } else {
            Section("Firefox and LibreWolf") {
                ForEach(Browsers.firefox, id: \.id) { browser in
                    BrowserRow(browser: browser, running: running(browser.id)) {
                        Button("Add to \(browser.name)") { Browsers.openPackage(in: browser) }
                            .disabled(!browser.installed || model.demo != nil)
                    }
                }
                Text("The browser asks “Add Telemetry?”; choose Add, and allow it in private windows.").font(.caption).foregroundStyle(.secondary)
            }
            Section("Helium, Chrome and other Chromium browsers") {
                VStack(alignment: .leading, spacing: 4) {
                    Text("1. Open chrome://extensions in the browser.")
                    Text("2. Turn on Developer mode, top right.")
                    Text("3. Click Load unpacked and choose the extension folder.")
                    Text("4. In the extension's Details, turn on Allow in Incognito.")
                }
                HStack {
                    Button("Show the extension folder") {
                        let folder = URL(fileURLWithPath: store.extensions?.folder ?? Browsers.defaultFolder)
                        NSWorkspace.shared.activateFileViewerSelecting([folder])
                    }
                    Button("Copy chrome://extensions") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString("chrome://extensions", forType: .string)
                        store.say("Copied. Paste it into the browser's address bar.")
                    }
                }
                ForEach(Browsers.chromium.filter(\.installed), id: \.id) { browser in
                    BrowserRow(browser: browser, running: running(browser.id)) { EmptyView() }
                }
            }
        }
    }

    private func running(_ id: String) -> Bool { store.extensions?.running(id, at: Date()) ?? false }
}

struct BrowserRow<Trailing: View>: View {
    let browser: Browsers.Browser
    let running: Bool
    @ViewBuilder let trailing: Trailing
    var body: some View {
        LabeledContent {
            trailing
        } label: {
            HStack(spacing: 6) {
                Text(browser.name)
                if running {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(.green).help("The extension is running")
                }
            }
            Text(running ? "Running" : (browser.installed ? "Not seen yet" : "Not installed"))
        }
    }
}

enum Browsers {
    struct Browser {
        var id: String
        var name: String
        var installed: Bool { NSWorkspace.shared.urlForApplication(withBundleIdentifier: id) != nil }
    }

    static let firefox = [Browser(id: "net.librewolf.librewolf", name: "LibreWolf"), Browser(id: "org.mozilla.firefox", name: "Firefox")]
    static let chromium = [Browser(id: "net.imput.helium", name: "Helium"), Browser(id: "com.google.Chrome", name: "Chrome"),
                           Browser(id: "org.chromium.Chromium", name: "Chromium"), Browser(id: "com.brave.Browser", name: "Brave"),
                           Browser(id: "com.microsoft.edgemac", name: "Edge"), Browser(id: "com.ardia.browser", name: "Ardia")]

    static var defaultFolder: String { NSHomeDirectory() + "/Library/Application Support/Telemetry/extension" }

    /// Opens the collector's Firefox package in the browser, which shows
    /// its own "Add Telemetry?" prompt.
    static func openPackage(in browser: Browser) {
        guard let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: browser.id),
              let url = URL(string: "http://127.0.0.1:5600/api/telemetry/extension.xpi") else { return }
        NSWorkspace.shared.open([url], withApplicationAt: app, configuration: NSWorkspace.OpenConfiguration())
    }
}

/// Strict: the managed preferences the installer's system step writes,
/// made here as this user and copied into place by root after the system's
/// administrator password prompt. Root only copies files.
enum BrowserPolicy {
    static let chromiumBundles = ["net.imput.helium", "com.google.Chrome", "org.chromium.Chromium", "com.brave.Browser", "com.microsoft.Edge", "com.ardia.browser"]
    static let extensionID = "fachbjhigbkfbbplbnoephgnkgghhbfa"
    static let updateURL = "http://127.0.0.1:5600/api/telemetry/extension.xml"

    static var installed: Bool { FileManager.default.fileExists(atPath: "/Library/Managed Preferences/net.imput.helium.plist") }

    /// The Chromium policy (deploy/macos/helium-policy.plist).
    static var chromiumPolicy: [String: Any] {
        ["ExtensionInstallForcelist": ["\(extensionID);\(updateURL)"],
         "ExtensionSettings": [extensionID: ["installation_mode": "force_installed", "update_url": updateURL, "override_update_url": true]]]
    }

    static func install(model: AppModel, done: @escaping (Bool) -> Void) {
        Task.detached {
            let ok = write()
            await MainActor.run { done(ok) }
        }
    }

    private static func write() -> Bool {
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("telemetry-policy-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: work) }
        var copies: [(String, String)] = []
        guard let chromium = try? PropertyListSerialization.data(fromPropertyList: chromiumPolicy, format: .xml, options: 0) else { return false }
        let chromiumFile = work.appendingPathComponent("chromium.plist")
        guard (try? chromium.write(to: chromiumFile)) != nil else { return false }
        for bundle in chromiumBundles { copies.append((chromiumFile.path, "/Library/Managed Preferences/\(bundle).plist")) }
        // LibreWolf and Firefox: the collector makes their policy from the
        // kept package, with the browser's own policies beside it.
        let xpi = NSHomeDirectory() + "/Library/Application Support/Telemetry/extension.xpi"
        if let helper = helperURL(), FileManager.default.fileExists(atPath: xpi) {
            for browser in Browsers.firefox {
                guard let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: browser.id) else { continue }
                let json = work.appendingPathComponent("\(browser.id).json"), plist = work.appendingPathComponent("\(browser.id).plist")
                let base = app.appendingPathComponent("Contents/Resources/distribution/policies.json").path
                guard run(helper.path, ["browser-policy", "-mac", "-xpi", xpi, "-base", base], output: json),
                      run("/usr/bin/plutil", ["-convert", "xml1", "-o", plist.path, json.path], output: nil) else { continue }
                copies.append((plist.path, "/Library/Managed Preferences/\(browser.id).plist"))
            }
        }
        let quote = { (text: String) in "'" + text.replacingOccurrences(of: "'", with: "'\\''") + "'" }
        let command = (["/usr/bin/install -d -o root -g wheel -m 755 '/Library/Managed Preferences'"]
            + copies.map { "/usr/bin/install -o root -g wheel -m 644 \(quote($0.0)) \(quote($0.1))" }).joined(separator: " && ")
        // The system's own administrator prompt.
        let script = "do shell script \"\(command.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\""))\" with administrator privileges"
        var error: NSDictionary?
        NSAppleScript(source: script)?.executeAndReturnError(&error)
        if let error { appLog("browser policy not written: \(error)") }
        return error == nil
    }

    private static func run(_ path: String, _ arguments: [String], output: URL?) -> Bool {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = arguments
        if let output {
            FileManager.default.createFile(atPath: output.path, contents: nil)
            process.standardOutput = try? FileHandle(forWritingTo: output)
        }
        do { try process.run() } catch { return false }
        process.waitUntilExit()
        return process.terminationStatus == 0
    }
}
