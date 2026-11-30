import Foundation
import TelemetryCore

/// What the menu bar talks to: the collector's local API, or made-up data
/// in demo mode.
protocol Backend: AnyObject {
    /// The cached decision answer; nil when the collector cannot be reached.
    func now() async -> NowReply?
    /// One server call through the collector; path is after /v1/.
    func call(_ method: String, _ path: String, body: Data?) async -> (status: Int, data: Data)
    func prompt() async -> PendingPrompt?
    func answer(prompt id: Int64, choice: Int) async
    func backdate() async -> BackdateHint?
    /// Which browsers' extensions checked in, and where it is kept.
    func extensions() async -> ExtensionsReply?
}

/// The collector on 127.0.0.1:5600. It holds the device credentials; the
/// app never does.
final class LocalBackend: Backend {
    let base: URL
    let session: URLSession

    init(base: URL = URL(string: "http://127.0.0.1:5600/api/telemetry/")!) {
        self.base = base
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 20
        configuration.waitsForConnectivity = false
        session = URLSession(configuration: configuration)
    }

    private func get<T: Decodable>(_ path: String, as: T.Type) async -> T? {
        guard let url = URL(string: path, relativeTo: base),
              let (data, response) = try? await session.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return try? JSON.decoder.decode(T.self, from: data)
    }

    func now() async -> NowReply? { await get("now", as: NowReply.self) }

    func call(_ method: String, _ path: String, body: Data?) async -> (status: Int, data: Data) {
        guard let url = URL(string: "v1/" + path, relativeTo: base) else { return (0, Data()) }
        var request = URLRequest(url: url)
        request.httpMethod = method
        if method != "GET" {
            request.httpBody = body ?? Data("{}".utf8)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        guard let (data, response) = try? await session.data(for: request) else { return (0, Data()) }
        return ((response as? HTTPURLResponse)?.statusCode ?? 0, data)
    }

    private struct PromptReply: Decodable { var prompt: PendingPrompt? }
    private struct HintReply: Decodable { var hint: BackdateHint? }

    func prompt() async -> PendingPrompt? { await get("prompt", as: PromptReply.self)?.prompt }

    func answer(prompt id: Int64, choice: Int) async {
        guard let url = URL(string: "prompt/\(id)", relativeTo: base) else { return }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data("{\"choice\":\(choice)}".utf8)
        _ = try? await session.data(for: request)
    }

    func backdate() async -> BackdateHint? { await get("backdate", as: HintReply.self)?.hint }

    func extensions() async -> ExtensionsReply? { await get("extensions", as: ExtensionsReply.self) }
}

/// Demo mode: a scenario from TelemetryCore.Demo that reacts to the
/// buttons, so the whole flow can be looked at without a server.
final class DemoBackend: Backend {
    private var answer: DeviceNow
    private var pending: PendingPrompt?
    private let offline: Bool
    private var hint: BackdateHint?

    init(scenario: String) {
        let now = Date()
        answer = Demo.answer(scenario, now: now)
        offline = scenario == "offline"
        if scenario == "work" {
            hint = BackdateHint(sessionId: 41, taskId: 3, task: "Japanese", since: now.addingTimeInterval(-19 * 60))
        }
        if scenario == "idle" {
            pending = PendingPrompt(id: 1, title: "Your turn: Portfolio site", detail: "Its agent stopped 4 min ago.", options: ["OK"])
        }
    }

    func now() async -> NowReply? {
        if offline { return NowReply(fetchedAt: Date().addingTimeInterval(-40 * 60), now: answer) }
        return NowReply(fetchedAt: Date(), now: answer)
    }

