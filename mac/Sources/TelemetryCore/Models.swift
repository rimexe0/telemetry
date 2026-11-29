import Foundation

// The shapes of the server's /v1/device/now answer and its `earn` state
// (docs/tasks-and-pomodoro.md in the notes). Every field is optional so an
// older or newer server never stops the app from showing what it can.

/// What the collector's local API returns at /api/telemetry/now: the last
/// answer it fetched, kept across restarts.
public struct NowReply: Codable, Equatable {
    public var fetchedAt: Date?
    public var now: DeviceNow?
    public init(fetchedAt: Date? = nil, now: DeviceNow? = nil) {
        self.fetchedAt = fetchedAt
        self.now = now
    }
    enum CodingKeys: String, CodingKey { case fetchedAt = "fetched_at", now }
}

public struct DeviceNow: Codable, Equatable {
    public var timeline: [Segment]?
    public var earn: EarnState?
    public var fingerprint: String?
    public init(timeline: [Segment]? = nil, earn: EarnState? = nil, fingerprint: String? = nil) {
        self.timeline = timeline
        self.earn = earn
        self.fingerprint = fingerprint
    }
}

public struct Segment: Codable, Equatable {
    public var from: Date
    public var to: Date
    public var decision: Decision
    public init(from: Date, to: Date, decision: Decision) {
        self.from = from
        self.to = to
        self.decision = decision
    }
}

public struct Decision: Codable, Equatable {
    public var mode: String
    public var reason: String?
    public var focus: Bool?
    public var rest: Bool?
    public var blockAll: Bool?
    public var grayscale: Bool?
    public init(mode: String, reason: String? = nil, focus: Bool? = nil, rest: Bool? = nil, blockAll: Bool? = nil, grayscale: Bool? = nil) {
        self.mode = mode
        self.reason = reason
        self.focus = focus
        self.rest = rest
        self.blockAll = blockAll
        self.grayscale = grayscale
    }
    enum CodingKeys: String, CodingKey {
        case mode, reason, focus, rest, grayscale
        case blockAll = "block_all"
    }
}

public struct EarnState: Codable, Equatable {
    public var enabled: Bool?
    public var day: String?
    public var dead: Bool?
    public var confirmed: Bool?
    public var tasks: [EarnTask]?
    public var gate: Gate?
    public var bank: Bank?
    public var free: Bool?
    public var session: Session?
    public var question: Question?
    public var recovery: [Recovery]?
    public var settings: EarnSettings?
    /// Whether a window can start now, and why not.
    public var canOpen: Bool?
    public var openReason: String?
    public init() {}
    enum CodingKeys: String, CodingKey {
        case enabled, day, dead, confirmed, tasks, gate, bank, free, session, question, recovery, settings
        case canOpen = "can_open", openReason = "open_reason"
    }
}

public struct EarnTask: Codable, Equatable, Identifiable {
    public var id: Int64
    public var title: String
    public var goal: String?
    public var target: Double?
    public var worked: Double?
    public var level: Int?
    public var levels: [Double]?
    public var nextLevelIn: Double?
    public var done: Bool?
    public var started: Bool?
    public var targets: [String]?
    public var min: Double?
    public var max: Double?
    public init(id: Int64, title: String, goal: String? = nil, target: Double? = nil, worked: Double? = nil, level: Int? = nil,
                levels: [Double]? = nil, nextLevelIn: Double? = nil, done: Bool? = nil, started: Bool? = nil) {
        self.id = id
        self.title = title
        self.goal = goal
        self.target = target
        self.worked = worked
        self.level = level
        self.levels = levels
        self.nextLevelIn = nextLevelIn
        self.done = done
        self.started = started
    }
    enum CodingKeys: String, CodingKey {
        case id, title, goal, target, worked, level, levels, done, started, targets, min, max
        case nextLevelIn = "next_level_in"
    }
}

public struct Gate: Codable, Equatable {
    public var met: Bool
    public var needs: [Need]?
    public init(met: Bool, needs: [Need]? = nil) {
        self.met = met
        self.needs = needs
    }
}

