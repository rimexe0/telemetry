import Foundation

/// Where the day is right now, as the app shows it. Worked out from the
/// cached answer and the clock, so it keeps moving offline.
public enum Phase: Equatable {
    /// No session, no break.
    case idle
    /// A work session on a task, before its wind-down.
    case work
    /// The last minutes of a work session: the question and the insights.
    case windDown
    /// Distractions open: a window from the bank or a free stretch.
    case open
    /// A break. Nothing else may show.
    case rest
}

public struct Moment: Equatable {
    public var phase: Phase
    public var decision: Decision?
    public var session: Session?
    /// When the phase ends, when known.
    public var phaseEnd: Date?
    /// When the phase began, when known, for the quiet progress ring.
    public var phaseStart: Date?

    public init(phase: Phase, decision: Decision? = nil, session: Session? = nil, phaseEnd: Date? = nil, phaseStart: Date? = nil) {
        self.phase = phase
        self.decision = decision
        self.session = session
        self.phaseEnd = phaseEnd
        self.phaseStart = phaseStart
    }

    /// Whole minutes left in the phase, rounded up; nil without an end.
    public func minutesLeft(at now: Date) -> Int? {
        guard let end = phaseEnd else { return nil }
        return max(0, Int((end.timeIntervalSince(now) / 60).rounded(.up)))
    }

    /// How far through the phase, 0...1; nil without both ends.
    public func progress(at now: Date) -> Double? {
        guard let start = phaseStart, let end = phaseEnd, end > start else { return nil }
        return min(1, max(0, now.timeIntervalSince(start) / end.timeIntervalSince(start)))
    }
}

public enum Rules {
    /// A clock slightly behind the server's still uses the first segment.
    public static let clockTolerance: TimeInterval = 10 * 60

    public static func decision(in timeline: [Segment]?, at now: Date) -> Decision? {
        guard let timeline, !timeline.isEmpty else { return nil }
        for segment in timeline where segment.from <= now && now < segment.to {
            return segment.decision
        }
        if let first = timeline.first, now < first.from, first.from.timeIntervalSince(now) <= clockTolerance {
            return first.decision
        }
        return nil
    }

    /// The moment at now: the session's own times decide its phase, and a
    /// break in the decision is a break even without a session in hand.
    public static func moment(_ answer: DeviceNow?, at now: Date) -> Moment {
        let decision = decision(in: answer?.timeline, at: now)
        let settings = answer?.earn?.settings ?? EarnSettings()
        var moment = Moment(phase: .idle, decision: decision, session: nil, phaseEnd: nil, phaseStart: nil)
        if let session = answer?.earn?.session, let start = session.startedAt {
            let workEnd = session.workEnd ?? session.phaseEnd
            // Urgent ended the break early.
            let breakEnd = [session.breakEnd, session.urgentAt].compactMap { $0 }.min()
            moment.session = session
            if let workEnd, now < workEnd {
                if session.kind == "work" {
                    let windDownStart = session.windDown ?? workEnd.addingTimeInterval(-settings.windDown * 60)
                    if now < windDownStart {
                        moment.phase = .work
                        (moment.phaseStart, moment.phaseEnd) = (start, workEnd)
                    } else {
                        moment.phase = .windDown
                        (moment.phaseStart, moment.phaseEnd) = (start, workEnd)
                    }
                } else {
                    moment.phase = .open
                    (moment.phaseStart, moment.phaseEnd) = (start, workEnd)
                }
            } else if let workEnd, let breakEnd, now < breakEnd {
                moment.phase = .rest
                (moment.phaseStart, moment.phaseEnd) = (workEnd, breakEnd)
            } else if session.phase == "break", workEnd == nil, let end = session.phaseEnd ?? session.breakEnd, now < end {
                moment.phase = .rest
                moment.phaseEnd = end
            }
        }
        if decision?.rest == true, moment.phase != .rest {
            moment.phase = .rest
            moment.phaseEnd = moment.phaseEnd ?? timelineEnd(of: answer?.timeline, at: now)
        } else if moment.phase == .rest, let decision, decision.rest == false, decision.mode != "break" {
            // The server ended the break (Urgent): the decision wins.
            moment.phase = .idle
            moment.phaseEnd = nil
        }
        return moment
    }

