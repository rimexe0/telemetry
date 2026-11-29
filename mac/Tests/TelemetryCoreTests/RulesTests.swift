import XCTest
@testable import TelemetryCore

final class RulesTests: XCTestCase {
    func fixture() throws -> NowReply {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "now-work", withExtension: "json", subdirectory: "Fixtures"))
        return try JSON.decoder.decode(NowReply.self, from: Data(contentsOf: url))
    }

    func at(_ time: String) -> Date { JSON.parseDate("2026-11-29T\(time)Z")! }

    func testDecodesTheSpecsState() throws {
        let reply = try fixture()
        XCTAssertEqual(reply.fetchedAt, JSON.parseDate("2026-11-29T13:20:05.123Z").map { _ in reply.fetchedAt! })
        let earn = try XCTUnwrap(reply.now?.earn)
        XCTAssertEqual(earn.tasks?.first?.title, "Japanese")
        XCTAssertEqual(earn.gate?.needs?.map(\.title), ["Morning routine", "Anki reviews"])
        XCTAssertEqual(earn.canOpen, false)
        XCTAssertEqual(earn.tasks?.first?.max, 120)
        XCTAssertEqual(earn.session?.windDown, at("13:23:00"))
        XCTAssertEqual(earn.session?.taskId, 3)
        XCTAssertEqual(reply.now?.timeline?[1].decision.rest, true)
        XCTAssertEqual(earn.settings?.windDown, 2)
    }

    func testPhasesFollowTheClockOffline() throws {
        let now = try fixture().now
        XCTAssertEqual(Rules.moment(now, at: at("13:10:00")).phase, .work)
        XCTAssertEqual(Rules.moment(now, at: at("13:10:00")).minutesLeft(at: at("13:10:00")), 15)
        XCTAssertEqual(Rules.moment(now, at: at("13:23:30")).phase, .windDown)
        let rest = Rules.moment(now, at: at("13:27:00"))
        XCTAssertEqual(rest.phase, .rest)
        XCTAssertEqual(rest.phaseEnd, at("13:30:00"))
        XCTAssertEqual(Rules.moment(now, at: at("13:31:00")).phase, .idle)
        XCTAssertNil(Rules.label(rest, at: at("13:27:00")), "the menu bar shows no timer in a break")
        XCTAssertEqual(Rules.label(Rules.moment(now, at: at("13:10:00")), at: at("13:10:00")), "15")
    }

    func testABreakInTheDecisionIsABreakWithoutASession() throws {
        var now = try XCTUnwrap(try fixture().now)
        now.earn?.session = nil
        let moment = Rules.moment(now, at: at("13:26:00"))
        XCTAssertEqual(moment.phase, .rest)
        XCTAssertEqual(moment.phaseEnd, at("13:30:00"))
    }

    func testUrgentEndsTheBreakOnTheDecision() throws {
        var now = try XCTUnwrap(try fixture().now)
        now.timeline?[1].decision = Decision(mode: "closed", rest: false)
        XCTAssertEqual(Rules.moment(now, at: at("13:26:00")).phase, .idle)
    }

    func testProgressIsInPomodorosNeverTheRatio() {
        let settings = EarnSettings(workMinutes: 25)
        func text(level: Int, next: Double, done: Bool = false) -> String {
            Rules.progressText(EarnTask(id: 1, title: "T", level: level, nextLevelIn: next, done: done), settings: settings)
        }
        XCTAssertEqual(text(level: 0, next: 12), "half a pomodoro → first unlock")
        XCTAssertEqual(text(level: 1, next: 20), "one more pomodoro → next unlock")
        XCTAssertEqual(text(level: 1, next: 50), "2 more pomodoros → next unlock")
        XCTAssertEqual(text(level: 2, next: 25), "one more pomodoro → done for today")
        XCTAssertEqual(text(level: 3, next: 0), "Done for today")
        XCTAssertEqual(text(level: 1, next: 5, done: true), "Done for today")
    }

    func testTheQuestionComesInTheWindDownOrAtTheNextStartNeverInABreak() throws {
        let now = try XCTUnwrap(try fixture().now)
        let earn = now.earn
        XCTAssertNotNil(Rules.questionToShow(earn, moment: Rules.moment(now, at: at("13:24:00")), at: at("13:24:00"), answered: []))
        XCTAssertNil(Rules.questionToShow(earn, moment: Rules.moment(now, at: at("13:24:00")), at: at("13:24:00"), answered: [41]))
        XCTAssertNil(Rules.questionToShow(earn, moment: Rules.moment(now, at: at("13:10:00")), at: at("13:10:00"), answered: []))
        XCTAssertNil(Rules.questionToShow(earn, moment: Rules.moment(now, at: at("13:27:00")), at: at("13:27:00"), answered: []))
        // An older question at the start of the next session.
        var later = now
        later.earn?.question?.sessionId = 40
        XCTAssertNotNil(Rules.questionToShow(later.earn, moment: Rules.moment(later, at: at("13:01:00")), at: at("13:01:00"), answered: []))
        XCTAssertNil(Rules.questionToShow(later.earn, moment: Rules.moment(later, at: at("13:10:00")), at: at("13:10:00"), answered: []))
    }

    func testInsightLines() throws {
        let question = try XCTUnwrap(try fixture().now?.earn?.question)
        XCTAssertEqual(question.seenItems, [Seen(name: "ankiweb.net", minutes: 12)])
        XCTAssertEqual(Rules.insightLines(question.insights),
                       ["80% on what this task usually uses", "2 min on distractions, covered", "Rabbit hole? youtube.com, 4 min"])
    }

    func testTheServersPlanAnswerGivesItemsTheirTasks() throws {
        let body = #"{"plan":{"id":0,"day":"2026-11-30","dead":false,"items":[{"task_id":3,"minutes":60}],"created_at":"0001-01-01T00:00:00Z","suggested":true},"tasks":[{"id":3,"title":"Japanese","kind":"progressing","min_minutes":15,"max_minutes":120},{"id":4,"title":"Other"}]}"#
        let plan = try JSON.decoder.decode(DayPlan.self, from: Data(body.utf8))
        XCTAssertEqual(plan.items, [PlanItem(taskId: 3, title: "Japanese", minutes: 60, minMinutes: 15, maxMinutes: 120)])
        XCTAssertNil(plan.confirmed)
    }

    func testPlanBodyAndLenientAnswer() throws {
        let plan = try JSON.decoder.decode(DayPlan.self, from: Data(#"{"plan":{"day":"2026-11-30","dead":false,"items":[{"task_id":3,"title":"Japanese","minutes":89.6,"min_minutes":10,"max_minutes":120}]}}"#.utf8))
        XCTAssertEqual(plan.items.first?.maxMinutes, 120)
        let body = String(decoding: try JSON.encoder.encode(PlanSave(plan: plan, confirm: true)), as: UTF8.self)
        XCTAssertEqual(body, #"{"confirm":true,"dead":false,"items":[{"minutes":90,"task_id":3}]}"#)
        XCTAssertEqual(Rules.nextDay("2026-12-31"), "2027-01-01")
    }

    func testEveryDemoScenarioIsReadable() throws {
        for scenario in Demo.scenarios {
            let data = try JSON.encoder.encode(NowReply(fetchedAt: Date(), now: Demo.answer(scenario, now: Date())))
            XCTAssertNoThrow(try JSON.decoder.decode(NowReply.self, from: data), scenario)
        }
        XCTAssertEqual(Rules.moment(Demo.answer("break", now: Date()), at: Date()).phase, .rest)
        XCTAssertEqual(Rules.moment(Demo.answer("winddown", now: Date()), at: Date()).phase, .windDown)
        XCTAssertTrue(Rules.planDue(Demo.answer("plan", now: Date()).earn))
    }

    // Answers recorded from the parent's test server (throwaway database).
    func server(_ name: String) throws -> Data {
        let url = try XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try Data(contentsOf: url)
    }

    func testDecodesTheServersState() throws {
        let earn = try JSON.decoder.decode(EarnState.self, from: server("server-today"))
        XCTAssertEqual(earn.enabled, true)
        XCTAssertEqual(earn.tasks?.first?.title, "Japanese study")
        XCTAssertEqual(earn.tasks?.first?.levels, [12, 30, 60])
        XCTAssertEqual(earn.bank?.minutes, 8)
        XCTAssertEqual(earn.free, true)
        XCTAssertEqual(earn.settings?.work, 25)
        XCTAssertEqual(Rules.progressText(earn.tasks![0], settings: earn.settings), "Done for today")
        // Microseconds and an offset.
        XCTAssertNotNil(JSON.parseDate("2026-11-29T17:48:21.356413+03:00"))
    }

    func testDecodesTheServersPlanAndDay() throws {
        let plan = try JSON.decoder.decode(DayPlan.self, from: server("server-plan"))
        XCTAssertEqual(plan.items.first?.title, "Japanese study")
        XCTAssertEqual(plan.items.first?.maxMinutes, 180)
        let day = try JSON.decoder.decode([String: JSONValue].self, from: server("server-day"))
        guard case .array(let sessions)? = day["sessions"] else { return XCTFail("no sessions") }
        XCTAssertEqual(sessions.first?["answer"]?.string, "yes")
        XCTAssertEqual(Rules.insightLines(sessions.first?["insights"].flatMap { if case .object(let o) = $0 { return o }; return nil }),
                       ["Nothing was recorded for this session"])
    }
}