/// An item the gate waits for: the server may send a name, or an item
/// {kind, id, title}.
public struct Need: Codable, Equatable {
    public var title: String
    public init(title: String) { self.title = title }
    enum CodingKeys: String, CodingKey { case title, id, name, kind }
    public init(from decoder: Decoder) throws {
        if let single = try? decoder.singleValueContainer(), let text = try? single.decode(String.self) {
            title = text
            return
        }
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        title = (try? keyed.decode(String.self, forKey: .title)) ?? (try? keyed.decode(String.self, forKey: .name))
            ?? (try? keyed.decode(String.self, forKey: .id)) ?? "something"
    }
    public func encode(to encoder: Encoder) throws {
        var keyed = encoder.container(keyedBy: CodingKeys.self)
        try keyed.encode(title, forKey: .title)
    }
}

public struct Bank: Codable, Equatable {
    public var minutes: Double
    public var grayscaleMinutes: Double?
    public init(minutes: Double, grayscaleMinutes: Double? = nil) {
        self.minutes = minutes
        self.grayscaleMinutes = grayscaleMinutes
    }
    enum CodingKeys: String, CodingKey {
        case minutes
        case grayscaleMinutes = "grayscale_minutes"
    }
}

public struct Session: Codable, Equatable {
    public var id: Int64
    public var kind: String
    public var taskId: Int64?
    public var phase: String?
    public var startedAt: Date?
    public var workEnd: Date?
    public var breakEnd: Date?
    public var half: Bool?
    public var phaseEnd: Date?
    public var number: Int?
    public var longBreak: Bool?
    public var backdatedFrom: Date?
    /// When the wind-down starts; the end of the open stretch when the
    /// session has none (a half pomodoro, a window).
    public var windDown: Date?
    public var endedAt: Date?
    public var urgentAt: Date?
    public var task: String?
    /// What each stretch of the pomodoro (about three minutes) was mostly
    /// spent on: "task", "other", "distraction" or "none". Sent in a work
    /// session's wind-down and break, for the break screen's drops.
    public var drops: [String]?
    public init(id: Int64, kind: String, taskId: Int64? = nil, phase: String? = nil, startedAt: Date? = nil, workEnd: Date? = nil,
                breakEnd: Date? = nil, half: Bool? = nil, number: Int? = nil, longBreak: Bool? = nil) {
        self.id = id
        self.kind = kind
        self.taskId = taskId
        self.phase = phase
        self.startedAt = startedAt
        self.workEnd = workEnd
        self.breakEnd = breakEnd
        self.half = half
        self.number = number
        self.longBreak = longBreak
    }
    enum CodingKeys: String, CodingKey {
        case id, kind, phase, half, number, task, drops
        case taskId = "task_id", startedAt = "started_at", workEnd = "work_end", breakEnd = "break_end"
        case phaseEnd = "phase_end", longBreak = "long_break", backdatedFrom = "backdated_from", windDown = "wind_down"
        case endedAt = "ended_at", urgentAt = "urgent_at"
    }
}

public struct Seen: Codable, Equatable, Hashable {
    public var name: String
    public var minutes: Double
    public init(name: String, minutes: Double) {
        self.name = name
        self.minutes = minutes
    }
}

public struct Question: Codable, Equatable {
    public var sessionId: Int64
    public var task: String?
    public var seen: [Seen]?
    public var insights: [String: JSONValue]?
    public init(sessionId: Int64, task: String? = nil, seen: [Seen]? = nil, insights: [String: JSONValue]? = nil) {
        self.sessionId = sessionId
        self.task = task
        self.seen = seen
        self.insights = insights
    }
    enum CodingKeys: String, CodingKey {
        case task, seen, insights
        case sessionId = "session_id"
    }

    /// What the session saw: inside the insights, as the server sends it.
    public var seenItems: [Seen] {
        if let seen, !seen.isEmpty { return seen }
        guard case .array(let items)? = insights?["seen"] else { return [] }
        return items.compactMap { item in
            guard let name = item["name"]?.string, let minutes = item["minutes"]?.number else { return nil }
            return Seen(name: name, minutes: minutes)
        }
    }
}

