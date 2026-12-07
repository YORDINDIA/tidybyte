import XCTest
@testable import Tidybyte

/// Identity of a swipe session's navigation route.
///
/// Deliberately thin: the swipe-left / undo / accumulate behaviour these tests
/// used to cover — including the pending byte totals and the undo stack's
/// contents — lives in `SwipeSessionDeletionTests`, which asserts that state
/// plus the record writes this file never checked.
final class SwipeSessionRouteTests: XCTestCase {
    func testSameFilterCreatesDistinctRoutes() {
        let first = SwipeSessionRoute(filter: .allMedia)
        let second = SwipeSessionRoute(filter: .allMedia)

        // `navigationDestination(item:)` pushes a new session only when the item
        // differs by identity: two sessions over the same filter must not collide
        // into one, or re-opening a session would silently do nothing.
        XCTAssertNotEqual(first, second)
        XCTAssertNotEqual(first.id, second.id)
        XCTAssertEqual(first.filter, second.filter)
    }
    func testCalendarDayAndTimestampFiltersAtFractionalAndDSTBoundaries() throws {
        let dates = [(2, 29), (3, 10), (3, 31), (4, 7), (10, 6), (10, 27), (11, 3)]
        for zone in ["UTC", "America/New_York", "Europe/Berlin", "Australia/Lord_Howe"] {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = try XCTUnwrap(TimeZone(identifier: zone))
            for (month, day) in dates {
                let start = try XCTUnwrap(calendar.date(from: DateComponents(year: 2024, month: month, day: day)))
                let nextDay = try XCTUnwrap(calendar.date(byAdding: .day, value: 1, to: start))
                for chosen in [start, start.addingTimeInterval(36_000), nextDay.addingTimeInterval(-1)] {
                    let exact = SwipeFilter.allMediaBefore(date: chosen)
                    let whole = SwipeFilter.allMediaBefore(date: chosen, includingWholeDay: true)
                    XCTAssertEqual(whole.deckKey, exact.deckKey)
                    let exactPredicate = try XCTUnwrap(exact.creationDatePredicate(calendar: calendar))
                    let wholePredicate = try XCTUnwrap(whole.creationDatePredicate(calendar: calendar))
                    let candidates = [start.addingTimeInterval(-1), start, chosen, chosen.addingTimeInterval(0.5),
                                      nextDay.addingTimeInterval(-1), nextDay.addingTimeInterval(-0.5), nextDay]
                    for photoDate in candidates {
                        let row = ["creationDate": photoDate as NSDate]
                        let isThroughDay = calendar.compare(photoDate, to: chosen, toGranularity: .day) != .orderedDescending
                        XCTAssertEqual(wholePredicate.evaluate(with: row), isThroughDay, "\(zone) \(photoDate)")
                        XCTAssertEqual(exactPredicate.evaluate(with: row), photoDate <= chosen, "\(zone) \(photoDate)")
                    }
                }
            }
        }
    }

}
