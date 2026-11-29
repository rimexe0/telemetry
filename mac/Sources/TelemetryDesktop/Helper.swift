import AppKit
import Foundation

/// The last lines the app and its helper wrote, for Copy logs. Everything
/// also goes to the app's standard error, which launchd writes to
/// desktop.log as before.
final class LogRing {
    static let shared = LogRing()
    private let lock = NSLock()
    private var lines: [String] = []
    private let limit = 600

    func add(_ text: String, from source: String) {
        let stamp = ISO8601DateFormatter().string(from: Date())
        lock.lock()
        for line in text.split(separator: "\n", omittingEmptySubsequences: true) {
            lines.append("\(stamp) \(source): \(line)")
        }
        if lines.count > limit { lines.removeFirst(lines.count - limit) }
        lock.unlock()
    }

    func text() -> String {
        lock.lock()
        defer { lock.unlock() }
        return lines.joined(separator: "\n")
    }
}

/// The app's own log line.
func appLog(_ message: String) {
    LogRing.shared.add(message, from: "app")
    FileHandle.standardError.write(Data("menu bar: \(message)\n".utf8))
}

/// Where the Go collector lives: inside the bundle, or named by
/// TELEMETRY_HELPER for a development build.
func helperURL() -> URL? {
    if let path = ProcessInfo.processInfo.environment["TELEMETRY_HELPER"], !path.isEmpty {
        return URL(fileURLWithPath: path)
    }
    let inBundle = Bundle.main.bundleURL.appendingPathComponent("Contents/Helpers/telemetry-desktop")
    return FileManager.default.isExecutableFile(atPath: inBundle.path) ? inBundle : nil
}

/// Commands other than `run` are the collector's own (guard, login,
/// permissions, diagnose, browser-policy): the app becomes the helper for
/// them, so launchd jobs, the guard and the installers keep calling
/// Contents/MacOS/telemetry-desktop as before.
func execHelperIfCommand(_ arguments: [String]) {
    let commands: Set<String> = ["login", "permissions", "diagnose", "guard", "browser-policy"]
    guard arguments.count > 1, commands.contains(arguments[1]) else { return }
    guard let helper = helperURL() else {
        FileHandle.standardError.write(Data("telemetry-desktop: the collector is missing from this app (Contents/Helpers)\n".utf8))
        exit(1)
    }
    let argv = [helper.path] + arguments.dropFirst()
    var cArgs = argv.map { strdup($0) } + [nil]
    execv(helper.path, &cArgs)
    FileHandle.standardError.write(Data("telemetry-desktop: could not start the collector: \(String(cString: strerror(errno)))\n".utf8))
    exit(1)
}

/// Runs the Go collector as a child and starts it again when it stops. The
/// menu bar stays up meanwhile and says that collection stopped.
@MainActor
final class HelperSupervisor: ObservableObject {
    enum State: Equatable {
        case notManaged
        case running(since: Date)
        case stopped(reason: String, restartAt: Date?)
    }

    @Published private(set) var state: State = .notManaged
    @Published private(set) var restarts = 0
    private var process: Process?
    private var arguments: [String] = []
    private var backoff: TimeInterval = 2
    private var restartTimer: Timer?
    private var stopping = false

    /// Starts supervising with the collector's `run` arguments.
    func start(arguments: [String]) {
        self.arguments = arguments
        launch()
        // launchd stops the job with SIGTERM; the collector gets the same
        // and a moment to keep its open records.
        signal(SIGTERM, SIG_IGN)
        let source = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        source.setEventHandler { [weak self] in self?.shutdown() }
        source.resume()
        termSource = source
    }

    private var termSource: DispatchSourceSignal?

    func restartNow() {
        restartTimer?.invalidate()
        if let process, process.isRunning { return }
        launch()
    }

    private func launch() {
        guard let url = helperURL() else {
            state = .stopped(reason: "The collector is missing from this app.", restartAt: nil)
            appLog("collector missing from the bundle")
            return
        }
        let child = Process()
        child.executableURL = url
        child.arguments = arguments
        var environment = ProcessInfo.processInfo.environment
        // The collector exits when this app goes away, so a restarted app
        // never meets an orphan holding the port.
        environment["TELEMETRY_SUPERVISED"] = "1"
        child.environment = environment
        let output = Pipe()
        child.standardOutput = output
        child.standardError = output
        output.fileHandleForReading.readabilityHandler = { handle in
            let data = handle.availableData
            guard !data.isEmpty else { return }
            FileHandle.standardError.write(data)
            LogRing.shared.add(String(decoding: data, as: UTF8.self), from: "collector")
        }
        let started = Date()
        child.terminationHandler = { [weak self] finished in
            let status = finished.terminationStatus
            let reason = finished.terminationReason == .uncaughtSignal ? "signal \(status)" : "exit \(status)"
            DispatchQueue.main.async { self?.stopped(reason: reason, ranFor: Date().timeIntervalSince(started)) }
        }
        do {
            try child.run()
            process = child
            state = .running(since: started)
            appLog("collector started (pid \(child.processIdentifier))")
        } catch {
            state = .stopped(reason: error.localizedDescription, restartAt: nil)
            appLog("collector could not start: \(error.localizedDescription)")
            scheduleRestart()
        }
    }

    private func stopped(reason: String, ranFor: TimeInterval) {
        process = nil
        appLog("collector stopped: \(reason)")
        if stopping { return }
        // A collector that ran a while is started again soon; one that keeps
        // failing waits longer each time, up to a minute.
        backoff = ranFor > 300 ? 2 : min(backoff * 2, 60)
        restarts += 1
        state = .stopped(reason: reason, restartAt: Date().addingTimeInterval(backoff))
        scheduleRestart()
    }

    private func scheduleRestart() {
        restartTimer?.invalidate()
        restartTimer = Timer.scheduledTimer(withTimeInterval: backoff, repeats: false) { [weak self] _ in
            Task { @MainActor in self?.launch() }
        }
    }

    /// Stops the collector and then the app.
    func shutdown() {
        stopping = true
        restartTimer?.invalidate()
        guard let process, process.isRunning else { exit(0) }
        process.terminate()
        DispatchQueue.global().async {
            let deadline = Date().addingTimeInterval(10)
            while process.isRunning && Date() < deadline { usleep(100_000) }
            if process.isRunning { kill(process.processIdentifier, SIGKILL) }
            exit(0)
        }
    }

    var isDown: Bool {
        if case .stopped = state { return true }
        return false
    }
}

/// Copy logs: the recent app and collector lines, and the end of
/// desktop.log, with what the menu bar knows.
@MainActor
func copyLogs(summary: String) {
    var text = "Telemetry Desktop logs, \(ISO8601DateFormatter().string(from: Date()))\n\(summary)\n\n"
    text += LogRing.shared.text()
    let log = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Application Support/Telemetry/desktop.log")
    if let handle = try? FileHandle(forReadingFrom: log) {
        let size = (try? handle.seekToEnd()) ?? 0
        try? handle.seek(toOffset: size > 40_000 ? size - 40_000 : 0)
        if let data = try? handle.readToEnd() {
            text += "\n\n--- end of desktop.log ---\n" + String(decoding: data, as: UTF8.self)
        }
    }
    NSPasteboard.general.clearContents()
    NSPasteboard.general.setString(text, forType: .string)
}