public struct Recovery: Codable, Equatable, Hashable {
    public var item: String
    public var done: Bool
    public init(item: String, done: Bool) {
        self.item = item
        self.done = done
    }
}

public struct EarnSettings: Codable, Equatable {
    public var workMinutes: Double?
    public var breakMinutes: Double?
    public var windDownMinutes: Double?
    public var windowMinutes: Double?
    public init(workMinutes: Double? = nil, breakMinutes: Double? = nil, windDownMinutes: Double? = nil, windowMinutes: Double? = nil) {
        self.workMinutes = workMinutes
        self.breakMinutes = breakMinutes
        self.windDownMinutes = windDownMinutes
        self.windowMinutes = windowMinutes
    }
    enum CodingKeys: String, CodingKey {
        case workMinutes = "work_minutes", breakMinutes = "break_minutes"
        case windDownMinutes = "wind_down_minutes", windowMinutes = "window_minutes"
    }
    public var work: Double { workMinutes.flatMap { $0 > 0 ? $0 : nil } ?? 25 }
    public var windDown: Double { windDownMinutes.flatMap { $0 > 0 ? $0 : nil } ?? 2 }
}

/// A day's plan as GET /v1/earn/plan/{day} answers it. The spec fixes the
/// PUT body; the answer is read leniently.
public struct DayPlan: Codable, Equatable {
    public var day: String?
    public var dead: Bool
    public var confirmed: Bool?
    public var items: [PlanItem]
    public init(day: String? = nil, dead: Bool = false, confirmed: Bool? = nil, items: [PlanItem] = []) {
        self.day = day
        self.dead = dead
        self.confirmed = confirmed
        self.items = items
    }
    enum CodingKeys: String, CodingKey { case day, dead, confirmed, items, plan, tasks, confirmedAt = "confirmed_at" }

    struct TaskInfo: Decodable {
        var id: Int64
        var title: String
        var minMinutes: Double?
        var maxMinutes: Double?
        var archivedAt: String?
        enum CodingKeys: String, CodingKey {
            case id, title
            case minMinutes = "min_minutes", maxMinutes = "max_minutes", archivedAt = "archived_at"
        }
    }

    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        // Either the plan itself or {"plan": {...}, "tasks": [...]}, whose
        // tasks give the items their titles and ranges.
        if var inner = try? keyed.decode(DayPlan.self, forKey: .plan) {
            if let tasks = try? keyed.decode([TaskInfo].self, forKey: .tasks) {
                let byID = Dictionary(tasks.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
                for index in inner.items.indices {
                    guard let task = byID[inner.items[index].taskId] else { continue }
                    inner.items[index].title = inner.items[index].title ?? task.title
                    inner.items[index].minMinutes = inner.items[index].minMinutes ?? task.minMinutes
                    inner.items[index].maxMinutes = inner.items[index].maxMinutes ?? task.maxMinutes
                }
            }
            self = inner
            return
        }
        day = try? keyed.decode(String.self, forKey: .day)
        dead = (try? keyed.decode(Bool.self, forKey: .dead)) ?? false
        confirmed = (try? keyed.decode(Bool.self, forKey: .confirmed)) ?? ((try? keyed.decodeNil(forKey: .confirmedAt)) == false ? true : nil)
        items = (try? keyed.decode([PlanItem].self, forKey: .items)) ?? []
    }
    public func encode(to encoder: Encoder) throws {
        var keyed = encoder.container(keyedBy: CodingKeys.self)
        try keyed.encodeIfPresent(day, forKey: .day)
        try keyed.encode(dead, forKey: .dead)
        try keyed.encodeIfPresent(confirmed, forKey: .confirmed)
        try keyed.encode(items, forKey: .items)
    }
}

