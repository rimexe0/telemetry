import Foundation

/// Made-up goals, tasks, habits, activity and settings for the main window
/// in demo mode and --render. Example data, never the owner's.
public enum DemoCatalog {
    public static let goals = [
        Goal(id: 1, title: "Learn Japanese", serves: [3], position: 0),
        Goal(id: 2, title: "Job abroad", serves: [3], position: 1),
        Goal(id: 3, title: "Move abroad", serves: [], position: 2),
    ]

    public static let tasks = [
        WorkTask(id: 3, title: "Japanese", goalId: 1, kind: "repeating", weekdays: [], minMinutes: 10, maxMinutes: 120, defaultMinutes: 90, position: 0),
        WorkTask(id: 5, title: "Portfolio site", goalId: 2, kind: "progressing", weekdays: [1, 2, 3, 4, 5], minMinutes: 10, maxMinutes: 120, defaultMinutes: 60, position: 1),
        WorkTask(id: 7, title: "Anki reviews", goalId: 1, kind: "repeating", weekdays: [], minMinutes: 5, maxMinutes: 40, defaultMinutes: 25, position: 2),
        WorkTask(id: 9, title: "Tax forms", kind: "one_off", minMinutes: 15, maxMinutes: 90, defaultMinutes: 45, position: 3),
    ]

    public static let habits = [
        Habit(id: 1, name: "Brush teeth", position: 0, group: "Morning routine"),
        Habit(id: 2, name: "Make the bed", position: 1, group: "Morning routine"),
        Habit(id: 3, name: "Anki", position: 2, weekdays: [], goalId: 1, taskId: 7),
        Habit(id: 4, name: "Walk outside", position: 3, weekdays: [1, 3, 5]),
    ]

    /// Today's ticks: the morning routine done, the rest not yet.
    public static func habitDays() -> [DayReview.HabitDay] {
        [DayReview.HabitDay(id: 1, name: "Brush teeth", done: true, group: "Morning routine"),
         DayReview.HabitDay(id: 2, name: "Make the bed", done: true, group: "Morning routine"),
         DayReview.HabitDay(id: 3, name: "Anki", done: false),
         DayReview.HabitDay(id: 4, name: "Walk outside", done: false)]
    }

    /// A year of made-up ticks, the same every time.
    public static func heatmap(today: String, days: Int = 371) -> Heatmap {
        var combined: [String: Double?] = [:]
        let habits = habits.enumerated().map { index, habit -> HeatmapHabit in
            var marks: [String: String] = [:]
            var run = 0, longest = 0
            for offset in stride(from: days - 1, through: 0, by: -1) {
                let day = Days.shift(today, by: -offset)
                let seed = (offset * 7 + index * 13 + offset / 9) % 10
                let scheduled = habit.applies(on: Days.weekday(day))
                let status = !scheduled ? "unscheduled" : (offset == 0 && index > 1 ? "none" : (seed < 3 + index ? "missed" : "done"))
                marks[day] = status
                if status == "done" { run += 1; longest = max(longest, run) } else if status == "missed" { run = 0 }
            }
            return HeatmapHabit(id: habit.id, name: habit.name, createdDay: Days.shift(today, by: -(days - 1)), days: marks,
                                currentRun: run, longestRun: longest)
        }
        for offset in 0..<days {
            let day = Days.shift(today, by: -offset)
            let shown = habits.compactMap { $0.days?[day] }.filter { $0 == "done" || $0 == "missed" }
            combined[day] = shown.isEmpty ? nil : Double(shown.filter { $0 == "done" }.count) / Double(shown.count)
        }
        return Heatmap(habits: habits, combined: combined)
    }

    public static func review(today: String) -> DayReview {
        var review = DayReview(sessions: [
            DayReview.Item(id: 40, kind: "work", task: "Japanese", minutes: 25, answer: "yes"),
            DayReview.Item(id: 41, kind: "work", task: "Japanese", minutes: 25, answer: "partly"),
            DayReview.Item(id: 42, kind: "window", minutes: 8),
        ], habits: habitDays(), urgentBreaks: 0, answers: ["yes": 1, "partly": 1])
        review.insight = DayReview.Insight(text: "Most of today's work was in the morning; the afternoon session drifted to YouTube for 6 minutes.", author: "agent")
        return review
    }

