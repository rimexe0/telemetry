import Foundation

// The shapes of the owner's routes the main window reads (goals, tasks,
// habits, the heatmap, the day's review, activity, settings). Every field
// the server may leave out is optional, so a different server version never
// stops the window from showing what it can.

public struct Goal: Codable, Equatable, Identifiable, Hashable {
    public var id: Int64
    public var title: String
    public var serves: [Int64]?
    public var position: Int?
    public var archivedAt: String?
    public init(id: Int64, title: String, serves: [Int64]? = nil, position: Int? = nil, archivedAt: String? = nil) {
        self.id = id
        self.title = title
        self.serves = serves
        self.position = position
        self.archivedAt = archivedAt
    }
    enum CodingKeys: String, CodingKey {
        case id, title, serves, position
        case archivedAt = "archived_at"
    }
    public var archived: Bool { archivedAt != nil }
}

/// A task as GET /v1/tasks lists it ("Task" is Swift's own word).
public struct WorkTask: Codable, Equatable, Identifiable, Hashable {
    public var id: Int64
    public var title: String
    public var goalId: Int64?
    public var kind: String
    public var weekdays: [Int]?
    public var minMinutes: Int
    public var maxMinutes: Int
    public var defaultMinutes: Int
    public var level2Minutes: Int?
    public var level3Minutes: Int?
    public var notes: String?
    public var position: Int?
    public var archivedAt: String?
    public init(id: Int64, title: String, goalId: Int64? = nil, kind: String = "repeating", weekdays: [Int]? = nil,
                minMinutes: Int = 0, maxMinutes: Int = 0, defaultMinutes: Int = 0, level2Minutes: Int? = nil,
                level3Minutes: Int? = nil, notes: String? = nil, position: Int? = nil, archivedAt: String? = nil) {
        self.id = id
        self.title = title
        self.goalId = goalId
        self.kind = kind
        self.weekdays = weekdays
        self.minMinutes = minMinutes
        self.maxMinutes = maxMinutes
        self.defaultMinutes = defaultMinutes
        self.level2Minutes = level2Minutes
        self.level3Minutes = level3Minutes
        self.notes = notes
        self.position = position
        self.archivedAt = archivedAt
    }
    enum CodingKeys: String, CodingKey {
        case id, title, kind, weekdays, notes, position
        case goalId = "goal_id", minMinutes = "min_minutes", maxMinutes = "max_minutes", defaultMinutes = "default_minutes"
        case level2Minutes = "level2_minutes", level3Minutes = "level3_minutes", archivedAt = "archived_at"
    }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        id = try keyed.decode(Int64.self, forKey: .id)
        title = (try? keyed.decode(String.self, forKey: .title)) ?? ""
        goalId = try? keyed.decode(Int64.self, forKey: .goalId)
        kind = (try? keyed.decode(String.self, forKey: .kind)) ?? "repeating"
        weekdays = try? keyed.decode([Int].self, forKey: .weekdays)
        minMinutes = (try? keyed.decode(Int.self, forKey: .minMinutes)) ?? 0
        maxMinutes = (try? keyed.decode(Int.self, forKey: .maxMinutes)) ?? 0
        defaultMinutes = (try? keyed.decode(Int.self, forKey: .defaultMinutes)) ?? 0
        level2Minutes = try? keyed.decode(Int.self, forKey: .level2Minutes)
        level3Minutes = try? keyed.decode(Int.self, forKey: .level3Minutes)
        notes = try? keyed.decode(String.self, forKey: .notes)
        position = try? keyed.decode(Int.self, forKey: .position)
        archivedAt = try? keyed.decode(String.self, forKey: .archivedAt)
    }
    public var archived: Bool { archivedAt != nil }
}

