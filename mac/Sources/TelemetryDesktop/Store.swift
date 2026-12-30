import AppKit
import Foundation
import TelemetryCore

/// What the main window shows and changes: the goals, tasks, habits, plans,
/// activity and settings, kept on this Mac so the window opens with the
/// last answer at once. Changes apply here first and go to the server in
/// order through the collector; one the server refuses is said quietly in
/// a toast and the part is read again. Nothing waits for the server.
@MainActor
final class DataStore: ObservableObject {
    unowned let model: AppModel

    @Published var goals: [Goal] = []
    @Published var tasks: [WorkTask] = []
    @Published var habits: [Habit] = []
    @Published var heatmap: Heatmap?
    @Published var reviews: [String: DayReview] = [:]
    @Published var plans: [String: DayPlan] = [:]
    @Published var summaries: [String: ActivitySummary] = [:]
    @Published var deviceDays: [String: DeviceDay] = [:]
    @Published var weeks: [String: ActivityDays] = [:]
    @Published var policy: PolicyVersion?
    @Published var lock: LockReply?
    @Published var labels: LabelsReply?
    @Published var devices: [PairedDevice]?
    @Published var extensions: ExtensionsReply?
    /// The distractions draft of Setup, sent only at its last step.
    @Published var setupEarn: EarnConfig?
    /// A refusal or a note, shown for a few seconds over the window.
    @Published var toast: String?
    /// Parts read at least once (from the server or the saved copy).
    @Published private(set) var loaded: Set<String> = []
    /// Changes not yet taken by the server.
    @Published private(set) var outbox: [Change] = []

    struct Change: Codable, Equatable {
        var method: String
        var path: String
        var body: Data?
        /// The part to read again after it is taken or refused.
        var part: String
    }

    /// The saved copy, in Application Support.
    private struct Saved: Codable {
        var goals: [Goal]?
        var tasks: [WorkTask]?
        var habits: [Habit]?
        var heatmap: Heatmap?
        var reviews: [String: DayReview]?
        var plans: [String: DayPlan]?
        var summaries: [String: ActivitySummary]?
        var deviceDays: [String: DeviceDay]?
        var weeks: [String: ActivityDays]?
        var policy: PolicyVersion?
        var lock: LockReply?
        var labels: LabelsReply?
        var devices: [PairedDevice]?
        var outbox: [Change]?
    }

    private var sending = false
    private var toastTimer: Timer?
    private var saveTimer: Timer?
    /// Next temporary ID for something added here before the server names it.
    private var nextLocal: Int64 = -1

    init(model: AppModel) {
        self.model = model
        if model.demo == nil { restore() }
    }

    var today: String { model.earn?.day ?? Rules.dayString(Date()) }

    // MARK: Saved copy

