import Foundation
@testable import Tidybyte

/// A coordinate for test photos.
struct TestSpot: Sendable {
    let latitude: Double
    let longitude: Double

    static let berlin = TestSpot(latitude: 52.52437, longitude: 13.41053)
    static let rome = TestSpot(latitude: 41.89193, longitude: 12.51133)
    static let florence = TestSpot(latitude: 43.77925, longitude: 11.24626)
    static let pisa = TestSpot(latitude: 43.70853, longitude: 10.4036)
    static let venice = TestSpot(latitude: 45.43713, longitude: 12.33265)
    static let naples = TestSpot(latitude: 40.85216, longitude: 14.26811)
    static let paris = TestSpot(latitude: 48.85341, longitude: 2.3488)
    static let lisbon = TestSpot(latitude: 38.72509, longitude: -9.1498)
    static let hamburg = TestSpot(latitude: 53.5511, longitude: 9.9937)
}

/// Shared inputs for the Organize tests. Dates are UTC. Test photos sit between
/// 08:00 and 17:00 UTC, so they fall on the same local day in every European zone.
enum PlaceTestFixtures {
    private final class BundleToken {}

    /// The 9-row fixture built from `scripts/places/fixtures`.
    static let fixtureURL: URL = Bundle(for: BundleToken.self).url(forResource: "places-fixture-v1", withExtension: "bin")!

    /// The shipped index. Hosted tests run inside the app, so `Bundle.main` is the app bundle.
    static let realIndex: PlaceIndex = {
        let url = Bundle.main.url(forResource: "places-v1", withExtension: "bin")!
        return try! PlaceIndex(fileURL: url)
    }()

    static let fixtureIndex: PlaceIndex = try! PlaceIndex(fileURL: fixtureURL)

    static let calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()

    static let english = Locale(identifier: "en_US")
    static let german = Locale(identifier: "de_DE")

    /// Local day number of a Gregorian date.
    static func day(_ year: Int, _ month: Int, _ dayOfMonth: Int) -> Int {
        LocalDay.number(year: year, month: month, day: dayOfMonth)
    }

    static func photo(_ id: String, day: Int, hour: Double, at spot: TestSpot? = nil, burst: String? = nil) -> PhotoPoint {
        PhotoPoint(
            id: id,
            date: Date(timeIntervalSince1970: Double(day) * 86400 + hour * 3600),
            coordinate: spot.map { PhotoCoordinate(latitude: $0.latitude, longitude: $0.longitude, horizontalAccuracy: 10) },
            burstId: burst)
    }

    /// `perDay` photos at `spot` on each day in `days`, from 08:00 UTC, half an hour apart.
    static func stay(_ tag: String, at spot: TestSpot, days: Range<Int>, perDay: Int) -> [PhotoPoint] {
        days.flatMap { day in
            (0..<perDay).map { i in photo("\(tag)-\(day)-\(i)", day: day, hour: 8 + 0.5 * Double(i), at: spot) }
        }
    }

    /// Two home photos a day in Berlin, for `days` days before `day`.
    static func homeHistory(before day: Int, days: Int = 150) -> [PhotoPoint] {
        stay("home", at: .berlin, days: (day - days)..<day, perDay: 2)
    }

    static func detectTrips(_ photos: [PhotoPoint], locale: Locale = english) -> TripDetection {
        TripDetector.trips(photos: photos, index: realIndex, calendar: calendar, locale: locale)
    }

    static func seconds(_ duration: Duration) -> Double {
        Double(duration.components.seconds) + Double(duration.components.attoseconds) / 1e18
    }
}