/// A habit as GET /v1/habits lists it.
public struct Habit: Codable, Equatable, Identifiable, Hashable {
    public var id: Int64
    public var name: String
    public var position: Int?
    /// Go weekdays, 0 for Sunday; empty or missing means every day.
    public var weekdays: [Int]?
    public var archived: Bool?
    public var archivedAt: String?
    public var goalId: Int64?
    public var taskId: Int64?
    public var group: String?
    public init(id: Int64, name: String, position: Int? = nil, weekdays: [Int]? = nil, goalId: Int64? = nil, taskId: Int64? = nil, group: String? = nil) {
        self.id = id
        self.name = name
        self.position = position
        self.weekdays = weekdays
        self.goalId = goalId
        self.taskId = taskId
        self.group = group
    }
    enum CodingKeys: String, CodingKey {
        case id, name, position, weekdays, archived, group
        case archivedAt = "archived_at", goalId = "goal_id", taskId = "task_id"
    }
    public var isArchived: Bool { archived == true || archivedAt != nil }
    public func applies(on weekday: Int) -> Bool { (weekdays ?? []).isEmpty || weekdays!.contains(weekday) }
}

public struct HeatmapHabit: Codable, Equatable, Identifiable {
    public var id: Int64
    public var name: String
    public var createdDay: String?
    public var archivedDay: String?
    /// "done", "missed", "unscheduled" or "none" per day.
    public var days: [String: String]?
    public var currentRun: Int
    public var longestRun: Int
    public init(id: Int64, name: String, createdDay: String? = nil, days: [String: String]? = nil, currentRun: Int = 0, longestRun: Int = 0) {
        self.id = id
        self.name = name
        self.createdDay = createdDay
        self.days = days
        self.currentRun = currentRun
        self.longestRun = longestRun
    }
    enum CodingKeys: String, CodingKey {
        case id, name, days
        case createdDay = "created_day", archivedDay = "archived_day", currentRun = "current_run", longestRun = "longest_run"
    }
}

public struct Heatmap: Codable, Equatable {
    public var habits: [HeatmapHabit]
    /// The share of the day's habits done, 0 to 1.
    public var combined: [String: Double?]
    public init(habits: [HeatmapHabit] = [], combined: [String: Double?] = [:]) {
        self.habits = habits
        self.combined = combined
    }
    enum CodingKeys: String, CodingKey { case habits, combined }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        habits = (try? keyed.decode([HeatmapHabit].self, forKey: .habits)) ?? []
        combined = (try? keyed.decode([String: Double?].self, forKey: .combined)) ?? [:]
    }
}

/// GET /v1/earn/day/{day}: the day's state and its review.
public struct DayReview: Codable, Equatable {
    public struct Item: Codable, Equatable, Identifiable {
        public var id: Int64
        public var kind: String
        public var task: String?
        public var minutes: Double?
        public var answer: String?
        public var startedAt: Date?
        public var endedAt: Date?
        public var urgentAt: Date?
        public var insight: Insight?
        public init(id: Int64, kind: String, task: String? = nil, minutes: Double? = nil, answer: String? = nil, startedAt: Date? = nil) {
            self.id = id
            self.kind = kind
            self.task = task
            self.minutes = minutes
            self.answer = answer
            self.startedAt = startedAt
        }
        enum CodingKeys: String, CodingKey {
            case id, kind, task, minutes, answer, insight
            case startedAt = "started_at", endedAt = "ended_at", urgentAt = "urgent_at"
        }
    }
    public struct HabitDay: Codable, Equatable, Identifiable {
        public var id: Int64
        public var name: String
        public var done: Bool
        public var group: String?
        public init(id: Int64, name: String, done: Bool, group: String? = nil) {
            self.id = id
            self.name = name
            self.done = done
            self.group = group
        }
    }
    public struct Insight: Codable, Equatable {
        public var text: String
        public var author: String?
        public init(text: String, author: String? = nil) {
            self.text = text
            self.author = author
        }
    }
    public var state: EarnState?
    public var sessions: [Item]
    public var habits: [HabitDay]
    public var urgentBreaks: Int
    public var answers: [String: Int]
    public var insight: Insight?
    public init(state: EarnState? = nil, sessions: [Item] = [], habits: [HabitDay] = [], urgentBreaks: Int = 0, answers: [String: Int] = [:], insight: Insight? = nil) {
        self.state = state
        self.sessions = sessions
        self.habits = habits
        self.urgentBreaks = urgentBreaks
        self.answers = answers
        self.insight = insight
    }
    enum CodingKeys: String, CodingKey {
        case state, sessions, habits, answers, insight
        case urgentBreaks = "urgent_breaks"
    }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        state = try? keyed.decode(EarnState.self, forKey: .state)
        sessions = (try? keyed.decode([Item].self, forKey: .sessions)) ?? []
        habits = (try? keyed.decode([HabitDay].self, forKey: .habits)) ?? []
        urgentBreaks = (try? keyed.decode(Int.self, forKey: .urgentBreaks)) ?? 0
        answers = (try? keyed.decode([String: Int].self, forKey: .answers)) ?? [:]
        insight = try? keyed.decode(Insight.self, forKey: .insight)
    }
}

