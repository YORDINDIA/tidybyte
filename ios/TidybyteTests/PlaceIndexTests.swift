import XCTest
@testable import Tidybyte

final class PlaceIndexTests: XCTestCase {
    private var real: PlaceIndex { PlaceTestFixtures.realIndex }
    private var fixture: PlaceIndex { PlaceTestFixtures.fixtureIndex }

    private func fixtureBytes() throws -> Data {
        try Data(contentsOf: PlaceTestFixtures.fixtureURL)
    }

    func testParisCentreResolvesToParis() {
        let place = real.nearest(to: 48.8534, longitude: 2.3488)
        XCTAssertEqual(place?.name, "Paris")
        XCTAssertEqual(place?.countryCode, "FR")
    }

    func testShibuyaResolvesToTokyoBecausePPLXRowsAreDropped() {
        XCTAssertEqual(real.nearest(to: 35.6595, longitude: 139.7005)?.name, "Tokyo")
    }

    func testBrooklynWinsAtFiveKmPerDecade() {
        XCTAssertEqual(real.nearest(to: 40.656, longitude: -73.972, kmPerDecade: 5)?.name, "Brooklyn")
    }

    func testNewYorkCityWinsAtFifteenKmPerDecade() {
        XCTAssertEqual(real.nearest(to: 40.656, longitude: -73.972, kmPerDecade: 15)?.name, "New York City")
    }

    func testVernazzaWinsAtFiveKmPerDecade() {
        // Margin over La Spezia is 0.42 points.
        XCTAssertEqual(real.nearest(to: 44.13501, longitude: 9.68346, kmPerDecade: 5)?.name, "Vernazza")
    }

    func testVernazzaFlipsToLaSpeziaAtSixKmPerDecade() {
        XCTAssertEqual(real.nearest(to: 44.13501, longitude: 9.68346, kmPerDecade: 6)?.name, "La Spezia")
    }

    func testBanffIsPresent() {
        XCTAssertEqual(real.nearest(to: 51.17622, longitude: -115.56982)?.name, "Banff")
    }

    func testTaveuniHasNoPlaceWithinFiftyKm() {
        XCTAssertNil(real.nearest(to: -16.85, longitude: 179.97))
    }

    func testLongyearbyenResolvesToItself() {
        XCTAssertEqual(real.nearest(to: 78.22334, longitude: 15.64689)?.name, "Longyearbyen")
    }

    func testPoleOnRealDataReturnsNilWithoutCrashing() {
        XCTAssertNil(real.nearest(to: 90, longitude: 0))
    }

    func testEveryTimeZoneInTheIndexResolves() {
        for identifier in real.timeZoneIdentifiers {
            XCTAssertNotNil(TimeZone(identifier: identifier), identifier)
        }
    }

    func testFixturePlaceAt49_99KmIsIncluded() {
        // Edge Near is 49.99 km north of the origin.
        XCTAssertEqual(fixture.nearest(to: 0, longitude: 0)?.name, "Edge Near")
    }

    func testFixturePlaceAt50_22KmIsExcluded() {
        // Edge Far is 50.22 km north of (10, 10).
        XCTAssertNil(fixture.nearest(to: 10, longitude: 10))
    }

    func testZeroPopulationTieGoesToTheNearerPlace() {
        // Zero Pop (2 km) and Small Pop (3 km) both floor to 500. The nearer one wins.
        XCTAssertEqual(fixture.nearest(to: 20, longitude: 20)?.name, "Zero Pop")
    }

    func testAntimeridianWrapFindsPlaceAcrossTheDateLine() {
        XCTAssertEqual(fixture.nearest(to: 0, longitude: -179.99)?.name, "Date Line")
    }

    func testFixturePoleFindsPolarPostAt44Km() {
        XCTAssertEqual(fixture.nearest(to: 90, longitude: 0)?.name, "Polar Post")
    }

    func testBadMagicThrows() throws {
        var bytes = try fixtureBytes()
        bytes.replaceSubrange(0..<4, with: Array("XXXX".utf8))
        XCTAssertThrowsError(try PlaceIndex(data: bytes)) {
            XCTAssertEqual($0 as? PlaceIndexError, .badMagic)
        }
    }

    func testBadMagicFromFileThrows() throws {
        var bytes = try fixtureBytes()
        bytes.replaceSubrange(0..<4, with: Array("XXXX".utf8))
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("tbpl-\(UUID().uuidString).bin")
        try bytes.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        XCTAssertThrowsError(try PlaceIndex(fileURL: url)) {
            XCTAssertEqual($0 as? PlaceIndexError, .badMagic)
        }
    }

    func testUnsupportedVersionThrows() throws {
        var bytes = try fixtureBytes()
        withUnsafeBytes(of: UInt32(2).littleEndian) { bytes.replaceSubrange(4..<8, with: $0) }
        XCTAssertThrowsError(try PlaceIndex(data: bytes)) {
            XCTAssertEqual($0 as? PlaceIndexError, .unsupportedVersion(2))
        }
    }

    func testTruncatedFileThrows() throws {
        let bytes = try fixtureBytes()
        XCTAssertThrowsError(try PlaceIndex(data: Data(bytes.prefix(bytes.count - 100)))) {
            XCTAssertTrue($0 is PlaceIndexError)
        }
    }

    func testMissingFileThrowsUnreadable() {
        let url = URL(fileURLWithPath: "/nonexistent-\(UUID().uuidString).bin")
        XCTAssertThrowsError(try PlaceIndex(fileURL: url)) {
            XCTAssertEqual($0 as? PlaceIndexError, .unreadable)
        }
    }

    func testTenThousandNearestQueriesRunUnderOneHundredMilliseconds() {
        var seed: UInt64 = 42
        func next() -> Double {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Double(seed >> 11) / Double(UInt64(1) << 53)
        }
        let queries = (0..<10_000).map { _ in (next() * 160 - 80, next() * 360 - 180) }
        let index = real
        var best = Double.infinity
        for _ in 0..<3 {
            let started = ContinuousClock.now
            for (latitude, longitude) in queries { _ = index.nearest(to: latitude, longitude: longitude) }
            best = min(best, PlaceTestFixtures.seconds(ContinuousClock.now - started))
        }
        print("PERF PlaceIndex 10,000 nearest queries, best of 3: \(best) s")
        XCTAssertLessThan(best, 0.1 * PerformanceLimit.hostScale)
    }
}
