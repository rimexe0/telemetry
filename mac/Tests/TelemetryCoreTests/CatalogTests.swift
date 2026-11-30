import Foundation
import Testing
@testable import TelemetryCore

struct CatalogTests {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Istanbul")!
        calendar.firstWeekday = 2
        calendar.locale = Locale(identifier: "en_GB")
        return calendar
    }

    @Test func testDaysMoveAcrossMonthsAndName() {
        #expect(Days.shift("2026-11-30", by: 1, calendar: calendar) == "2026-12-01")
        #expect(Days.shift("2026-03-01", by: -1, calendar: calendar) == "2026-02-28")
        #expect(Days.weekday("2026-11-30", calendar: calendar) == 1)
        #expect(Days.title("2026-12-01", today: "2026-11-30", calendar: calendar) == "Tomorrow")
        #expect(Days.title("2026-11-29", today: "2026-11-30", calendar: calendar) == "Yesterday")
        #expect(Days.minutes(80) == "1 h 20 min")
        #expect(Days.minutes(45) == "45 min")
    }

    @Test func testTheYearGridEndsOnTodayWithWeeksInTheMacsOrder() {
        let grid = HeatmapGrid(last: "2026-11-30", days: 371, calendar: calendar)
        #expect(grid.weeks.allSatisfy { $0.count == 7 })
        // Monday first: 30 November 2026 is a Monday, so the last week has
        // only its first day.
        #expect(grid.weeks.last?.first == "2026-11-30")
        #expect(grid.weeks.last?.compactMap { $0 }.count == 1)
        #expect(grid.weeks.flatMap { $0 }.compactMap { $0 }.count == 371)
        #expect(grid.weeks.flatMap { $0 }.compactMap { $0 }.first == "2025-11-25")
        #expect(grid.months(calendar: calendar).contains { $0.name == "Jan" })
    }

    @Test func testWeekdayWording() {
        #expect(Weekdays.summary([], calendar: calendar) == "Every day")
        #expect(Weekdays.summary([1, 2, 3, 4, 5], calendar: calendar) == "Weekdays")
        #expect(Weekdays.summary([0, 1], calendar: calendar) == "Mon, Sun")
    }

    @Test func testThePlanRangeHidesTheMinimumExceptOnADeadDay() {
        #expect(Rules.planRange(min: 10, max: 120, usual: 90, dead: false) == 50...120)
        #expect(Rules.planRange(min: 10, max: 120, usual: 90, dead: true) == 10...120)
        // A new task's range is just its usual minutes.
        let single = Rules.planRange(min: 30, max: 30, usual: 30, dead: false)
        #expect(single.lowerBound == 30)
        #expect(single.upperBound > single.lowerBound)
    }

    @Test func testEarnDefaultsFollowTheServer() {
        let filled = EarnConfig(workMinutes: 30).filled()
        #expect(filled.windowMinutes == 15)
        #expect(filled.recoveryMinutes == 7)
        #expect(filled.freeMinutes == 30)
        #expect(EarnConfig().filled().longBreakEvery == 4)
    }

    @Test func testSuggestionsAreOnlyWhatIsNotThereYet() {
        var earn = EarnConfig(recovery: ["go outside"])
        #expect(!(earn.calmLeft.contains("Go outside")))
        let habits = [Habit(id: 1, name: "Brush", group: "Morning routine"), Habit(id: 2, name: "Read", group: "Evening")]
        earn.rules = [EarnRule(item: EarnItem(kind: "group", id: "Evening"), minutes: 5)]
        #expect(earn.groupSuggestions(habits) == ["Morning routine"])
    }

    @Test func testAPolicySaveKeepsWhatTheWindowDoesNotEdit() throws {
        let raw = #"{"policy":{"id":4,"config":{"timezone":"Europe/Istanbul","distractions":[{"id":"video","label":"Video","domains":["youtube.com"]}],"earn":{"enabled":true,"work_minutes":0,"required":[{"kind":"group","id":"Morning"}],"rules":[],"recovery":[]},"distraction_times":[{"start":"19:00","end":"22:00"}],"budget":{"x":1}}}}"#
        struct Reply: Decodable { var policy: PolicyVersion }
        var version = try JSON.decoder.decode(Reply.self, from: Data(raw.utf8)).policy
        #expect(version.earn?.required == [EarnItem(kind: "group", id: "Morning")])
        #expect(version.distractionTimes == [TimeWindow(start: "19:00", end: "22:00")])
        #expect(version.distractionGroups == ["Video"])
        version.earn?.recovery = ["Stretch"]
        version.distractionTimes = []
        let saved = try JSONSerialization.jsonObject(with: JSON.encoder.encode(version.config)) as? [String: Any]
        #expect((saved?["timezone"] as? String) == "Europe/Istanbul")
        #expect(saved?["budget"] != nil)
        #expect(((saved?["distractions"] as? [[String: Any]])?.first?["domains"] as? [String]) == ["youtube.com"])
        #expect(((saved?["earn"] as? [String: Any])?["recovery"] as? [String]) == ["Stretch"])
        #expect((saved?["distraction_times"] as? [Any])?.count == 0)
    }

    @Test func testTheServersAnswersDecode() throws {
        let tasks = #"{"tasks":[{"id":3,"title":"Japanese","goal_id":null,"kind":"repeating","weekdays":null,"min_minutes":10,"max_minutes":120,"default_minutes":90,"level2_minutes":null,"level3_minutes":null,"notes":"","position":0,"created_at":"2026-11-29T10:00:00Z"}],"targets":{}}"#
        struct Tasks: Decodable { var tasks: [WorkTask] }
        let task = try JSON.decoder.decode(Tasks.self, from: Data(tasks.utf8)).tasks[0]
        #expect(task.defaultMinutes == 90)
        #expect(task.goalId == nil)
        #expect(!(task.archived))

        let review = #"{"state":{"enabled":true,"day":"2026-11-30"},"sessions":[{"id":4,"kind":"work","task_id":3,"day":"2026-11-30","started_at":"2026-11-30T08:00:00Z","minutes":25,"break_minutes":5,"answer":"yes","task":"Japanese"}],"habits":[{"id":1,"name":"Brush","done":true,"group":"Morning"}],"urgent_breaks":1,"answers":{"yes":1},"insight":{"id":2,"scope":"day","key":"2026-11-30","text":"A calm day.","author":"hermes","created_at":"2026-11-30T20:00:00Z"},"tomorrow":{"day":"2026-12-01","dead":false,"items":[]}}"#
        let day = try JSON.decoder.decode(DayReview.self, from: Data(review.utf8))
        #expect(day.sessions.first?.task == "Japanese")
        #expect(day.habits.first?.done == true)
        #expect(day.urgentBreaks == 1)
        #expect(day.insight?.text == "A calm day.")

        let heatmap = #"{"habits":[{"id":1,"name":"Brush","created_day":"2026-01-01","archived_day":null,"days":{"2026-11-30":"done"},"current_run":4,"longest_run":9}],"combined":{"2026-11-30":1,"2026-11-29":null}}"#
        let map = try JSON.decoder.decode(Heatmap.self, from: Data(heatmap.utf8))
        #expect(map.habits.first?.longestRun == 9)
        #expect((map.combined["2026-11-30"] ?? nil) == 1)

        // A plan answer with no plan yet still reads, as an empty plan.
        let plan = try JSON.decoder.decode(DayPlan.self, from: Data(#"{"plan":null,"tasks":[]}"#.utf8))
        #expect(plan.items.isEmpty)

        let extensions = try JSON.decoder.decode(ExtensionsReply.self, from: Data(#"{"folder":"/x/extension","xpi":"/api/telemetry/extension.xpi","browsers":[{"id":"net.imput.helium","name":"Helium","seen_at":"2026-11-30T10:00:00Z"}]}"#.utf8))
        let seen = JSON.parseDate("2026-11-30T10:00:00Z")!
        #expect(extensions.running("net.imput.helium", at: seen.addingTimeInterval(60)))
        #expect(!(extensions.running("net.imput.helium", at: seen.addingTimeInterval(3600))))
        #expect(!(extensions.running("net.librewolf.librewolf", at: seen)))
    }
}