    func call(_ method: String, _ path: String, body: Data?) async -> (status: Int, data: Data) {
        let now = Date()
        let minute: TimeInterval = 60
        let fields = body.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
        if method == "GET", let data = catalog(path) { return (200, data) }
        switch (method, path) {
        case ("POST", "earn/sessions"):
            let kind = fields["kind"] as? String ?? "work"
            let length = kind == "work" ? 25 * minute : 8 * minute
            var session = Session(id: 50, kind: kind, taskId: (fields["task_id"] as? NSNumber)?.int64Value, phase: "work",
                                  startedAt: now, workEnd: now.addingTimeInterval(length), breakEnd: now.addingTimeInterval(length + 5 * minute))
            session.phaseEnd = session.workEnd
            answer.earn?.session = session
            answer.timeline = [Segment(from: now.addingTimeInterval(-minute), to: session.workEnd!,
                                       decision: Decision(mode: kind == "work" ? "work" : "leisure", focus: kind == "work")),
                               Segment(from: session.workEnd!, to: session.breakEnd!, decision: Decision(mode: "break", focus: true, rest: true)),
                               Segment(from: session.breakEnd!, to: now.addingTimeInterval(3 * 3600), decision: Decision(mode: "closed"))]
            if kind == "window" { answer.earn?.bank?.minutes = 0 }
        case ("POST", "earn/break/urgent"):
            answer.earn?.session = nil
            answer.timeline = [Segment(from: now.addingTimeInterval(-minute), to: now.addingTimeInterval(3 * 3600), decision: Decision(mode: "closed"))]
        case ("POST", let stop) where stop.hasSuffix("/stop"):
            if var session = answer.earn?.session {
                session.workEnd = now
                session.breakEnd = now.addingTimeInterval(5 * minute)
                answer.earn?.session = session
                answer.timeline = [Segment(from: now.addingTimeInterval(-minute), to: now, decision: Decision(mode: "work")),
                                   Segment(from: now, to: session.breakEnd!, decision: Decision(mode: "break", rest: true)),
                                   Segment(from: session.breakEnd!, to: now.addingTimeInterval(3 * 3600), decision: Decision(mode: "closed"))]
            }
        case ("POST", let answerPath) where answerPath.hasSuffix("/answer"):
            answer.earn?.question = nil
        case ("POST", let backdate) where backdate.hasSuffix("/backdate"):
            if let started = (fields["started_at"] as? String).flatMap(JSON.parseDate) {
                let before = answer.earn?.session?.startedAt
                answer.earn?.session?.backdatedFrom = before
                answer.earn?.session?.startedAt = started
            }
            hint = nil
        case ("POST", "earn/recovery"):
            if let item = fields["item"] as? String, let index = answer.earn?.recovery?.firstIndex(where: { $0.item == item }) {
                answer.earn?.recovery?[index].done = true
                answer.earn?.bank?.minutes += 3
                let gray = answer.earn?.bank?.grayscaleMinutes ?? 0
                answer.earn?.bank?.grayscaleMinutes = gray + 3
            }
        case ("PUT", let plan) where plan.hasPrefix("earn/plan/"):
            if fields["confirm"] as? Bool == true, plan == "earn/plan/\(answer.earn?.day ?? "")" { answer.earn?.confirmed = true }
        case ("GET", let plan) where plan.hasPrefix("earn/plan/"):
            let items = (answer.earn?.tasks ?? []).map { task in
                PlanItem(taskId: task.id, title: task.title, minutes: task.target ?? 30, minMinutes: 10, maxMinutes: 120)
            }
            let day = DayPlan(day: String(plan.dropFirst("earn/plan/".count)), dead: false, confirmed: false, items: items)
            return (200, (try? JSON.encoder.encode(day)) ?? Data())
        case ("POST", let done) where done.hasPrefix("tasks/"):
            if let id = Int64(done.split(separator: "/")[1]), let index = answer.earn?.tasks?.firstIndex(where: { $0.id == id }) {
                answer.earn?.tasks?[index].done = done.hasSuffix("/done")
            }
        default:
            break
        }
        return (200, Data("{}".utf8))
    }

    func prompt() async -> PendingPrompt? { pending }
    func answer(prompt id: Int64, choice: Int) async { pending = nil }
    func backdate() async -> BackdateHint? { hint }
    func extensions() async -> ExtensionsReply? { DemoCatalog.extensions(now: Date()) }

    /// The main window's reads, from DemoCatalog; its writes are taken.
    private func catalog(_ path: String) -> Data? {
        let today = answer.earn?.day ?? Rules.dayString(Date())
        let route = String(path.split(separator: "?").first ?? "")
        let query = path.split(separator: "?").dropFirst().first.map(String.init) ?? ""
        let date = query.split(separator: "&").compactMap { part -> String? in
            let pair = part.split(separator: "=")
            return pair.count == 2 && (pair[0] == "date" || pair[0] == "to") ? String(pair[1]) : nil
        }.first ?? today
        func encode<T: Encodable>(_ value: T) -> Data? { try? JSON.encoder.encode(value) }
        switch route {
        case "goals": return encode(["goals": DemoCatalog.goals])
        case "tasks": return encode(["tasks": DemoCatalog.tasks])
        case "habits": return encode(["habits": DemoCatalog.habits])
        case "device/habits/heatmap": return encode(DemoCatalog.heatmap(today: today))
        case "activity/summary": return encode(DemoCatalog.summary())
        case "activity/days": return encode(DemoCatalog.week(today: date))
        case "device/day": return encode(DemoCatalog.deviceDay(today: date, now: Date()))
        case "policy/config": return encode(["policy": DemoCatalog.policy])
        case "lock": return encode(DemoCatalog.lock)
        case "activity-labels": return encode(DemoCatalog.labels)
        case "devices": return encode(["devices": DemoCatalog.devices])
        default:
            if route.hasPrefix("earn/day/") {
                var review = DemoCatalog.review(today: today)
                review.state = answer.earn
                return encode(review)
            }
            return nil
        }
    }
}