/// Time on one app or site.
public struct Usage: Codable, Equatable, Hashable {
    public var name: String
    public var appName: String?
    public var label: String?
    public var minutes: Double
    public var device: String?
    public init(name: String, label: String? = nil, minutes: Double, device: String? = nil) {
        self.name = name
        self.label = label
        self.minutes = minutes
        self.device = device
    }
    enum CodingKeys: String, CodingKey {
        case name, label, minutes, device
        case appName = "app_name"
    }
    public var shownName: String { appName.flatMap { $0.isEmpty ? nil : $0 } ?? name }
}

/// GET /v1/activity/summary?date=: where one local day went, per device.
public struct ActivitySummary: Codable, Equatable {
    public struct Device: Codable, Equatable {
        public var device: String
        public var activeMinutes: Double
        public var apps: [Usage]?
        public var sites: [Usage]?
        public init(device: String, activeMinutes: Double, apps: [Usage]? = nil, sites: [Usage]? = nil) {
            self.device = device
            self.activeMinutes = activeMinutes
            self.apps = apps
            self.sites = sites
        }
        enum CodingKeys: String, CodingKey {
            case device, apps, sites
            case activeMinutes = "active_minutes"
        }
    }
    public var devices: [Device]
    public init(devices: [Device] = []) { self.devices = devices }
    enum CodingKeys: String, CodingKey { case devices }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        devices = (try? keyed.decode([Device].self, forKey: .devices)) ?? []
    }
}

/// One row of GET /v1/activity/days: a day in a few numbers.
public struct ActivityDayRow: Codable, Equatable, Identifiable {
    public var date: String
    public var minutes: Double?
    public var distractionMinutes: Double
    public var agentMinutes: Double?
    public var apps: [Usage]?
    public var sites: [Usage]?
    /// The day as cells, ten minutes a letter.
    public var cells: String?
    public var devices: [DeviceMinutes]?
    public var id: String { date }
    public struct DeviceMinutes: Codable, Equatable {
        public var device: String
        public var activeMinutes: Double
        public init(device: String, activeMinutes: Double) {
            self.device = device
            self.activeMinutes = activeMinutes
        }
        enum CodingKeys: String, CodingKey {
            case device
            case activeMinutes = "active_minutes"
        }
    }
    public init(date: String, distractionMinutes: Double, devices: [DeviceMinutes]? = nil, agentMinutes: Double? = nil, apps: [Usage]? = nil, sites: [Usage]? = nil) {
        self.date = date
        self.distractionMinutes = distractionMinutes
        self.devices = devices
        self.agentMinutes = agentMinutes
        self.apps = apps
        self.sites = sites
    }
    enum CodingKeys: String, CodingKey {
        case date, minutes, apps, sites, cells, devices
        case distractionMinutes = "distraction_minutes", agentMinutes = "agent_minutes"
    }
    public var screenMinutes: Double { (devices ?? []).map(\.activeMinutes).reduce(0, +) }
}

public struct ActivityDays: Codable, Equatable {
    public var days: [ActivityDayRow]
    public init(days: [ActivityDayRow] = []) { self.days = days }
    enum CodingKeys: String, CodingKey { case days }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        days = (try? keyed.decode([ActivityDayRow].self, forKey: .days)) ?? []
    }
}

