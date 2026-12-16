import XCTest
@testable import Tidybyte

final class EventDetectorTests: XCTestCase {
    private let day = PlaceTestFixtures.day(2024, 4, 12)

    /// `count` photos at `spot`, 10 minutes apart, from `startHour` UTC on `day`.
    private func party(_ tag: String, on day: Int, count: Int = 20, startHour: Double = 14, at spot: TestSpot = .berlin) -> [PhotoPoint] {
        (0..<count).map { i in PlaceTestFixtures.photo("\(tag)-\(day)-\(i)", day: day, hour: startHour + Double(i) / 6, at: spot) }
    }

    /// One ordinary photo a day in Hamburg, except on `busy` days. Keeps the 90-day median at 1.
    private func background(around day: Int, busy: Set<Int>) -> [PhotoPoint] {
        ((day - 60)..<(day + 70))
            .filter { !busy.contains($0) }
            .map { PlaceTestFixtures.photo("bg-\($0)", day: $0, hour: 12, at: .hamburg) }
    }

    private func labelled(_ photos: [PhotoPoint], _ label: String, count: Int? = nil, confidence: Float = 0.9) -> [String: [String: Float]] {
        var result: [String: [String: Float]] = [:]
        for photo in photos.prefix(count ?? photos.count) { result[photo.id] = [label: confidence] }
        return result
    }

    private func events(_ photos: [PhotoPoint], labels: [String: [String: Float]], excluding intervals: [DateInterval] = []) -> [OrganizeCandidate] {
        EventDetector.events(photos: photos, excluding: intervals, labels: labels, index: PlaceTestFixtures.fixtureIndex,
                             calendar: PlaceTestFixtures.calendar, locale: PlaceTestFixtures.english)
    }

    // MARK: - Sessions and moments

    func testBusySessionWithCakeBecomesABirthday() {
        let cake = party("cake", on: day)
        let found = events(background(around: day, busy: [day]) + cake, labels: labelled(cake, "birthday_cake"))
        XCTAssertEqual(found.count, 1)
        XCTAssertEqual(found.first?.kind, .event)
        XCTAssertEqual(found.first?.key, "event.birthday.2024-04-12")
        XCTAssertEqual(found.first?.assetIds.count, 20)
        XCTAssertTrue(found.first?.title.hasPrefix("Birthday, ") ?? false, found.first?.title ?? "")
    }

    func testBurstsCountOnceEach() {
        // 20 photos in 10 bursts make 10 moments, below the 20 needed.
        let burst = (0..<20).map { i in
            PlaceTestFixtures.photo("burst-\(i)", day: day, hour: 14 + Double(i) / 6, at: .berlin, burst: "b\(i / 2)")
        }
        XCTAssertTrue(events(background(around: day, busy: [day]) + burst, labels: labelled(burst, "birthday_cake")).isEmpty)
    }

    func testGapOfThreeAndAHalfHoursSplitsTheSession() {
        // Each half holds 10 moments. The gap runs from 15:30 to 19:00.
        let all = party("a", on: day, count: 10) + party("b", on: day, count: 10, startHour: 19.0)
        XCTAssertTrue(events(background(around: day, busy: [day]) + all, labels: labelled(all, "birthday_cake")).isEmpty)
    }

    func testGapOfTwoAndANinthHoursKeepsOneSession() {
        let all = party("a", on: day, count: 10) + party("b", on: day, count: 10, startHour: 18.4)
        XCTAssertEqual(events(background(around: day, busy: [day]) + all, labels: labelled(all, "birthday_cake")).count, 1)
    }

    func testSpotOverOneKilometreAwaySplitsTheSession() {
        // The second half sits about 2 km north of the first and starts 10 minutes after it.
        let all = party("a", on: day, count: 10)
            + party("b", on: day, count: 10, startHour: 15.5 + 1.0 / 6, at: TestSpot(latitude: 52.5380, longitude: 13.4050))
        XCTAssertTrue(events(background(around: day, busy: [day]) + all, labels: labelled(all, "birthday_cake")).isEmpty)
    }

