import XCTest
@testable import TelemetryCore

final class PaintingTests: XCTestCase {
    func testOneDropPerStretchInTheSessionsColours() {
        let painting = Painting(kinds: ["task", "other", "distraction", "none", "weird"], seed: 41, length: 300)
        XCTAssertEqual(painting.drops.map(\.kind), [.task, .other, .distraction, .none, .none])
    }

    func testTheSameSessionPaintsTheSameShapes() {
        let kinds = ["task", "task", "other"]
        XCTAssertEqual(Painting(kinds: kinds, seed: 41, length: 300), Painting(kinds: kinds, seed: 41, length: 300))
        XCTAssertNotEqual(Painting(kinds: kinds, seed: 41, length: 300).drops.map(\.x),
                          Painting(kinds: kinds, seed: 42, length: 300).drops.map(\.x))
    }

    func testWithoutDropsTheBreakIsCalmBlueAndGrey() {
        let kinds = Set(Painting(kinds: nil, seed: nil, length: 300).drops.map(\.kind))
        XCTAssertEqual(kinds, [.other, .none])
        XCTAssertFalse(Painting(kinds: [], seed: 7, length: 300).drops.isEmpty)
    }

    func testDropsLandInTurnAfterTheBlackAndFinishBeforeTheEnd() {
        let painting = Painting(kinds: Array(repeating: "task", count: 8), seed: 41, length: 300)
        let lands = painting.drops.map(\.lands)
        XCTAssertGreaterThan(lands[0], Painting.fadeIn)
        XCTAssertEqual(lands, lands.sorted())
        for drop in painting.drops {
            XCTAssertLessThanOrEqual(drop.lands + drop.spread, 300 - 5, "spread before the break ends")
        }
        XCTAssertNil(Painting.spread(painting.drops[0], at: 1))
        XCTAssertEqual(Painting.spread(painting.drops[7], at: 299), 1)
    }

    func testAShortBreakStillLandsEveryDrop() {
        let painting = Painting(kinds: ["task", "other"], seed: 1, length: 20)
        XCTAssertTrue(painting.drops.allSatisfy { $0.lands > Painting.fadeIn })
    }
}

final class SessionDropsTests: XCTestCase {
    func testDecodesTheSessionsDrops() throws {
        let json = #"{"id": 41, "kind": "work", "phase": "break", "drops": ["task", "other", "distraction", "none"]}"#
        let session = try JSON.decoder.decode(Session.self, from: Data(json.utf8))
        XCTAssertEqual(session.drops, ["task", "other", "distraction", "none"])
    }
}