/// GET /v1/device/day?date=: the day's activity in chunks, for the timeline.
public struct DeviceDay: Codable, Equatable {
    public struct Chunk: Codable, Equatable {
        public var device: String
        public var start: Date
        public var end: Date
        /// "distraction", "task" or "other".
        public var kind: String
        public var activeMinutes: Double?
        public var task: String?
        public var items: [Usage]?
        public init(device: String, start: Date, end: Date, kind: String, activeMinutes: Double? = nil, task: String? = nil, items: [Usage]? = nil) {
            self.device = device
            self.start = start
            self.end = end
            self.kind = kind
            self.activeMinutes = activeMinutes
            self.task = task
            self.items = items
        }
        enum CodingKeys: String, CodingKey {
            case device, start, end, kind, task, items
            case activeMinutes = "active_minutes"
        }
    }
    public struct Body: Codable, Equatable {
        public var chunks: [Chunk]
        public init(chunks: [Chunk] = []) { self.chunks = chunks }
        enum CodingKeys: String, CodingKey { case chunks }
        public init(from decoder: Decoder) throws {
            let keyed = try decoder.container(keyedBy: CodingKeys.self)
            chunks = (try? keyed.decode([Chunk].self, forKey: .chunks)) ?? []
        }
    }
    public var date: String?
    public var day: Body
    public var wokeAt: Date?
    public init(date: String? = nil, day: Body = Body(), wokeAt: Date? = nil) {
        self.date = date
        self.day = day
        self.wokeAt = wokeAt
    }
    enum CodingKeys: String, CodingKey {
        case date, day
        case wokeAt = "woke_at"
    }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        date = try? keyed.decode(String.self, forKey: .date)
        day = (try? keyed.decode(Body.self, forKey: .day)) ?? Body()
        wokeAt = try? keyed.decode(Date.self, forKey: .wokeAt)
    }
}

/// An item that can be required or unlock minutes: a habit, a habit group
/// or a task.
public struct EarnItem: Codable, Equatable, Hashable {
    public var kind: String
    public var id: String
    public init(kind: String, id: String) {
        self.kind = kind
        self.id = id
    }
}

public struct EarnRule: Codable, Equatable, Hashable {
    public var item: EarnItem
    public var minutes: Int
    public var grayscale: Bool?
    public var until: String?
    public init(item: EarnItem, minutes: Int, grayscale: Bool? = nil, until: String? = nil) {
        self.item = item
        self.minutes = minutes
        self.grayscale = grayscale
        self.until = until
    }
}

/// The earn part of the policy, as Settings → Distractions edits it. The
/// numbers are 0 for "the default".
public struct EarnConfig: Codable, Equatable {
    public var enabled: Bool
    public var workMinutes: Int
    public var breakMinutes: Int
    public var longBreakMinutes: Int
    public var longBreakEvery: Int
    public var freeMinutes: Int
    public var freeBreakMinutes: Int
    public var windDownMinutes: Int
    public var windowMinutes: Int
    public var required: [EarnItem]
    public var rules: [EarnRule]
    public var recovery: [String]
    public var recoveryMinutes: Int

    public init(enabled: Bool = false, workMinutes: Int = 0, breakMinutes: Int = 0, longBreakMinutes: Int = 0, longBreakEvery: Int = 0,
                freeMinutes: Int = 0, freeBreakMinutes: Int = 0, windDownMinutes: Int = 0, windowMinutes: Int = 0,
                required: [EarnItem] = [], rules: [EarnRule] = [], recovery: [String] = [], recoveryMinutes: Int = 0) {
        self.enabled = enabled
        self.workMinutes = workMinutes
        self.breakMinutes = breakMinutes
        self.longBreakMinutes = longBreakMinutes
        self.longBreakEvery = longBreakEvery
        self.freeMinutes = freeMinutes
        self.freeBreakMinutes = freeBreakMinutes
        self.windDownMinutes = windDownMinutes
        self.windowMinutes = windowMinutes
        self.required = required
        self.rules = rules
        self.recovery = recovery
        self.recoveryMinutes = recoveryMinutes
    }