    // MARK: - Type vote

    func testFourOfTwelveAnalysedPhotosIsEnough() {
        let all = party("v", on: day)
        var labels = labelled(Array(all.prefix(4)), "birthday_cake")
        labels.merge(labelled(Array(all.dropFirst(4).prefix(8)), "tree")) { $1 }
        XCTAssertEqual(events(background(around: day, busy: [day]) + all, labels: labels).first?.title.hasPrefix("Birthday, "), true)
    }

    func testTwoOfTwelveAnalysedPhotosIsNotEnough() {
        let all = party("v", on: day)
        var labels = labelled(Array(all.prefix(2)), "birthday_cake")
        labels.merge(labelled(Array(all.dropFirst(2).prefix(10)), "tree")) { $1 }
        XCTAssertTrue(events(background(around: day, busy: [day]) + all, labels: labels).isEmpty)
    }

    func testCakeOnQuarterOrLessOfPhotosIsNotEnough() {
        // 4 of 20 photos show cake: 20%, below 25%.
        let all = party("c", on: day)
        var labels = labelled(Array(all.prefix(4)), "birthday_cake")
        labels.merge(labelled(Array(all.dropFirst(4)), "food")) { $1 }
        XCTAssertTrue(events(background(around: day, busy: [day]) + all, labels: labels).isEmpty)
    }

    func testLabelBelowTwentyPercentConfidenceIsNotCounted() {
        let all = party("low", on: day)
        XCTAssertTrue(events(background(around: day, busy: [day]) + all, labels: labelled(all, "birthday_cake", confidence: 0.19)).isEmpty)
    }

    func testChristmasTreeLabelNamesTheEventChristmas() {
        let christmas = PlaceTestFixtures.day(2024, 12, 25)
        let tree = party("xmas", on: christmas)
        let found = events(background(around: christmas, busy: [christmas]) + tree, labels: labelled(tree, "christmas_tree"))
        XCTAssertEqual(found.first?.key, "event.christmas.2024-12-25")
        XCTAssertTrue(found.first?.title.hasPrefix("Christmas, ") ?? false, found.first?.title ?? "")
    }

    // MARK: - Days and merging

    func testThreeConsecutiveBusyDaysFormOneEvent() {
        let days = [day, day + 1, day + 2]
        let photos = days.flatMap { party("d", on: $0) }
        let found = events(background(around: day, busy: Set(days)) + photos, labels: labelled(photos, "birthday_cake"))
        XCTAssertEqual(found.count, 1)
        XCTAssertEqual(found.first?.assetIds.count, 60)
    }

    func testFourthConsecutiveBusyDayStartsANewEvent() {
        let days = [day, day + 1, day + 2, day + 3]
        let photos = days.flatMap { party("d", on: $0) }
        let found = events(background(around: day, busy: Set(days)) + photos, labels: labelled(photos, "birthday_cake"))
        XCTAssertEqual(found.map(\.key), ["event.birthday.2024-04-12", "event.birthday.2024-04-15"])
    }

    func testTwoSeparateBirthdaysGiveTwoEvents() {
        let second = day + 10
        let photos = party("a", on: day) + party("b", on: second)
        let found = events(background(around: day, busy: [day, second]) + photos, labels: labelled(photos, "birthday_cake"))
        XCTAssertEqual(found.map(\.key), ["event.birthday.2024-04-12", "event.birthday.2024-04-22"])
    }

    func testPhotosInsideAnAcceptedTripAreSkipped() {
        let cake = party("t", on: day)
        let trip = DateInterval(start: Date(timeIntervalSince1970: Double(day) * 86400),
                                end: Date(timeIntervalSince1970: Double(day + 1) * 86400))
        XCTAssertTrue(events(background(around: day, busy: [day]) + cake, labels: labelled(cake, "birthday_cake"), excluding: [trip]).isEmpty)
    }
}