    /// The end of the run of segments with the same rest flag as now.
    static func timelineEnd(of timeline: [Segment]?, at now: Date) -> Date? {
        guard let timeline else { return nil }
        var end: Date?
        for segment in timeline where segment.to > now {
            if segment.from > (end ?? now) { break }
            guard segment.decision.rest == true else { break }
            end = segment.to
        }
        return end
    }

    /// Progress to the next unlock in pomodoros, never as minutes per
    /// minute: "one more pomodoro → next unlock".
    public static func progressText(_ task: EarnTask, settings: EarnSettings?) -> String {
        if task.done == true || (task.level ?? 0) >= 3 {
            return "Done for today"
        }
        let work = (settings ?? EarnSettings()).work
        let next = task.nextLevelIn ?? remaining(task)
        let target = (task.level ?? 0) == 2 ? "done for today" : ((task.level ?? 0) == 0 ? "first unlock" : "next unlock")
        guard let next, next > 0 else { return "→ \(target)" }
        if next <= work / 2 + 0.5 {
            return "half a pomodoro → \(target)"
        }
        let pomodoros = Int((next / work).rounded(.up))
        let count = pomodoros == 1 ? "one more pomodoro" : "\(pomodoros) more pomodoros"
        return "\(count) → \(target)"
    }

    static func remaining(_ task: EarnTask) -> Double? {
        guard let levels = task.levels, let worked = task.worked else { return nil }
        return levels.first(where: { $0 > worked }).map { $0 - worked }
    }

    /// The menu bar's quiet label: minutes left in a session, nothing
    /// otherwise.
    public static func label(_ moment: Moment, at now: Date) -> String? {
        switch moment.phase {
        case .work, .windDown, .open:
            return moment.minutesLeft(at: now).map { "\($0)" }
        case .idle, .rest:
            return nil
        }
    }

    /// The morning plan is due: earn is on, today's plan is not confirmed.
    public static func planDue(_ earn: EarnState?) -> Bool {
        guard let earn, earn.enabled == true else { return false }
        return earn.confirmed != true
    }

    /// The question to show now, if any: in the wind-down of the session it
    /// asks about, or an older one when a new work session has just
    /// started. Never in a break.
    public static func questionToShow(_ earn: EarnState?, moment: Moment, at now: Date, answered: Set<Int64>) -> Question? {
        guard let question = earn?.question, !answered.contains(question.sessionId) else { return nil }
        switch moment.phase {
        case .windDown:
            return question.sessionId == moment.session?.id ? question : nil
        case .work:
            guard let session = moment.session, question.sessionId != session.id, let start = session.startedAt,
                  now.timeIntervalSince(start) < 3 * 60 else { return nil }
            return question
        default:
            return nil
        }
    }

    /// The session insights as short lines: the share on the task's known
    /// targets, covered distraction attempts and a possible rabbit hole.
    public static func insightLines(_ insights: [String: JSONValue]?) -> [String] {
        guard let insights else { return [] }
        var lines: [String] = []
        if case .bool(true)? = insights["missing"] {
            // Missing records are never read as time off the task.
            return ["Nothing was recorded for this session"]
        }
        if let share = (insights["on_task_share"] ?? insights["on_target_share"])?.number {
            let percent = share <= 1 ? share * 100 : share
            lines.append("\(Int(percent.rounded()))% on what this task usually uses")
        }
        if let covered = insights["covered"]?.number, covered > 0 {
            lines.append(covered == 1 ? "1 distraction was covered" : "\(Int(covered)) distractions were covered")
        }
        if let minutes = insights["distraction_minutes"]?.number, minutes >= 0.5 {
            lines.append("\(Int(minutes.rounded())) min on distractions, covered")
        }
        if let hole = insights["rabbit_hole"], let name = hole["name"]?.string ?? hole.string {
            if let minutes = hole["minutes"]?.number {
                lines.append("Rabbit hole? \(name), \(Int(minutes.rounded())) min")
            } else {
                lines.append("Rabbit hole? \(name)")
            }
        }
        return lines
    }

    /// The local day as the server names it.
    public static func dayString(_ date: Date, calendar: Calendar = .current) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    public static func nextDay(_ day: String, calendar: Calendar = .current) -> String {
        let parts = day.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])),
              let next = calendar.date(byAdding: .day, value: 1, to: date) else { return day }
        return dayString(next, calendar: calendar)
    }
}
