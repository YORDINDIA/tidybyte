import XCTest
@testable import Tidybyte

final class OrganizeListingTests: XCTestCase {
    private let modified = Date(timeIntervalSince1970: 500)

    private func photo(_ id: String, modified: Date? = Date(timeIntervalSince1970: 500)) -> OrganizeListedPhoto {
        OrganizeListedPhoto(id: id, creationDate: Date(timeIntervalSince1970: 100), modificationDate: modified,
                            isScreenshot: false, burstIdentifier: nil, location: nil)
    }

    private func row(_ id: String, modified: Date? = Date(timeIntervalSince1970: 500),
                     pipeline: Int = OrganizeAnalysis.pipelineVersion, unavailable: Bool = false) -> LibraryAnalysisRecord {
        var record = LibraryAnalysisRecord(id: id, modified: modified, pipeline: pipeline)
        record.unavailable = unavailable
        return record
    }

    private var photos: [OrganizeListedPhoto] {
        [photo("new"), photo("current"), photo("edited"), photo("oldPipeline"), photo("unavailable")]
    }

    private var rows: [String: LibraryAnalysisRecord] {
        [
            "current": row("current"),
            "edited": row("edited", modified: Date(timeIntervalSince1970: 1)),
            "oldPipeline": row("oldPipeline", pipeline: 0),
            "unavailable": row("unavailable", unavailable: true),
        ]
    }

    func testPendingCoversMissingStaleOldAndUnavailableRows() {
        let pending = OrganizePendingPlanner.pending(photos, rows: rows, pipelineVersion: OrganizeAnalysis.pipelineVersion)
        XCTAssertEqual(pending.map(\.id), ["new", "edited", "oldPipeline", "unavailable"])
    }

    func testStatusCountsEachState() {
        let status = OrganizePendingPlanner.status(photos, rows: rows, pipelineVersion: OrganizeAnalysis.pipelineVersion)
        XCTAssertEqual(status.analyzed, 1)
        XCTAssertEqual(status.onlyInICloud, 1)
        XCTAssertEqual(status.neverAnalyzed, 1)
        XCTAssertEqual(status.changed, 2)
        XCTAssertEqual(status.pending, 4)
        XCTAssertEqual(status.newSinceLastRun, 3)
    }

    func testWindowsTakeOneThousandWhileMoreThanTwoAndAHalfThousandRemain() {
        let big = (0..<2_600).map { photo("p\($0)") }
        XCTAssertEqual(OrganizeAnalysis.windows(of: big).map(\.count), [1_000, 1_600])
        XCTAssertEqual(OrganizeAnalysis.windows(of: Array(big.prefix(2_500))).map(\.count), [2_500])
        XCTAssertEqual(OrganizeAnalysis.windows(of: []).count, 0)
    }

    func testWorkerCountIsHalfTheCoresWithinTwoAndFour() {
        XCTAssertEqual(OrganizeAnalysis.workerCount(activeProcessors: 1), 2)
        XCTAssertEqual(OrganizeAnalysis.workerCount(activeProcessors: 4), 2)
        XCTAssertEqual(OrganizeAnalysis.workerCount(activeProcessors: 8), 4)
        XCTAssertEqual(OrganizeAnalysis.workerCount(activeProcessors: 16), 4)
    }
}
