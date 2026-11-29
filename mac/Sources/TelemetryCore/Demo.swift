import Foundation

/// Made-up answers for looking at the UI (`--demo <scenario>`) while the
/// server's earn endpoints are not live. Example data, never the owner's.
public enum Demo {
    public static let scenarios = ["work", "winddown", "break", "plan", "idle", "free", "dead", "gate", "offline"]

    /// A made-up pomodoro: mostly the task, a stretch elsewhere, one
    /// distraction, one stretch with nothing recorded.
    public static let sampleDrops = ["task", "task", "other", "task", "distraction", "task", "none", "task"]

    public static func answer(_ scenario: String, now: Date) -> DeviceNow {
        let minute: TimeInterval = 60
        var earn = EarnState()
        earn.enabled = true
        earn.day = Rules.dayString(now)
        earn.dead = false
        earn.confirmed = true
        earn.settings = EarnSettings(workMinutes: 25, breakMinutes: 5, windDownMinutes: 2, windowMinutes: 12)
        earn.tasks = [
            EarnTask(id: 3, title: "Japanese", goal: "Learn Japanese", target: 90, worked: 40, level: 2, levels: [12, 45, 90],
                     nextLevelIn: 50, done: false, started: true),
            EarnTask(id: 5, title: "Portfolio site", goal: "Job abroad", target: 60, worked: 0, level: 0, levels: [12, 30, 60],
                     nextLevelIn: 12, done: false, started: false),
            EarnTask(id: 7, title: "Anki reviews", goal: "Learn Japanese", target: 25, worked: 25, level: 3, levels: [12, 13, 25],
                     nextLevelIn: 0, done: true, started: true),
        ]
        earn.gate = Gate(met: true, needs: [])
        earn.bank = Bank(minutes: 8, grayscaleMinutes: 0)
        earn.free = false
        earn.recovery = []
        var decision = Decision(mode: "closed", reason: "Distractions open when earned.", focus: true)
        var to = now.addingTimeInterval(60 * minute)
        switch scenario {
        case "work", "winddown":
            let started = scenario == "work" ? now.addingTimeInterval(-7 * minute) : now.addingTimeInterval(-23.5 * minute)
            let workEnd = started.addingTimeInterval(25 * minute)
            var session = Session(id: 41, kind: "work", taskId: 3, phase: scenario == "work" ? "work" : "wind_down", startedAt: started,
                                  workEnd: workEnd, breakEnd: workEnd.addingTimeInterval(5 * minute), half: false, number: 3, longBreak: false)
            session.phaseEnd = workEnd
            if scenario == "winddown" { session.drops = sampleDrops }
            earn.session = session
            decision = Decision(mode: "work", reason: "Working on Japanese.", focus: true)
            to = workEnd
            if scenario == "winddown" {
                let seen: [JSONValue] = [("site", "ankiweb.net", 12.0), ("app", "Anki", 7.0), ("site", "youtube.com", 3.0)].map { kind, name, minutes in
                    .object(["kind": .string(kind), "name": .string(name), "minutes": .number(minutes), "known": .bool(name != "youtube.com")])
                }
                earn.question = Question(sessionId: 41, task: "Japanese",
                                         insights: ["seen": .array(seen), "on_task_share": .number(0.83), "distraction_minutes": .number(1),
                                                    "rabbit_hole": .object(["kind": .string("site"), "name": .string("youtube.com"), "minutes": .number(3)])])
            }
        case "break":
            // Just begun, so the demo shows the screens going black and
            // the first drops landing.
            let workEnd = now.addingTimeInterval(-2)
            var session = Session(id: 41, kind: "work", taskId: 3, phase: "break", startedAt: workEnd.addingTimeInterval(-25 * minute),
                                  workEnd: workEnd, breakEnd: workEnd.addingTimeInterval(5 * minute), number: 3)
            session.phaseEnd = session.breakEnd
            session.drops = sampleDrops
            earn.session = session
            decision = Decision(mode: "break", reason: "Break.", focus: true, rest: true, blockAll: true)
            to = session.breakEnd!
        case "plan":
            earn.confirmed = false
            earn.bank = Bank(minutes: 0)
            earn.gate = Gate(met: false, needs: [Need(title: "Morning routine")])
            earn.tasks = earn.tasks?.map { task in
                var fresh = task
                fresh.worked = 0
                fresh.level = 0
                fresh.done = false
                fresh.started = false
                fresh.nextLevelIn = 12
                return fresh
            }
            decision = Decision(mode: "closed", reason: "Plan the day first.")
        case "free":
            earn.tasks = earn.tasks?.map { task in
                var done = task
                done.level = 3
                done.done = true
                done.worked = task.target
                return done
            }
            earn.free = true
            decision = Decision(mode: "leisure", reason: "Everything is done: free until bedtime.")
        case "dead":
            earn.dead = true
            earn.bank = Bank(minutes: 6, grayscaleMinutes: 6)
            earn.gate = Gate(met: true)
            earn.tasks = [EarnTask(id: 3, title: "Japanese", goal: "Learn Japanese", target: 10, worked: 0, level: 0, levels: [5, 7, 10], nextLevelIn: 5)]
            earn.recovery = [Recovery(item: "Go outside", done: true), Recovery(item: "Stretch", done: false),
                             Recovery(item: "Shower", done: false), Recovery(item: "Eat something", done: false), Recovery(item: "Music", done: false)]
            decision = Decision(mode: "recovery", reason: "Recovery day.", grayscale: true)
        case "gate":
            earn.gate = Gate(met: false, needs: [Need(title: "Morning routine"), Need(title: "Anki reviews")])
            earn.bank = Bank(minutes: 12)
        default:
            break
        }
        let timeline = [Segment(from: now.addingTimeInterval(-60 * minute), to: to, decision: decision),
                        Segment(from: to, to: to.addingTimeInterval(120 * minute), decision: Decision(mode: "closed", reason: "Distractions open when earned."))]
        return DeviceNow(timeline: timeline, earn: earn, fingerprint: "demo-\(scenario)")
    }
}