    enum CodingKeys: String, CodingKey {
        case enabled, required, rules, recovery
        case workMinutes = "work_minutes", breakMinutes = "break_minutes", longBreakMinutes = "long_break_minutes"
        case longBreakEvery = "long_break_every", freeMinutes = "free_minutes", freeBreakMinutes = "free_break_minutes"
        case windDownMinutes = "wind_down_minutes", windowMinutes = "window_minutes", recoveryMinutes = "recovery_minutes"
    }

    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        func number(_ key: CodingKeys) -> Int { (try? keyed.decode(Int.self, forKey: key)) ?? 0 }
        enabled = (try? keyed.decode(Bool.self, forKey: .enabled)) ?? false
        workMinutes = number(.workMinutes)
        breakMinutes = number(.breakMinutes)
        longBreakMinutes = number(.longBreakMinutes)
        longBreakEvery = number(.longBreakEvery)
        freeMinutes = number(.freeMinutes)
        freeBreakMinutes = number(.freeBreakMinutes)
        windDownMinutes = number(.windDownMinutes)
        windowMinutes = number(.windowMinutes)
        required = (try? keyed.decode([EarnItem].self, forKey: .required)) ?? []
        rules = (try? keyed.decode([EarnRule].self, forKey: .rules)) ?? []
        recovery = (try? keyed.decode([String].self, forKey: .recovery)) ?? []
        recoveryMinutes = number(.recoveryMinutes)
    }

    /// The calm things offered for a dead day; only added when tapped.
    public static let calmSuggestions = ["Go outside", "Stretch", "Shower", "Eat", "Music", "Rest"]
}

/// The policy as GET /v1/policy/config answers it. The config is kept whole,
/// so a save changes only the parts edited here.
public struct PolicyVersion: Codable, Equatable {
    public var id: Int64?
    public var config: [String: JSONValue]
    public init(id: Int64? = nil, config: [String: JSONValue] = [:]) {
        self.id = id
        self.config = config
    }

    public var earn: EarnConfig? {
        get {
            guard let value = config["earn"], let data = try? JSON.encoder.encode(value) else { return nil }
            return try? JSON.decoder.decode(EarnConfig.self, from: data)
        }
        set {
            guard let newValue, let data = try? JSON.encoder.encode(newValue),
                  let value = try? JSON.decoder.decode(JSONValue.self, from: data) else { return }
            config["earn"] = value
        }
    }

    /// When a looser earn change starts, if one waits.
    public var earnNextFrom: Date? { config["earn_next_from"]?.string.flatMap(JSON.parseDate) }

    public var distractionTimes: [TimeWindow] {
        get {
            guard case .array(let items)? = config["distraction_times"] else { return [] }
            return items.compactMap { item in
                guard let start = item["start"]?.string, let end = item["end"]?.string else { return nil }
                return TimeWindow(start: start, end: end)
            }
        }
        set {
            config["distraction_times"] = .array(newValue.map { .object(["start": .string($0.start), "end": .string($0.end)]) })
        }
    }

    /// The distraction groups' names, for "what counts as a distraction".
    public var distractionGroups: [String] {
        guard case .array(let items)? = config["distractions"] else { return [] }
        return items.compactMap { $0["label"]?.string ?? $0["id"]?.string }
    }
}

public struct TimeWindow: Codable, Equatable, Hashable {
    public var start: String
    public var end: String
    public init(start: String, end: String) {
        self.start = start
        self.end = end
    }
}

/// GET /v1/lock: the bedtime part.
public struct LockReply: Codable, Equatable {
    public struct Bedtime: Codable, Equatable {
        public var enabled: Bool
        public var start: String?
        public var end: String?
        public var windDownMinutes: Int?
        public init(enabled: Bool, start: String? = nil, end: String? = nil, windDownMinutes: Int? = nil) {
            self.enabled = enabled
            self.start = start
            self.end = end
            self.windDownMinutes = windDownMinutes
        }
        enum CodingKeys: String, CodingKey {
            case enabled, start, end
            case windDownMinutes = "wind_down_minutes"
        }
    }
    /// Social media posts a day, X and Reddit together; 0 is no limit.
    public struct PostLimit: Codable, Equatable {
        public var perDay: Int
        /// Only single posts and videos of X, Reddit and YouTube open; missing from an older server.
        public var singlePages: Bool?
        public init(perDay: Int, singlePages: Bool? = nil) {
            self.perDay = perDay
            self.singlePages = singlePages
        }
        enum CodingKeys: String, CodingKey {
            case perDay = "per_day"
            case singlePages = "single_pages"
        }
    }
    public var bedtime: Bedtime
    public var bedtimeNextFrom: String?
    /// Missing from a server that does not know the limit yet.
    public var postLimit: PostLimit?
    public var postLimitNextFrom: String?
    public init(bedtime: Bedtime, bedtimeNextFrom: String? = nil, postLimit: PostLimit? = nil, postLimitNextFrom: String? = nil) {
        self.bedtime = bedtime
        self.bedtimeNextFrom = bedtimeNextFrom
        self.postLimit = postLimit
        self.postLimitNextFrom = postLimitNextFrom
    }
    enum CodingKeys: String, CodingKey {
        case bedtime
        case bedtimeNextFrom = "bedtime_next_from"
        case postLimit = "post_limit"
        case postLimitNextFrom = "post_limit_next_from"
    }
}

