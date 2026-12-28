import XCTest
@testable import Tidybyte

final class TripDetectorTests: XCTestCase {
    private typealias Support = PlaceTestFixtures
    private let start = Support.day(2024, 7, 10)

    // MARK: - Detection and splitting

    func testRomeTripIsDetected() {
        let photos = Support.homeHistory(before: start) + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
        let result = Support.detectTrips(photos)
        XCTAssertEqual(result.candidates.count, 1)
        guard let trip = result.candidates.first else { return }
        XCTAssertEqual(trip.kind, .trip)
        XCTAssertEqual(trip.assetIds.count, 12)
        XCTAssertTrue(trip.title.hasPrefix("Rome, "), trip.title)
        XCTAssertEqual(result.intervals.count, 1)
    }

    func testTwoQuietDaysSplitTrips() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("rome-b", at: .rome, days: start + 5..<start + 8, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 2)
    }

    func testOneQuietDayDoesNotSplitTrips() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("rome-b", at: .rome, days: start + 4..<start + 7, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 1)
    }

    func testTwoHomeOnlyDaysSplitTrips() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("home-b", at: .berlin, days: start + 3..<start + 5, perDay: 2)
            + Support.stay("rome-b", at: .rome, days: start + 5..<start + 8, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 2)
    }

    func testOneHomeOnlyDayDoesNotSplitTrips() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("home-b", at: .berlin, days: start + 3..<start + 4, perDay: 2)
            + Support.stay("rome-b", at: .rome, days: start + 4..<start + 7, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 1)
    }

    func testFarJumpAfterLongGapSplitsTrips() {
        // Rome ends 09:30 UTC on day 2. Lisbon starts 08:00 UTC on day 4: a 46.5 h gap over 1,850 km.
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("lisbon", at: .lisbon, days: start + 4..<start + 7, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 2)
    }

    func testShortGapBetweenFarCitiesStaysOneTrip() {
        // Rome ends 09:30 UTC on day 2. Lisbon starts 08:00 UTC on day 3: a 22.5 h gap.
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("lisbon", at: .lisbon, days: start + 3..<start + 6, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 1)
    }

    func testLocationlessPhotoMoreThan12HoursFromAnyLocatedPhotoDoesNotJoinTheTrip() {
        // Rome has photos on day 0 (to 09:30 UTC) and day 2 (from 08:00 UTC): a 46.5 h gap, day 1 empty.
        // The photo at 32.75 h is 23.25 h from both, so it is outside the 12 h rule.
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 1, perDay: 4)
            + Support.stay("rome-b", at: .rome, days: start + 2..<start + 3, perDay: 4)
            + [Support.photo("ghost", day: start, hour: 32.75)]
        let result = Support.detectTrips(photos)
        XCTAssertEqual(result.candidates.count, 1)
        XCTAssertEqual(result.candidates.first?.assetIds.count, 8)
        XCTAssertFalse(result.candidates.first?.assetIds.contains("ghost") ?? true)
    }

    func testSevenAwayPhotosAreNotATrip() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome-a", at: .rome, days: start..<start + 1, perDay: 4)
            + Support.stay("rome-b", at: .rome, days: start + 1..<start + 2, perDay: 3)
        XCTAssertTrue(Support.detectTrips(photos).candidates.isEmpty)
    }

    func testEightAwayPhotosAreATrip() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 2, perDay: 4)
        XCTAssertEqual(Support.detectTrips(photos).candidates.count, 1)
    }

    func testSingleDayAwayIsNotATrip() {
        let photos = Support.homeHistory(before: start) + Support.stay("day", at: .rome, days: start..<start + 1, perDay: 10)
        XCTAssertTrue(Support.detectTrips(photos).candidates.isEmpty)
    }

    // MARK: - Photos without location

    func testLocationlessPhotoInsideTheSpanJoinsTheTrip() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + [Support.photo("no-gps-inside", day: start + 1, hour: 11)]
        let trip = Support.detectTrips(photos).candidates.first
        XCTAssertEqual(trip?.assetIds.count, 13)
        XCTAssertTrue(trip?.assetIds.contains("no-gps-inside") ?? false)
    }

    func testLocationlessPhotoOutsideTheSpanStaysOut() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + [Support.photo("no-gps-after", day: start + 10, hour: 11)]
        let trip = Support.detectTrips(photos).candidates.first
        XCTAssertEqual(trip?.assetIds.count, 12)
        XCTAssertFalse(trip?.assetIds.contains("no-gps-after") ?? true)
    }

    // MARK: - Destinations and titles

    func testFlorenceAndPisaMergeIntoOneDestination() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("florence", at: .florence, days: start..<start + 3, perDay: 4)
            + Support.stay("pisa", at: .pisa, days: start + 3..<start + 4, perDay: 4)
        let found = Support.detectTrips(photos).candidates
        XCTAssertEqual(found.count, 1)
        XCTAssertTrue(found.first?.title.hasPrefix("Florence, ") ?? false, found.first?.title ?? "")
    }

    func testRomeAndVeniceNameTwoCitiesInOneCountry() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("venice", at: .venice, days: start + 3..<start + 5, perDay: 4)
        XCTAssertTrue(Support.detectTrips(photos).candidates.first?.title.hasPrefix("Rome & Venice, ") ?? false)
    }

    func testThirdCityInTheSameCountryNamesTheCountry() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("venice", at: .venice, days: start + 3..<start + 5, perDay: 4)
            + Support.stay("naples", at: .naples, days: start + 5..<start + 7, perDay: 4)
        XCTAssertTrue(Support.detectTrips(photos).candidates.first?.title.hasPrefix("Italy, ") ?? false)
    }

    func testTwoCountriesNameBoth() {
        let photos = Support.homeHistory(before: start)
            + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
            + Support.stay("paris", at: .paris, days: start + 3..<start + 5, perDay: 4)
        XCTAssertTrue(Support.detectTrips(photos).candidates.first?.title.hasPrefix("Italy & France, ") ?? false)
    }

    func testSpanAcrossTwoMonthsShowsBothMonths() {
        let may = Support.day(2024, 5, 28)
        let photos = Support.homeHistory(before: may) + Support.stay("rome", at: .rome, days: may..<may + 7, perDay: 2)
        let title = Support.detectTrips(photos).candidates.first?.title ?? ""
        XCTAssertTrue(title.contains("May 28"), title)
        XCTAssertTrue(title.contains("Jun 3"), title)
    }

    func testGermanLocaleNamesTheMonthInGerman() {
        let may = Support.day(2024, 5, 10)
        let photos = Support.homeHistory(before: may) + Support.stay("rome", at: .rome, days: may..<may + 6, perDay: 2)
        let title = Support.detectTrips(photos, locale: Support.german).candidates.first?.title ?? ""
        XCTAssertTrue(title.contains("Mai"), title)
    }

    // MARK: - Keys

    func testTripKeyIsStableWhenPhotosAreAdded() {
        let base = Support.homeHistory(before: start) + Support.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
        let first = Support.detectTrips(base).candidates.first?.key
        let extra = Support.photo("extra", day: start + 1, hour: 12, at: .rome)
        let second = Support.detectTrips(base + [extra]).candidates.first?.key
        XCTAssertNotNil(first)
        XCTAssertTrue(first?.hasPrefix("trip.") ?? false)
        XCTAssertEqual(first, second)
    }

    // MARK: - Performance

    /// Catches a quadratic regression. Debug builds on shared CI runners measured 0.6 s;
    /// the 0.5 s product target is for a Release build on a device.
    func testHundredThousandPhotosRunUnderTwoSeconds() {
        // 400 days of 250 photos. Each day stays at one spot, so no speed outliers.
        let photos = (0..<400).flatMap { d -> [PhotoPoint] in
            let spot = d % 20 < 15 ? TestSpot.berlin : TestSpot.rome
            let base = Support.day(2024, 1, 1) + d
            let dayStart = Double(base) * 86400
            return (0..<250).map { i in
                let latitude: Double = spot.latitude + Double(i % 7) * 0.0005
                let coordinate = PhotoCoordinate(latitude: latitude, longitude: spot.longitude, horizontalAccuracy: 10)
                let date = Date(timeIntervalSince1970: dayStart + Double(i) * 300)
                return PhotoPoint(id: "p\(d)-\(i)", date: date, coordinate: coordinate, burstId: nil)
            }
        }
        XCTAssertEqual(photos.count, 100_000)
        var best = Double.infinity
        for _ in 0..<3 {
            let started = ContinuousClock.now
            _ = Support.detectTrips(photos)
            best = min(best, Support.seconds(ContinuousClock.now - started))
        }
        print("PERF TripDetector 100,000 photos, best of 3: \(best) s")
        XCTAssertLessThan(best, 2.0 * PerformanceLimit.hostScale)
    }
}