    public static func summary() -> ActivitySummary {
        ActivitySummary(devices: [
            .init(device: "mac", activeMinutes: 312, apps: [Usage(name: "T3 Code", minutes: 128), Usage(name: "Helium", minutes: 96),
                                                           Usage(name: "Anki", minutes: 31), Usage(name: "Finder", minutes: 9)],
                  sites: [Usage(name: "github.com", minutes: 41), Usage(name: "ankiweb.net", minutes: 22),
                          Usage(name: "youtube.com", label: "distraction", minutes: 14)]),
            .init(device: "phone", activeMinutes: 96, apps: [Usage(name: "WhatsApp", minutes: 22), Usage(name: "Instagram", label: "distraction", minutes: 18)]),
        ])
    }

    public static func week(today: String) -> ActivityDays {
        ActivityDays(days: (0..<7).reversed().map { back in
            let day = Days.shift(today, by: -back)
            let screen = Double(180 + (back * 47) % 200)
            return ActivityDayRow(date: day, distractionMinutes: Double(10 + (back * 23) % 70),
                                  devices: [.init(device: "mac", activeMinutes: screen), .init(device: "phone", activeMinutes: screen / 3)],
                                  agentMinutes: Double(60 + (back * 31) % 120))
        })
    }

    public static func deviceDay(today: String, now: Date) -> DeviceDay {
        let calendar = Calendar.current
        let morning = calendar.date(bySettingHour: 8, minute: 30, second: 0, of: now) ?? now
        let spans: [(Double, Double, String, String, String?)] = [
            (0, 50, "mac", "task", "Japanese"), (50, 70, "phone", "other", nil), (70, 130, "mac", "task", "Japanese"),
            (130, 150, "mac", "distraction", nil), (150, 210, "mac", "other", nil), (240, 300, "mac", "task", "Portfolio site"),
            (300, 330, "phone", "distraction", nil),
        ]
        let chunks = spans.map { start, end, device, kind, task in
            DeviceDay.Chunk(device: device, start: morning.addingTimeInterval(start * 60), end: morning.addingTimeInterval(end * 60),
                            kind: kind, activeMinutes: end - start, task: task,
                            items: [Usage(name: kind == "distraction" ? "youtube.com" : (task == nil ? "Mail" : "Anki"), minutes: end - start)])
        }
        return DeviceDay(date: today, day: .init(chunks: chunks), wokeAt: morning.addingTimeInterval(-40 * 60))
    }

    public static var policy: PolicyVersion {
        var version = PolicyVersion(id: 9, config: [
            "distractions": .array([.object(["id": .string("video"), "label": .string("Video")]), .object(["id": .string("social"), "label": .string("Social")])]),
        ])
        version.earn = EarnConfig(enabled: true, required: [EarnItem(kind: "group", id: "Morning routine")],
                                  rules: [EarnRule(item: EarnItem(kind: "habit", id: "3"), minutes: 6, grayscale: true)],
                                  recovery: ["Go outside", "Stretch"])
        version.distractionTimes = [TimeWindow(start: "19:00", end: "22:30")]
        return version
    }

    public static let lock = LockReply(bedtime: .init(enabled: true, start: "23:30", end: "07:30", windDownMinutes: 30))

    public static let labels = LabelsReply(labels: [
        ActivityLabel(id: 1, kind: "site", match: "youtube.com", label: "distraction"),
        ActivityLabel(id: 2, kind: "site", match: "reddit.com", label: "distraction"),
        ActivityLabel(id: 3, kind: "app", match: "com.instagram.android", label: "distraction"),
    ])

    public static let devices = [PairedDevice(deviceId: "mac-1", deviceName: "MacBook"), PairedDevice(deviceId: "phone-1", deviceName: "Phone")]

    public static func extensions(now: Date) -> ExtensionsReply {
        ExtensionsReply(folder: NSHomeDirectory() + "/Library/Application Support/Telemetry/extension", xpi: "/api/telemetry/extension.xpi",
                        browsers: [.init(id: "net.imput.helium", name: "Helium", seenAt: now.addingTimeInterval(-20))])
    }
}