public struct ActivityLabel: Codable, Equatable, Identifiable, Hashable {
    public var id: Int64
    public var kind: String
    public var match: String
    public var label: String
    public init(id: Int64, kind: String, match: String, label: String) {
        self.id = id
        self.kind = kind
        self.match = match
        self.label = label
    }
}

public struct LabelProposal: Codable, Equatable, Identifiable, Hashable {
    public struct Change: Codable, Equatable, Hashable {
        public var action: String
        public var kind: String
        public var match: String
        public var label: String?
    }
    public var id: Int64
    public var changes: [Change]
    public var reason: String
    public var contentHash: String
    public var status: String
    enum CodingKeys: String, CodingKey {
        case id, changes, reason, status
        case contentHash = "content_hash"
    }
}

public struct LabelsReply: Codable, Equatable {
    public var labels: [ActivityLabel]
    public var proposals: [LabelProposal]
    public init(labels: [ActivityLabel] = [], proposals: [LabelProposal] = []) {
        self.labels = labels
        self.proposals = proposals
    }
    enum CodingKeys: String, CodingKey { case labels, proposals }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        labels = (try? keyed.decode([ActivityLabel].self, forKey: .labels)) ?? []
        proposals = (try? keyed.decode([LabelProposal].self, forKey: .proposals)) ?? []
    }
}

public struct PairedDevice: Codable, Equatable, Identifiable, Hashable {
    public var deviceId: String
    public var deviceName: String
    public var revokedAt: String?
    public var id: String { deviceId }
    public init(deviceId: String, deviceName: String) {
        self.deviceId = deviceId
        self.deviceName = deviceName
    }
    enum CodingKeys: String, CodingKey {
        case deviceId = "device_id", deviceName = "device_name", revokedAt = "revoked_at"
    }
}

/// The collector's GET /api/telemetry/extensions: the browsers whose
/// extension checked in, and where the unpacked extension is kept.
public struct ExtensionsReply: Codable, Equatable {
    public struct Browser: Codable, Equatable, Hashable {
        public var id: String
        public var name: String
        public var seenAt: Date
        public init(id: String, name: String, seenAt: Date) {
            self.id = id
            self.name = name
            self.seenAt = seenAt
        }
        enum CodingKeys: String, CodingKey {
            case id, name
            case seenAt = "seen_at"
        }
    }
    public var folder: String?
    public var xpi: String?
    public var browsers: [Browser]
    public init(folder: String? = nil, xpi: String? = nil, browsers: [Browser] = []) {
        self.folder = folder
        self.xpi = xpi
        self.browsers = browsers
    }
    enum CodingKeys: String, CodingKey { case folder, xpi, browsers }
    public init(from decoder: Decoder) throws {
        let keyed = try decoder.container(keyedBy: CodingKeys.self)
        folder = try? keyed.decode(String.self, forKey: .folder)
        xpi = try? keyed.decode(String.self, forKey: .xpi)
        browsers = (try? keyed.decode([Browser].self, forKey: .browsers)) ?? []
    }

    /// The extension runs in this browser: it checked in within ten
    /// minutes (it checks in every few seconds while the browser is open).
    public func running(_ bundle: String, at now: Date) -> Bool {
        browsers.contains { $0.id == bundle && now.timeIntervalSince($0.seenAt) < 10 * 60 }
    }

    /// Any browser of these ran it in the last ten minutes.
    public func runningAny(_ bundles: [String], at now: Date) -> Bool { bundles.contains { running($0, at: now) } }
}
