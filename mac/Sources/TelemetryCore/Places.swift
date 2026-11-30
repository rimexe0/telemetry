import Foundation

/// Rules the main window follows without the server: day navigation, the
/// heatmap's grid, weekday wording, the plan's slider range and the earn
/// defaults.
public enum Days {
    static func date(_ day: String, calendar: Calendar = .current) -> Date? {
        let parts = day.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))
    }

    /// The day `by` days from `day`.
    public static func shift(_ day: String, by: Int, calendar: Calendar = .current) -> String {
        guard let date = date(day, calendar: calendar), let moved = calendar.date(byAdding: .day, value: by, to: date) else { return day }
        return Rules.dayString(moved, calendar: calendar)
    }

    /// The Go weekday (0 for Sunday) of a day.
    public static func weekday(_ day: String, calendar: Calendar = .current) -> Int {
        guard let date = date(day, calendar: calendar) else { return 0 }
        return calendar.component(.weekday, from: date) - 1
    }

    /// "Today", "Yesterday", "Tomorrow", or the weekday and date.
    public static func title(_ day: String, today: String, calendar: Calendar = .current) -> String {
        if day == today { return "Today" }
        if day == shift(today, by: -1, calendar: calendar) { return "Yesterday" }
        if day == shift(today, by: 1, calendar: calendar) { return "Tomorrow" }
        guard let date = date(day, calendar: calendar) else { return day }
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.setLocalizedDateFormatFromTemplate("EEEdMMM")
        return formatter.string(from: date)
    }

    /// Whole minutes as "45 min" or "1 h 20 min".
    public static func minutes(_ value: Double) -> String {
        let total = Int(value.rounded())
        if total < 60 { return "\(total) min" }
        let rest = total % 60
        return rest == 0 ? "\(total / 60) h" : "\(total / 60) h \(rest) min"
    }
}

public enum Weekdays {
    /// Go numbers in the week's order on this Mac (Monday first in most of
    /// Europe).
    public static func ordered(calendar: Calendar = .current) -> [Int] {
        let first = calendar.firstWeekday - 1
        return (0..<7).map { (first + $0) % 7 }
    }

    public static func short(_ weekday: Int, calendar: Calendar = .current) -> String {
        calendar.shortWeekdaySymbols[weekday % 7]
    }

    /// "Every day", "Weekdays", "Weekends" or the days' short names.
    public static func summary(_ days: [Int]?, calendar: Calendar = .current) -> String {
        let set = Set(days ?? [])
        if set.isEmpty || set.count == 7 { return "Every day" }
        if set == [1, 2, 3, 4, 5] { return "Weekdays" }
        if set == [0, 6] { return "Weekends" }
        return ordered(calendar: calendar).filter(set.contains).map { short($0, calendar: calendar) }.joined(separator: ", ")
    }
}

/// The GitHub-style year: one column per week, one row per weekday, the
/// last column ending on the last day.
public struct HeatmapGrid: Equatable {
    /// Each week's seven days in the week's order; nil before the first day.
    public var weeks: [[String?]]

    public init(last: String, days: Int, calendar: Calendar = .current) {
        let order = Weekdays.ordered(calendar: calendar)
        let first = Days.shift(last, by: -(days - 1), calendar: calendar)
        let lead = order.firstIndex(of: Days.weekday(first, calendar: calendar)) ?? 0
        var cells: [String?] = Array(repeating: nil, count: lead)
        for offset in 0..<days { cells.append(Days.shift(first, by: offset, calendar: calendar)) }
        while cells.count % 7 != 0 { cells.append(nil) }
        weeks = stride(from: 0, to: cells.count, by: 7).map { Array(cells[$0..<$0 + 7]) }
    }

    /// The first day of each month, with its column, for the labels above.
    public func months(calendar: Calendar = .current) -> [(column: Int, name: String)] {
        var found: [(Int, String)] = []
        for (column, week) in weeks.enumerated() {
            guard let day = week.compactMap({ $0 }).first(where: { $0.hasSuffix("-01") }) ?? (column == 0 ? week.compactMap({ $0 }).first : nil),
                  let date = Days.date(day, calendar: calendar) else { continue }
            found.append((column, calendar.shortMonthSymbols[calendar.component(.month, from: date) - 1]))
        }
        return found
    }
}

extension Rules {
    /// The plan slider's range, as the panel's planRange: the minimum is
    /// offered only on a dead day; on other days the lowest is halfway
    /// from the minimum to the usual minutes, on a 5-minute step.
    public static func planRange(min low: Double?, max high: Double?, usual: Double?, dead: Bool) -> ClosedRange<Double> {
        let usual = Swift.max(1, [usual, high, low].compactMap { $0 }.first { $0 > 0 } ?? 25)
        let floor = Swift.max(1, Swift.min(low.flatMap { $0 > 0 ? $0 : nil } ?? usual, usual))
        let top = Swift.max(usual, high.flatMap { $0 > 0 ? $0 : nil } ?? usual)
        if dead { return floor...Swift.max(top, floor + 1) }
        let middle = ((floor + usual) / 2 / 5).rounded(.up) * 5
        let bottom = Swift.min(usual, Swift.max(floor, middle))
        return bottom...Swift.max(top, bottom + 1)
    }
}

extension EarnConfig {
    /// The numbers the server uses for zeros, as policy.Earn.Filled does.
    public func filled() -> EarnConfig {
        var copy = self
        func def(_ value: inout Int, _ fallback: Int) { if value == 0 { value = fallback } }
        def(&copy.workMinutes, 25)
        def(&copy.breakMinutes, 5)
        def(&copy.longBreakMinutes, 15)
        def(&copy.longBreakEvery, 4)
        def(&copy.freeMinutes, copy.workMinutes)
        def(&copy.freeBreakMinutes, copy.breakMinutes)
        def(&copy.windDownMinutes, 2)
        def(&copy.windowMinutes, Swift.max(1, copy.workMinutes / 2))
        def(&copy.recoveryMinutes, Swift.max(1, copy.windowMinutes / 2))
        return copy
    }

    /// The habit groups not yet given an unlock: offered, never added by
    /// themselves.
    public func groupSuggestions(_ habits: [Habit]) -> [String] {
        let groups = Array(Set(habits.filter { !$0.isArchived }.compactMap { $0.group?.isEmpty == false ? $0.group : nil })).sorted()
        return groups.filter { group in !rules.contains { $0.item.kind == "group" && $0.item.id == group } }
    }

    public var calmLeft: [String] {
        EarnConfig.calmSuggestions.filter { item in !recovery.contains { $0.lowercased() == item.lowercased() } }
    }
}

/// The name of a required item or an unlock's item.
public func earnItemName(_ item: EarnItem, habits: [Habit], tasks: [WorkTask]) -> String {
    switch item.kind {
    case "habit": return habits.first { String($0.id) == item.id }?.name ?? "Habit \(item.id)"
    case "task": return tasks.first { String($0.id) == item.id }?.title ?? "Task \(item.id)"
    default: return item.id
    }
}
