import os
import XCTest
@testable import Tidybyte

/// The Duplicates screen lists the groups found so far while the scan runs.
/// The service reports them at most once a second; the view model merges and
/// sorts them like the finished list. None of it is the result.
@MainActor
final class DuplicateLiveResultsTests: XCTestCase {
    private func liveAsset(_ id: String, fileSize: Int64 = 1_000) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 1_000),
            modificationDate: Date(timeIntervalSinceReferenceDate: 1_000),
            pixelWidth: 100,
            pixelHeight: 100,
            duration: 0,
            fileSize: fileSize,
            filename: "\(id).jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    private func group(_ id: String, _ ids: [String], type: DuplicateType) -> DuplicateGroup {
        DuplicateGroup(id: id, assets: ids.map { liveAsset($0) }, bestAssetId: ids[0], type: type)
    }

    func testLiveListShowsExactGroupsFirstAndDropsPhotosAnExactGroupClaims() {
        let exact = [group("e", ["a", "b"], type: .exact)]
        let visual = [
            group("v1", ["b", "c"], type: .visual),
            group("v2", ["c", "d", "e"], type: .visual)
        ]
        let list = DuplicateFinderViewModel.liveList(exact: exact, visual: visual, order: .mostItems)
        // v1 shrinks to one photo and goes, as it does in the finished list.
        XCTAssertEqual(list.map(\.id), ["e", "v2"])
        XCTAssertEqual(list.map(\.type), [.exact, .visual])
    }

    func testLiveListSortsEachTypeAndKeepsExactBeforeVisual() {
        let exact = [group("small", ["a", "b"], type: .exact), group("big", ["c", "d", "e"], type: .exact)]
        let visual = [group("vsmall", ["f", "g"], type: .visual), group("vbig", ["h", "i", "j", "k"], type: .visual)]
        let list = DuplicateFinderViewModel.liveList(exact: exact, visual: visual, order: .mostItems)
        XCTAssertEqual(list.map(\.id), ["big", "small", "vbig", "vsmall"])
    }

    func testLiveListOfNothingIsEmpty() {
        XCTAssertTrue(DuplicateFinderViewModel.liveList(exact: [], visual: [], order: .mostItems).isEmpty)
    }

    func testLiveGroupsStartEmptyAndAreNotTheResult() {
        let viewModel = DuplicateFinderViewModel()
        XCTAssertTrue(viewModel.liveGroups.isEmpty)
        XCTAssertFalse(viewModel.isScanning)
        viewModel.scanState = .scanning(0.4)
        XCTAssertTrue(viewModel.isScanning)
        XCTAssertTrue(viewModel.liveGroups.isEmpty)
        XCTAssertTrue(viewModel.exactGroups.isEmpty)
        XCTAssertTrue(viewModel.visualGroups.isEmpty)
        viewModel.scanState = .completed
        XCTAssertFalse(viewModel.isScanning)
    }

    func testExactScanReportsFoundGroupsOncePerSecondNotOncePerGroup() async {
        // Four pairs, each hashing to its own digest. All four are found well
        // inside one second, so the throttle lets the first report through only.
        let ids = ["a", "b", "c", "d", "e", "f", "g", "h"]
        let digests = ["a": "1", "b": "1", "c": "2", "d": "2", "e": "3", "f": "3", "g": "4", "h": "4"]
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let reports = OSAllocatedUnfairLock(initialState: [[DuplicateGroup]]())
        let result = await service.scanExact(
            assets: ids.map { liveAsset($0) },
            resume: nil,
            resolve: { requested in Dictionary(uniqueKeysWithValues: requested.map { ($0, $0) }) },
            hash: { id in digests[id] },
            isOnDevice: { _ in true },
            progress: { _ in },
            checkpoint: { _, _ in },
            groupsFound: { groups in reports.withLock { $0.append(groups) } }
        )
        let seen = reports.withLock { $0 }
        XCTAssertEqual(result.groups.count, 4)
        XCTAssertGreaterThanOrEqual(seen.count, 1)
        XCTAssertLessThan(seen.count, 4)
        // The first report is the first pair, as soon as its second photo hashed.
        XCTAssertEqual(seen.first?.map { $0.assets.map(\.id) }, [["a", "b"]])
        XCTAssertEqual(seen.first?.map(\.type), [.exact])
    }

    func testExactScanReportsNothingWhenNoGroupForms() async {
        let ids = ["a", "b", "c"]
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let reports = OSAllocatedUnfairLock(initialState: 0)
        let result = await service.scanExact(
            assets: ids.map { liveAsset($0) },
            resume: nil,
            resolve: { requested in Dictionary(uniqueKeysWithValues: requested.map { ($0, $0) }) },
            hash: { id in id },
            isOnDevice: { _ in true },
            progress: { _ in },
            checkpoint: { _, _ in },
            groupsFound: { _ in reports.withLock { $0 += 1 } }
        )
        XCTAssertTrue(result.groups.isEmpty)
        XCTAssertEqual(reports.withLock { $0 }, 0)
    }

    func testResumedExactScanReportsTheGroupsOfTheEarlierRunAtOnce() async {
        let ids = ["a", "b", "c"]
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let reports = OSAllocatedUnfairLock(initialState: [[DuplicateGroup]]())
        // Dated as `liveAsset` dates its photos: a hash is reused only for a photo
        // that was not modified since it was hashed.
        let saved = ExactDuplicateCheckpoint(
            cursor: 2, hashGroups: ["A": ["a", "b"]], skippedCount: 0, modified: ["a": 1_000, "b": 1_000]
        )
        let result = await service.scanExact(
            assets: ids.map { liveAsset($0) },
            resume: saved,
            resolve: { requested in Dictionary(uniqueKeysWithValues: requested.map { ($0, $0) }) },
            hash: { _ in "C" },
            isOnDevice: { _ in true },
            progress: { _ in },
            checkpoint: { _, _ in },
            groupsFound: { groups in reports.withLock { $0.append(groups) } }
        )
        let seen = reports.withLock { $0 }
        XCTAssertEqual(seen.count, 1)
        XCTAssertEqual(seen.first?.map(\.id), ["A"])
        XCTAssertEqual(result.groups.map(\.id), ["A"])
    }
}
