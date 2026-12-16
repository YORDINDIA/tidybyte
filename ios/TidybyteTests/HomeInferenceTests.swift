import XCTest
@testable import Tidybyte

final class HomeInferenceTests: XCTestCase {
    private let anchor = PlaceTestFixtures.day(2024, 7, 1)
    private let berlin = PlaceAnchor(row: 1, latitude: 52.52437, longitude: 13.41053)
    private let lisbon = PlaceAnchor(row: 2, latitude: 38.72509, longitude: -9.1498)

    /// One home day for each offset from `origin`.
    private func homeDays(_ offsets: [Int], at place: PlaceAnchor, origin: Int) -> [HomeDay] {
        offsets.map { HomeDay(day: origin + $0, places: [place]) }
    }

    func testTenDaysMakeAUsualPlace() {
        let days = homeDays(Array(stride(from: -150, through: 120, by: 30)), at: berlin, origin: anchor)
        XCTAssertEqual(days.count, 10)
        let usual = HomeInference.usualPlaces(monthStart: anchor, days: days)
        XCTAssertEqual(usual.map(\.anchor), [berlin])
        XCTAssertEqual(usual.first?.dayCount, 10)
        XCTAssertEqual(usual.first?.stretchCount, 10)
    }

    func testNineDaysDoNotMakeAUsualPlace() {
        let days = homeDays(Array(stride(from: -150, through: 90, by: 30)), at: berlin, origin: anchor)
        XCTAssertEqual(days.count, 9)
        XCTAssertTrue(HomeInference.usualPlaces(monthStart: anchor, days: days).isEmpty)
    }

    func testManyPhotosOnOneDayCountAsOneDay() {
        let observations: [(day: Int, place: PlaceAnchor?)] = (0..<500).map { _ in (day: anchor, place: berlin) }
        let days = HomeInference.homeDays(observations)
        XCTAssertEqual(days.count, 1)
        XCTAssertTrue(HomeInference.usualPlaces(monthStart: anchor, days: days).isEmpty)
    }

    func testLisbonThenBerlinMoveChangesTheUsualPlace() {
        let lisbonStart = PlaceTestFixtures.day(2023, 1, 1)
        let berlinStart = PlaceTestFixtures.day(2024, 6, 1)
        let offsets = Array(stride(from: 0, through: 330, by: 30))
        let all = homeDays(offsets, at: lisbon, origin: lisbonStart) + homeDays(offsets, at: berlin, origin: berlinStart)
        XCTAssertEqual(HomeInference.usualPlaces(monthStart: lisbonStart + 165, days: all).map(\.anchor), [lisbon])
        XCTAssertEqual(HomeInference.usualPlaces(monthStart: berlinStart + 165, days: all).map(\.anchor), [berlin])
    }

    func testEmptyHistoryHasNoUsualPlace() {
        XCTAssertTrue(HomeInference.usualPlaces(monthStart: anchor, days: []).isEmpty)
    }
}
