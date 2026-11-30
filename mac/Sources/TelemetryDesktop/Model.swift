import AppKit
import Combine
import Foundation
import TelemetryCore

/// Everything the menu bar shows, worked out from the cached answer and the
/// clock, and every action it takes.
@MainActor
final class AppModel: ObservableObject {
    let backend: Backend
    let helper: HelperSupervisor
    let demo: String?

    @Published private(set) var reply: NowReply?
    /// The collector answered the last poll.
    @Published private(set) var reachable = true
    @Published private(set) var clock = Date()
    @Published private(set) var moment = Moment(phase: .idle)
    @Published private(set) var prompt: PendingPrompt?
    @Published private(set) var backdateHint: BackdateHint?
    @Published var lastError: String?
    /// Questions answered here, so they do not come back before the next
    /// answer arrives.
    @Published private(set) var answered: Set<Int64> = []
    @Published private(set) var busy = false
    @Published var backdateDismissed: Set<Int64> = []
    /// The collector has been asked at least once.
    private(set) var polled = false
    /// Rendering views offscreen: no windows, Shortcuts or effects.
    var headless = false

    let focus = FocusController()
    lazy var breakOverlay = BreakOverlay(model: self)
    lazy var windDown = WindDownPanel(model: self)
    lazy var effects = SessionEffects()
    lazy var windows = Windows(model: self)
    /// The main window's data and where it is.
    lazy var store = DataStore(model: self)
    let navigation = Navigation()
    lazy var morning = MorningController(model: self)

    private var ticker: Timer?
    private var polling: Task<Void, Never>?
    private var previous: Phase = .idle
    private var previousSession: Int64?
    /// The first answer only sets where things are: a restart mid-session
    /// shows no start effect.
    private var settled = false

    init(backend: Backend, helper: HelperSupervisor, demo: String?) {
        self.backend = backend
        self.helper = helper
        self.demo = demo
    }

    var earn: EarnState? { reply?.now?.earn }
    var settings: EarnSettings { earn?.settings ?? EarnSettings() }
    var tasks: [EarnTask] { earn?.tasks ?? [] }
    var sessionTask: EarnTask? { tasks.first { $0.id == moment.session?.taskId } }

    /// The answer is old: the collector could not reach the server for a
    /// while. The timeline is still followed.
    var stale: Bool {
        guard let fetched = reply?.fetchedAt else { return reply != nil }
        return clock.timeIntervalSince(fetched) > 10 * 60
    }

    func start() {
        ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
        polling = Task { [weak self] in
            while !Task.isCancelled {
                await self?.poll()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
        focus.check()
        morning.start()
    }

    func poll() async {
        let fresh = await backend.now()
        let waiting = await backend.prompt()
        let hint = await backend.backdate()
        reachable = fresh != nil
        if let fresh { reply = fresh }
        prompt = waiting
        backdateHint = hint
        polled = true
        tick()
    }

    func tick() {
        clock = Date()
        let next = Rules.moment(reply?.now, at: clock)
        if next != moment { moment = next }
        if headless { return }
        if next.phase != previous || next.session?.id != previousSession {
            transition(from: previous, to: next.phase)
            previous = next.phase
            previousSession = next.session?.id
        }
        focus.apply(moment.decision?.focus == true)
        windDown.update()
        morning.update()
        windows.welcomeOnFirstLaunch()
    }

    /// The slow effects at the edges of a session, and the break screen.
    private func transition(from old: Phase, to new: Phase) {
        appLog("phase \(old) → \(new)")
        if new == .rest {
            windDown.hide()
            breakOverlay.show()
        } else if old == .rest {
            breakOverlay.hide()
        }
        defer { if reply != nil { settled = true } }
        if settled, (new == .work && old != .windDown) || (new == .open && old != .open) {
            let title = new == .open ? (earn?.free == true ? "Free time" : "Window open") : (sessionTask?.title ?? "Work")
            effects.start(title: title, minutes: moment.minutesLeft(at: clock), warm: new == .open)
        }
    }

    // MARK: Actions

    private func send(_ method: String, _ path: String, _ body: [String: Any]? = nil) async -> Bool {
        busy = true
        defer { busy = false }
        let data = body.flatMap { try? JSONSerialization.data(withJSONObject: $0) }
        let (status, reply) = await backend.call(method, path, body: data)
        guard (200..<300).contains(status) else {
            // The server says {"error": {"code", "detail"}}; the collector
            // {"error", "message"}.
            let fields = try? JSONSerialization.jsonObject(with: reply) as? [String: Any]
            let message = (fields?["error"] as? [String: Any])?["detail"] as? String ?? fields?["message"] as? String
            lastError = message.map { $0.prefix(1).uppercased() + $0.dropFirst() }
                ?? (status == 0 ? "The collector can't be reached." : "That didn't work (\(status)).")
            appLog("\(method) \(path) → \(status) \(String(decoding: reply, as: UTF8.self).prefix(200))")
            return false
        }
        lastError = nil
        await poll()
        return true
    }

    func startWork(_ task: EarnTask) { Task { await send("POST", "earn/sessions", ["kind": "work", "task_id": task.id]) } }
    func openWindow() { Task { await send("POST", "earn/sessions", ["kind": "window"]) } }
    func startFree() { Task { await send("POST", "earn/sessions", ["kind": "free"]) } }
    func stop(done: Bool) {
        guard let id = moment.session?.id else { return }
        Task { await send("POST", "earn/sessions/\(id)/stop", ["done": done]) }
    }
    func urgent() { Task { await send("POST", "earn/break/urgent") } }
    func recovery(_ item: String) { Task { await send("POST", "earn/recovery", ["item": item]) } }

    func answer(_ question: Question, _ answer: String) {
        answered.insert(question.sessionId)
        Task {
            if !(await send("POST", "earn/sessions/\(question.sessionId)/answer", ["answer": answer])) {
                answered.remove(question.sessionId)
            }
        }
    }

    func backdate(_ hint: BackdateHint) {
        Task {
            if await send("POST", "earn/sessions/\(hint.sessionId)/backdate", ["started_at": JSON.format(hint.since)]) {
                backdateHint = nil
            }
        }
    }

    func answerPrompt(_ prompt: PendingPrompt, choice: Int) {
        self.prompt = nil
        Task { await backend.answer(prompt: prompt.id, choice: choice) }
    }

    func copyLogsNow() {
        var summary = "collector: \(helper.state)  restarts: \(helper.restarts)  reachable: \(reachable)"
        if let fetched = reply?.fetchedAt { summary += "  answer fetched: \(JSON.format(fetched))" }
        summary += "  phase: \(moment.phase)  mode: \(moment.decision?.mode ?? "none")"
        copyLogs(summary: summary)
    }

    /// The menu bar's colored dot: something waits in the panel.
    var hasNotice: Bool {
        if moment.phase == .rest { return false }
        return prompt != nil || helper.isDown || !reachable || visibleBackdate != nil || focus.needsSetup
            || (Rules.planDue(earn) && moment.phase == .idle)
    }

    var visibleBackdate: BackdateHint? {
        guard let hint = backdateHint, !backdateDismissed.contains(hint.sessionId), moment.session?.id == hint.sessionId,
              moment.phase == .work || moment.phase == .windDown else { return nil }
        return hint
    }
}