public struct PlanItem: Codable, Equatable, Identifiable {
    public var taskId: Int64
    public var title: String?
    public var minutes: Double
    public var minMinutes: Double?
    public var maxMinutes: Double?
    public var id: Int64 { taskId }
    public init(taskId: Int64, title: String? = nil, minutes: Double, minMinutes: Double? = nil, maxMinutes: Double? = nil) {
        self.taskId = taskId
        self.title = title
        self.minutes = minutes
        self.minMinutes = minMinutes
        self.maxMinutes = maxMinutes
    }
    enum CodingKeys: String, CodingKey {
        case title, minutes
        case taskId = "task_id", minMinutes = "min_minutes", maxMinutes = "max_minutes"
    }
}

/// The PUT /v1/earn/plan/{day} body.
public struct PlanSave: Codable, Equatable {
    public struct Item: Codable, Equatable {
        public var taskId: Int64
        public var minutes: Int
        enum CodingKeys: String, CodingKey {
            case minutes
            case taskId = "task_id"
        }
    }
    public var dead: Bool
    public var items: [Item]
    public var confirm: Bool
    public init(plan: DayPlan, confirm: Bool) {
        dead = plan.dead
        items = plan.items.map { Item(taskId: $0.taskId, minutes: Int($0.minutes.rounded())) }
        self.confirm = confirm
    }
}

/// A notice the collector waits on an answer for (GET /api/telemetry/prompt).
public struct PendingPrompt: Codable, Equatable, Identifiable {
    public var id: Int64
    public var title: String
    public var detail: String?
    public var options: [String]
    public var until: Date?
    public init(id: Int64, title: String, detail: String? = nil, options: [String], until: Date? = nil) {
        self.id = id
        self.title = title
        self.detail = detail
        self.options = options
        self.until = until
    }
}

/// An earlier start the collector offers (GET /api/telemetry/backdate).
public struct BackdateHint: Codable, Equatable {
    public var sessionId: Int64
    public var taskId: Int64
    public var task: String
    public var since: Date
    public init(sessionId: Int64, taskId: Int64, task: String, since: Date) {
        self.sessionId = sessionId
        self.taskId = taskId
        self.task = task
        self.since = since
    }
    enum CodingKeys: String, CodingKey {
        case task, since
        case sessionId = "session_id", taskId = "task_id"
    }
}

/// Any JSON value, for parts of the answer the app shows without knowing
/// their exact shape (session insights).
public enum JSONValue: Codable, Equatable, Hashable {
    case string(String), number(Double), bool(Bool), object([String: JSONValue]), array([JSONValue]), null

    public init(from decoder: Decoder) throws {
        let single = try decoder.singleValueContainer()
        if single.decodeNil() { self = .null }
        else if let value = try? single.decode(Bool.self) { self = .bool(value) }
        else if let value = try? single.decode(Double.self) { self = .number(value) }
        else if let value = try? single.decode(String.self) { self = .string(value) }
        else if let value = try? single.decode([JSONValue].self) { self = .array(value) }
        else { self = .object(try single.decode([String: JSONValue].self)) }
    }

    public func encode(to encoder: Encoder) throws {
        var single = encoder.singleValueContainer()
        switch self {
        case .string(let value): try single.encode(value)
        case .number(let value): try single.encode(value)
        case .bool(let value): try single.encode(value)
        case .object(let value): try single.encode(value)
        case .array(let value): try single.encode(value)
        case .null: try single.encodeNil()
        }
    }

    public var number: Double? { if case .number(let value) = self { return value }; return nil }
    public var string: String? { if case .string(let value) = self { return value }; return nil }
    public subscript(key: String) -> JSONValue? { if case .object(let value) = self { return value[key] }; return nil }
}

public enum JSON {
    /// Decodes the server's dates, with or without fractional seconds.
    public static let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let text = try decoder.singleValueContainer().decode(String.self)
            if let date = parseDate(text) { return date }
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a date: \(text)"))
        }
        return decoder
    }()

    public static let encoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .custom { date, encoder in
            var single = encoder.singleValueContainer()
            try single.encode(format(date))
        }
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }()

    public static func parseDate(_ text: String) -> Date? {
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = fractional.date(from: text) { return date }
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        return plain.date(from: text)
    }

    public static func format(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.string(from: date)
    }
}
