import XCTest
@testable import TelemetryCore

final class WelcomeTests: XCTestCase {
    func testOpensOnceOnTheFirstLaunch() {
        XCTAssertTrue(WelcomeRule.opensByItself(seen: false, demo: false, polled: true, phase: .idle))
        XCTAssertFalse(WelcomeRule.opensByItself(seen: true, demo: false, polled: true, phase: .idle))
    }

    func testWaitsForTheFirstAnswerAndNeverCoversABreak() {
        XCTAssertFalse(WelcomeRule.opensByItself(seen: false, demo: false, polled: false, phase: .idle))
        XCTAssertFalse(WelcomeRule.opensByItself(seen: false, demo: false, polled: true, phase: .rest))
        XCTAssertTrue(WelcomeRule.opensByItself(seen: false, demo: false, polled: true, phase: .work))
    }

    func testDemoOpensItOnlyWhenAsked() {
        XCTAssertFalse(WelcomeRule.opensByItself(seen: false, demo: true, polled: true, phase: .idle))
    }
}
