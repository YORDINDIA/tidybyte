import XCTest
@testable import Tidybyte

final class OrganizeCandidateAssemblerTests: XCTestCase {
    private typealias Fixtures = PlaceTestFixtures

    private func listed(_ id: String, at date: Date, modified: Date? = nil) -> OrganizeListedPhoto {
        OrganizeListedPhoto(id: id, creationDate: date, modificationDate: modified,
                            isScreenshot: false, burstIdentifier: nil, location: nil)
    }

    private func listed(_ point: PhotoPoint) -> OrganizeListedPhoto {
        OrganizeListedPhoto(id: point.id, creationDate: point.date, modificationDate: nil,
                            isScreenshot: false, burstIdentifier: point.burstId, location: point.coordinate)
    }

    private func scored(_ id: String, modified: Date?) -> LibraryAnalysisRecord {
        var record = LibraryAnalysisRecord(id: id, modified: modified, pipeline: OrganizeAnalysis.pipelineVersion)
        record.scores = ["meals": 0.9]
        return record
    }

    private func assemble(_ listing: [OrganizeListedPhoto], rows: [String: LibraryAnalysisRecord] = [:],
                          index: PlaceIndex?) -> [OrganizeCandidate] {
        OrganizeCandidateAssembler.candidates(listing: listing, rows: rows, index: index,
                                              calendar: Fixtures.calendar, locale: Fixtures.english)
    }

    // MARK: - Label candidates

    func testOnlyCurrentRowsCountTowardLabelCandidates() {
        let modified = Date(timeIntervalSince1970: 500)
        let listing = (0..<10).map { listed("p\($0)", at: Date(timeIntervalSince1970: Double($0) * 86_400), modified: modified) }
        var rows = Dictionary(uniqueKeysWithValues: listing.map { ($0.id, scored($0.id, modified: modified)) })

        XCTAssertNotNil(assemble(listing, rows: rows, index: nil).first { $0.key == "label.meals" })

        rows["p0"] = scored("p0", modified: Date(timeIntervalSince1970: 1))
        XCTAssertNil(assemble(listing, rows: rows, index: nil).first { $0.key == "label.meals" },
                     "a row for an older modification date does not count")
    }

    // MARK: - Trips

    func testRomeStayBecomesOneTripFromListedPhotos() {
        let start = Fixtures.day(2025, 5, 1)
        let points = Fixtures.homeHistory(before: start) + Fixtures.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
        let listing = points.map(listed).sorted { $0.creationDate > $1.creationDate }

        let trips = assemble(listing, index: Fixtures.realIndex).filter { $0.kind == .trip }
        XCTAssertEqual(trips.count, 1)
        XCTAssertEqual(trips.first?.assetIds.count, 12)
        XCTAssertTrue(trips.first?.title.hasPrefix("Rome") ?? false, trips.first?.title ?? "no trip")
    }

    func testFixtureIndexRunsAndFindsNoTripForHomeOnlyHistory() {
        let listing = Fixtures.homeHistory(before: Fixtures.day(2025, 5, 1)).map(listed)

        XCTAssertTrue(assemble(listing, index: Fixtures.fixtureIndex).allSatisfy { $0.kind != .trip })
    }

    func testMissingPlaceIndexSkipsTripsAndEvents() {
        let start = Fixtures.day(2025, 5, 1)
        let points = Fixtures.homeHistory(before: start) + Fixtures.stay("rome", at: .rome, days: start..<start + 3, perDay: 4)
        let listing = points.map(listed)

        XCTAssertTrue(assemble(listing, index: nil).allSatisfy { $0.kind != .trip && $0.kind != .event })
    }

    func testBundleWithoutThePlaceIndexLoadsNil() {
        XCTAssertNil(OrganizeCandidateAssembler.loadPlaceIndex(bundle: Bundle(for: Self.self)))
    }
}