    private var file: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Telemetry")
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base.appendingPathComponent("desktop-window.json")
    }

    private func restore() {
        guard let data = try? Data(contentsOf: file), let saved = try? JSON.decoder.decode(Saved.self, from: data) else { return }
        goals = saved.goals ?? []
        tasks = saved.tasks ?? []
        habits = saved.habits ?? []
        heatmap = saved.heatmap
        reviews = saved.reviews ?? [:]
        plans = saved.plans ?? [:]
        summaries = saved.summaries ?? [:]
        deviceDays = saved.deviceDays ?? [:]
        weeks = saved.weeks ?? [:]
        policy = saved.policy
        lock = saved.lock
        labels = saved.labels
        devices = saved.devices
        outbox = saved.outbox ?? []
        if saved.goals != nil { loaded.formUnion(["goals", "tasks", "habits"]) }
        if saved.policy != nil { loaded.insert("policy") }
    }

    /// Saved a moment after the last change, off the main thread's way.
    private func scheduleSave() {
        guard model.demo == nil else { return }
        saveTimer?.invalidate()
        saveTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: false) { [weak self] _ in
            Task { @MainActor in self?.saveNow() }
        }
    }

    private func saveNow() {
        // Only the days near today are kept.
        let keep = Set((-14...7).map { Days.shift(today, by: $0) })
        let saved = Saved(goals: goals, tasks: tasks, habits: habits, heatmap: heatmap, reviews: reviews.filter { keep.contains($0.key) },
                          plans: plans.filter { keep.contains($0.key) }, summaries: summaries.filter { keep.contains($0.key) },
                          deviceDays: deviceDays.filter { keep.contains($0.key) }, weeks: weeks.filter { keep.contains($0.key) },
                          policy: policy, lock: lock, labels: labels, devices: devices, outbox: outbox)
        let target = file
        if let data = try? JSON.encoder.encode(saved) {
            Task.detached { try? data.write(to: target, options: .atomic) }
        }
    }

    // MARK: Reading

    private func get<T: Decodable>(_ path: String, as type: T.Type) async -> T? {
        let (status, data) = await model.backend.call("GET", path, body: nil)
        guard (200..<300).contains(status) else { return nil }
        return try? JSON.decoder.decode(T.self, from: data)
    }

    private struct GoalsReply: Decodable { var goals: [Goal]? }
    private struct TasksReply: Decodable { var tasks: [WorkTask]? }
    private struct HabitsReply: Decodable { var habits: [Habit]? }
    private struct PolicyReply: Decodable { var policy: PolicyVersion? }
    private struct DevicesReply: Decodable { var devices: [PairedDevice]? }

    /// Reads one part again. A part the server can't give keeps what is
    /// shown.
    func refresh(_ part: String, day: String? = nil) async {
        let day = day ?? today
        switch part {
        case "goals":
            if let reply = await get("goals", as: GoalsReply.self) { goals = reply.goals ?? [] }
        case "tasks":
            if let reply = await get("tasks", as: TasksReply.self) { tasks = reply.tasks ?? [] }
        case "habits":
            if let reply = await get("habits", as: HabitsReply.self) { habits = reply.habits ?? [] }
        case "heatmap":
            if let reply = await get("device/habits/heatmap?days=371", as: Heatmap.self) { heatmap = reply }
        case "review":
            if let reply = await get("earn/day/\(day)", as: DayReview.self) { reviews[day] = reply }
        case "plan":
            if let reply = await get("earn/plan/\(day)", as: DayPlan.self) { plans[day] = reply }
        case "summary":
            if let reply = await get("activity/summary?date=\(day)", as: ActivitySummary.self) { summaries[day] = reply }
        case "deviceDay":
            if let reply = await get("device/day?date=\(day)", as: DeviceDay.self) { deviceDays[day] = reply }
        case "week":
            if let reply = await get("activity/days?from=\(Days.shift(day, by: -6))&to=\(day)", as: ActivityDays.self) { weeks[day] = reply }
        case "policy":
            if let reply = await get("policy/config", as: PolicyReply.self), let version = reply.policy { policy = version }
        case "lock":
            if let reply = await get("lock", as: LockReply.self) { lock = reply }
        case "labels":
            if let reply = await get("activity-labels", as: LabelsReply.self) { labels = reply }
        case "devices":
            if let reply = await get("devices", as: DevicesReply.self) { devices = reply.devices ?? [] }
        case "extensions":
            extensions = await model.backend.extensions()
        default:
            break
        }
        loaded.insert(part)
        scheduleSave()
    }

    func refresh(_ parts: [String], day: String? = nil) async {
        await withTaskGroup(of: Void.self) { group in
            for part in parts {
                group.addTask { await self.refresh(part, day: day) }
            }
        }
    }

    /// The window opened: what every page needs, the neighbouring days too.
    func refreshAll() async {
        await refresh(["goals", "tasks", "habits", "heatmap", "review", "plan", "policy", "lock"])
        await refresh(["plan"], day: Days.shift(today, by: 1))
        await refresh(["summary", "deviceDay", "week"])
        await refresh(["labels", "devices", "extensions"])
        await flush()
    }

    // MARK: Changing

    /// Sends a change after applying it here. It waits in the outbox while
    /// the server can't be reached; a refusal is said quietly.
    func send(_ method: String, _ path: String, _ body: Any? = nil, part: String) {
        let data = body.flatMap { try? JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }
        outbox.append(Change(method: method, path: path, body: data, part: part))
        scheduleSave()
        Task { await flush() }
    }

    func send<T: Encodable>(_ method: String, _ path: String, encoded: T, part: String) {
        outbox.append(Change(method: method, path: path, body: try? JSON.encoder.encode(encoded), part: part))
        scheduleSave()
        Task { await flush() }
    }

    func flush() async {
        guard !sending else { return }
        sending = true
        defer { sending = false }
        while let change = outbox.first {
            let (status, reply) = await model.backend.call(change.method, change.path, body: change.body)
            if status == 0 || status == 502 || status == 503 || status == 504 {
                // Not reached: kept, and tried again later.
                DispatchQueue.main.asyncAfter(deadline: .now() + 30) { [weak self] in Task { await self?.flush() } }
                return
            }
            outbox.removeFirst()
            scheduleSave()
            if !(200..<300).contains(status) {
                say(refusal(status, reply))
                appLog("\(change.method) \(change.path) → \(status) \(String(decoding: reply, as: UTF8.self).prefix(200))")
            }
            await refresh(change.part, day: change.part == "plan" || change.part == "review" ? dayIn(change.path) : nil)
            if change.path.hasPrefix("earn/") || change.path.hasPrefix("tasks") || change.path.hasPrefix("habits") {
                await model.poll()
            }
        }
    }

    private func dayIn(_ path: String) -> String? {
        path.split(separator: "/").last.map(String.init).flatMap { $0.count == 10 && $0.hasPrefix("20") ? $0 : nil }
    }

    private func refusal(_ status: Int, _ data: Data) -> String {
        let fields = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        let words = (fields?["error"] as? [String: Any])?["detail"] as? String ?? fields?["message"] as? String
        return words.map { "Not saved: " + $0 } ?? "Not saved: the server refused it (\(status))."
    }

    func say(_ text: String) {
        toast = text
        toastTimer?.invalidate()
        toastTimer = Timer.scheduledTimer(withTimeInterval: 6, repeats: false) { [weak self] _ in
            Task { @MainActor in self?.toast = nil }
        }
    }

    private func localID() -> Int64 {
        defer { nextLocal -= 1 }
        return nextLocal
    }

    // Goals

    func addGoal(_ title: String) {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { return }
        goals.append(Goal(id: localID(), title: title, serves: [], position: goals.count))
        send("POST", "goals", ["title": title], part: "goals")
    }

    func changeGoal(_ id: Int64, _ fields: [String: Any], apply: (inout Goal) -> Void) {
        guard id > 0, let index = goals.firstIndex(where: { $0.id == id }) else { return }
        apply(&goals[index])
        send("PATCH", "goals/\(id)", fields, part: "goals")
    }

    // Tasks

    /// A new task's range is just its usual minutes until it is widened
    /// under Advanced, as in the panel.
    func addTask(_ title: String, kind: String, goal: Int64?, minutes: Int) {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, minutes > 0 else { return }
        tasks.append(WorkTask(id: localID(), title: title, goalId: goal, kind: kind, weekdays: [], minMinutes: minutes, maxMinutes: minutes,
                              defaultMinutes: minutes, position: tasks.count))
        var body: [String: Any] = ["title": title, "kind": kind, "weekdays": [Int](), "min_minutes": minutes, "max_minutes": minutes,
                                   "default_minutes": minutes, "position": tasks.count - 1]
        if let goal { body["goal_id"] = goal }
        send("POST", "tasks", body, part: "tasks")
    }

    func changeTask(_ id: Int64, _ fields: [String: Any], apply: (inout WorkTask) -> Void) {
        guard id > 0, let index = tasks.firstIndex(where: { $0.id == id }) else { return }
        apply(&tasks[index])
        send("PATCH", "tasks/\(id)", fields, part: "tasks")
    }

    // Habits

    func addHabit(_ name: String) {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        habits.append(Habit(id: localID(), name: name, position: habits.count))
        send("POST", "habits", ["name": name], part: "habits")
    }

    func changeHabit(_ id: Int64, _ fields: [String: Any], apply: (inout Habit) -> Void) {
        guard id > 0, let index = habits.firstIndex(where: { $0.id == id }) else { return }
        apply(&habits[index])
        send("PATCH", "habits/\(id)", fields, part: "habits")
    }

    /// Today's ticks, from the day's review.
    func ticked(_ id: Int64) -> Bool { reviews[today]?.habits.first { $0.id == id }?.done ?? false }

    func tick(_ id: Int64, _ done: Bool) {
        guard id > 0 else { return }
        if var review = reviews[today] {
            if let index = review.habits.firstIndex(where: { $0.id == id }) {
                review.habits[index].done = done
            } else if let habit = habits.first(where: { $0.id == id }) {
                review.habits.append(.init(id: id, name: habit.name, done: done, group: habit.group))
            }
            reviews[today] = review
        }
        // The heatmap's today follows at once too.
        if var map = heatmap, let index = map.habits.firstIndex(where: { $0.id == id }) {
            map.habits[index].days?[today] = done ? "done" : "none"
            heatmap = map
        }
        send("POST", "habits/\(id)/\(done ? "tick" : "untick")", [:], part: "review")
        Task {
            // The runs come from the server.
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            await refresh("heatmap")
        }
    }

    // Plans

    func savePlan(_ plan: DayPlan, day: String, confirm: Bool) {
        var shown = plan
        if confirm { shown.confirmed = true }
        if shown.dead {
            for index in shown.items.indices { shown.items[index].minutes = shown.items[index].minMinutes ?? shown.items[index].minutes }
        }
        plans[day] = shown
        send("PUT", "earn/plan/\(day)", encoded: PlanSave(plan: shown, confirm: confirm), part: "plan")
    }

    // Settings

    func savePolicy(_ version: PolicyVersion, note: String) {
        struct Save: Encodable {
            var config: [String: JSONValue]
            var note: String
        }
        policy = version
        send("PUT", "policy/config", encoded: Save(config: version.config, note: note), part: "policy")
    }

    func saveBedtime(_ bedtime: LockReply.Bedtime) {
        lock?.bedtime = bedtime
        send("PUT", "lock", encoded: ["bedtime": bedtime], part: "lock")
    }

    func savePostLimit(_ limit: LockReply.PostLimit) {
        send("PUT", "lock", encoded: ["post_limit": limit], part: "lock")
    }

    func removeLabel(_ label: ActivityLabel) {
        labels?.labels.removeAll { $0.id == label.id }
        send("DELETE", "activity-labels/\(label.id)", part: "labels")
    }

    func decide(_ proposal: LabelProposal, accept: Bool) {
        labels?.proposals.removeAll { $0.id == proposal.id }
        send("POST", "activity-label-proposals/\(proposal.id)/\(accept ? "accept" : "reject")", ["content_hash": proposal.contentHash], part: "labels")
    }
}
