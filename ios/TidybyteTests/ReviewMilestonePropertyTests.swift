import XCTest
@testable import Tidybyte

@MainActor
final class ReviewMilestonePropertyTests: XCTestCase {
    func testEarlyExitMilestonesSurviveReopeningAndRecheckRatingAndCooldownAtFinish() throws {
        let earnedAt = Date(timeIntervalSince1970: 1_700_000_000)
        let cooldown: TimeInterval = 60 * 86_400
        let gates = [1, 3, 10, 25, 50, 100]
        // Nil means no other prompt. Other delays are measured from a different tool's real milestone.
        let delays: [TimeInterval?] = [nil, 1, cooldown - 1, cooldown, cooldown + 1]
        for (earned, next) in zip(gates, gates.dropFirst()) {
            for delay in delays {
                for rated in [false, true] {
                    let suite = "ReviewClaim.\(UUID().uuidString)"
                    let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
                    defer { defaults.removePersistentDomain(forName: suite) }
                    defaults.set(earned - 1, forKey: AppPreferences.Key.successfulActionCount)
                    XCTAssertFalse(HappyPathReporter.recordSessionSuccess(isFinished: false, now: earnedAt, in: defaults))
                    XCTAssertTrue(AppPreferences.hasPendingReviewMilestone(in: defaults))
                    XCTAssertEqual(AppPreferences.successfulActionCount(in: defaults), earned)

                    let reopened = try XCTUnwrap(UserDefaults(suiteName: suite))
                    let otherPresentedAt = earnedAt.addingTimeInterval(3600)
                    if delay != nil {
                        for count in (earned + 1)...next {
                            XCTAssertEqual(AppPreferences.recordSuccessfulAction(now: otherPresentedAt, in: reopened), count == next)
                        }
                        AppPreferences.recordReviewPromptDate(otherPresentedAt, in: reopened)
                    }
                    if rated { AppPreferences.saveHasRatedApp(in: reopened) }
                    let finishedAt = otherPresentedAt.addingTimeInterval(delay ?? 0)
                    let shouldPresent = !rated && (delay.map { $0 >= cooldown } ?? true)
                    XCTAssertEqual(HappyPathReporter.recordSessionSuccess(isFinished: true, now: finishedAt, in: reopened),
                                   shouldPresent, "earned \(earned), delay \(String(describing: delay)), rated \(rated)")
                    XCTAssertFalse(AppPreferences.hasPendingReviewMilestone(in: defaults))
                    XCTAssertEqual(AppPreferences.successfulActionCount(in: defaults), delay == nil ? earned : next)
                }
            }
        }
    }

    func testPersistedUpgradeCountsUseRealMilestonesAndSixtyDayPresentationBoundaries() throws {
        let now = Date(timeIntervalSince1970: 1_700_000_000)
        let cooldown: TimeInterval = 60 * 86_400
        let milestones: Set<Int> = [1, 3, 10, 25, 50, 100, 150]
        let intervals: [TimeInterval?] = [nil, 1, cooldown - 1, cooldown, cooldown + 1]
        for seed in [0, 1, 2, 8, 9, 23, 24, 49, 99, 149] {
            for interval in intervals {
                for rated in [false, true] {
                    let suite = "ReviewUpgrade.\(UUID().uuidString)"
                    let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
                    defer { defaults.removePersistentDomain(forName: suite) }
                    defaults.set(seed, forKey: AppPreferences.Key.successfulActionCount)
                    if rated { AppPreferences.saveHasRatedApp(in: defaults) }
                    if let interval { AppPreferences.recordReviewPromptDate(now.addingTimeInterval(-interval), in: defaults) }
                    var allowedByTime = interval.map { $0 >= cooldown } ?? true
                    for count in (seed + 1)...(seed + 3) {
                        let expected = milestones.contains(count) && !rated && allowedByTime
                        let ask = HappyPathReporter.recordSessionSuccess(isFinished: true, now: now, in: defaults)
                        XCTAssertEqual(ask, expected, "upgrade \(seed), count \(count), interval \(String(describing: interval))")
                        XCTAssertEqual(AppPreferences.successfulActionCount(in: defaults), count)
                        if ask { AppPreferences.recordReviewPromptDate(now, in: defaults) }
                        if expected { allowedByTime = false }
                    }
                }
            }
        }
    }
}
