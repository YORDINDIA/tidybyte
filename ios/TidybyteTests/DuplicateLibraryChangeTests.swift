import Photos
import XCTest
@testable import Tidybyte

/// A library change during a Duplicates scan no longer discards the finished
/// scan. The groups are checked against the library before they are published:
/// photos that were deleted or edited since they were scanned drop out, a group
/// left with one photo goes, a lost keeper is replaced, and the selection
/// follows. Restoring a saved scan does not write partial state.
@MainActor
final class DuplicateLibraryChangeTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "DuplicateLibraryChangeTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        // No resumable scan: the restore tests exercise the completed-scan path.
        SavedScanStore.canPersistScan = { false }
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        ScanResults.resetForTesting()
        SavedScanStore.removeAll()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        try await super.tearDown()
    }

    // MARK: - Helpers

    private static let analyzed = Date(timeIntervalSinceReferenceDate: 1_000)
    /// When the saved scans below finished: after `analyzed`, before `edited`.
    private static let scanFinished = Date(timeIntervalSinceReferenceDate: 1_500)
    private static let edited = Date(timeIntervalSinceReferenceDate: 2_000)

    private func asset(
        _ id: String,
        side: Int = 100,
        modified: Date = DuplicateLibraryChangeTests.analyzed,
        local: Bool = true
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 500),
            modificationDate: modified,
            pixelWidth: side,
            pixelHeight: side,
            duration: 0,
            fileSize: 1_000,
            filename: "\(id).jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: local
        )
    }

    private func group(_ id: String, _ assets: [AssetSummary], best: String, type: DuplicateType = .exact) -> DuplicateGroup {
        DuplicateGroup(id: id, assets: assets, bestAssetId: best, type: type)
    }

    /// The library as it is after the change: it answers for the photos it has.
    private func library(_ assets: [AssetSummary]) -> @MainActor ([String]) async -> [String: AssetSummary] {
        let byId = Dictionary(uniqueKeysWithValues: assets.map { ($0.id, $0) })
        return { ids in byId.filter { ids.contains($0.key) } }
    }

    /// A model at the end of a scan that ran across a library change.
    private func finishedScan(
        exact: [DuplicateGroup] = [],
        visual: [DuplicateGroup] = [],
        library present: [AssetSummary]
    ) -> DuplicateFinderViewModel {
        let model = DuplicateFinderViewModel(loadCurrentAssets: library(present))
        model.scanState = .scanning(1)
        model.exactGroups = exact
        model.visualGroups = visual
        return model
    }

    private func ids(_ groups: [DuplicateGroup]) -> [[String]] {
        groups.map { $0.assets.map(\.id) }
    }

    // MARK: - finishScan

    func testAChangedLibraryKeepsTheGroupsAndTheScanCompletes() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = finishedScan(
            exact: [group("e", [a, b], best: "a")],
            visual: [group("v", [c, d], best: "c", type: .visual)],
            library: [a, b, c, d]
        )
        let epoch = ScanResults.epoch
        ScanResults.invalidate()
        ScanResults.invalidate()

        await model.reconcileAfterLibraryChange()
        // False: the library moved on since the scan started.
        XCTAssertFalse(model.finishScan(epoch: epoch))

        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.exactGroups.map(\.id), ["e"])
        XCTAssertEqual(model.visualGroups.map(\.id), ["v"])
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(ids(model.visualGroups), [["c", "d"]])
        XCTAssertEqual(model.exactGroups.map(\.bestAssetId), ["a"])
        XCTAssertEqual(model.visualGroups.map(\.bestAssetId), ["c"])
    }

    func testFinishScanNeverDiscardsAndReportsWhetherTheLibraryMoved() {
        let a = asset("a"), b = asset("b")
        for changes in 0...3 {
            let model = finishedScan(exact: [group("e", [a, b], best: "a")], library: [a, b])
            let epoch = ScanResults.epoch
            for _ in 0..<changes { ScanResults.invalidate() }
            XCTAssertEqual(model.finishScan(epoch: epoch), changes == 0)
            XCTAssertEqual(model.scanState, .completed)
            XCTAssertEqual(model.exactGroups.map(\.id), ["e"])
        }
    }

    func testNoGroupsMeansNoLookupAndTheScanStillCompletes() async {
        var lookups = 0
        let model = DuplicateFinderViewModel(loadCurrentAssets: { _ in
            lookups += 1
            return [:]
        })
        model.scanState = .scanning(1)
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(lookups, 0)
        XCTAssertEqual(model.finishScan(epoch: ScanResults.epoch), true)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertTrue(model.exactGroups.isEmpty)
    }

    func testTheLookupAsksOncePerPhotoAcrossBothLists() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let byId = ["a": a, "b": b, "c": c]
        var requests: [[String]] = []
        let model = DuplicateFinderViewModel(loadCurrentAssets: { ids in
            requests.append(ids)
            return byId.filter { ids.contains($0.key) }
        })
        model.scanState = .scanning(1)
        model.exactGroups = [group("e", [a, b], best: "a")]
        model.visualGroups = [group("v", [b, c], best: "b", type: .visual)]
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(Set(requests.first ?? []), ["a", "b", "c"])
        XCTAssertEqual(requests.first?.count, 3)
    }

    // MARK: - Deleted photos

    func testADeletedPhotoLeavesItsGroupAndAKeeperThatSurvivesStays() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [a, b])
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(model.exactGroups.map(\.bestAssetId), ["a"])
    }

    func testADeletedKeeperIsReplacedByTheBestOfTheSurvivors() async {
        // The same rule a fresh scan applies: the larger picture wins, then the id.
        let a = asset("a", side: 300), b = asset("b", side: 200), c = asset("c", side: 100)
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [b, c])
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["b", "c"]])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
        XCTAssertEqual(
            model.exactGroups.first?.bestAssetId,
            BestAssetSelector.bestByMetadata(from: [b, c])?.id
        )
    }

    func testAKeeperTieIsBrokenByTheSmallestId() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [c, b])
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
    }

    // MARK: - Groups below two

    func testAGroupLeftWithOnePhotoIsDroppedAndOthersStay() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d"), e = asset("e")
        let model = finishedScan(
            exact: [group("small", [a, b], best: "a"), group("big", [c, d, e], best: "c")],
            library: [a, c, d, e]
        )
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(model.exactGroups.map(\.id), ["big"])
        XCTAssertEqual(ids(model.exactGroups), [["c", "d", "e"]])
        XCTAssertEqual(model.sortedGroups.map(\.id), ["big"])
    }

    func testEveryPhotoDeletedLeavesAnEmptyCompletedScan() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = finishedScan(
            exact: [group("e", [a, b], best: "a")],
            visual: [group("v", [c, d], best: "c", type: .visual)],
            library: []
        )
        let epoch = ScanResults.epoch
        ScanResults.invalidate()
        await model.reconcileAfterLibraryChange()
        model.finishScan(epoch: epoch)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertTrue(model.visualGroups.isEmpty)
        XCTAssertEqual(model.totalDuplicateCount, 0)
    }

    func testBothListsAreReconciledAndAVisualGroupNeverTakesAnExactGroupsPhoto() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d"), e = asset("e")
        // The scan already took the exact group's photos out of the visual group
        // (DUP-07). The change deletes b and d.
        let model = finishedScan(
            exact: [group("e", [a, b, c], best: "a")],
            visual: [group("v", [d, e, asset("f")], best: "d", type: .visual)],
            library: [a, c, e, asset("f")]
        )
        model.scanType = .all
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "c"]])
        XCTAssertEqual(ids(model.visualGroups), [["e", "f"]])
        XCTAssertEqual(model.visualGroups.first?.bestAssetId, "e")
        let claimed = Set(model.exactGroups.flatMap { $0.assets.map(\.id) })
        XCTAssertTrue(model.visualGroups.allSatisfy { group in group.assets.allSatisfy { !claimed.contains($0.id) } })
        XCTAssertEqual(model.sortedGroups.map(\.id), ["e", "v"])
    }

    // MARK: - Edited photos

    func testAPhotoEditedInPlaceIsNoLongerAnExactCopy() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let editedC = asset("c", modified: Self.edited)
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [a, b, editedC])
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
    }

    func testAnEditedKeeperIsReplaced() async {
        let a = asset("a", side: 300), b = asset("b", side: 200), c = asset("c", side: 100)
        let editedA = asset("a", side: 300, modified: Self.edited)
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [editedA, b, c])
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["b", "c"]])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
    }

    func testAnEditedPhotoSplitsAPairOfVisualMatches() async {
        let a = asset("a"), b = asset("b")
        let model = finishedScan(
            visual: [group("v", [a, b], best: "a", type: .visual)],
            library: [a, asset("b", modified: Self.edited)]
        )
        await model.reconcileAfterLibraryChange()
        XCTAssertTrue(model.visualGroups.isEmpty)
    }

    func testAPhotoWithNoModificationDateOnEitherSideIsKept() {
        let noDate = AssetSummary(
            id: "n", mediaType: .photo, creationDate: nil, modificationDate: nil, pixelWidth: 10, pixelHeight: 10,
            duration: 0, fileSize: 1, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
        let kept = DuplicateFinderViewModel.keepingUnchanged(
            [group("g", [noDate, asset("m")], best: "n")],
            current: ["n": noDate, "m": asset("m")],
            absentIsGone: true
        )
        XCTAssertEqual(ids(kept), [["n", "m"]])
    }

    // MARK: - Library access

    func testWithoutFullAccessAMissingPhotoIsKeptButAnEditedOneIsStillDropped() async {
        SavedScanStore.canTrustLibrary = { false }
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = finishedScan(
            exact: [group("e", [a, b, c], best: "a")],
            visual: [group("v", [c, d], best: "c", type: .visual)],
            // Limited access shows part of the library: b and d are not in it.
            library: [a, asset("c", modified: Self.edited)]
        )
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertTrue(model.visualGroups.isEmpty)
    }

    func testWithAccessDeniedAnEmptyLookupDoesNotWipeTheScan() async {
        SavedScanStore.canTrustLibrary = { false }
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = finishedScan(
            exact: [group("e", [a, b], best: "a")],
            visual: [group("v", [c, d], best: "c", type: .visual)],
            library: []
        )
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(ids(model.visualGroups), [["c", "d"]])
    }

    func testAccessLostDuringTheLookupIsHonouredBecauseItIsReadAfterwards() async {
        let a = asset("a"), b = asset("b")
        let model = DuplicateFinderViewModel(loadCurrentAssets: { _ in
            SavedScanStore.canTrustLibrary = { false }
            return [:]
        })
        model.scanState = .scanning(1)
        model.exactGroups = [group("e", [a, b], best: "a")]
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
    }

    // MARK: - Cancel

    func testALookupThatEndsAfterCancelChangesNothing() async {
        let a = asset("a"), b = asset("b")
        var model: DuplicateFinderViewModel!
        model = DuplicateFinderViewModel(loadCurrentAssets: { _ in
            // The user cancels while the library is read.
            model.scanState = .idle
            return [:]
        })
        model.scanState = .scanning(1)
        model.exactGroups = [group("e", [a, b], best: "a")]
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(model.scanState, .idle)
    }

    func testACancelledTaskChangesNothing() async {
        let a = asset("a"), b = asset("b")
        let model = finishedScan(exact: [group("e", [a, b], best: "a")], library: [])
        await Task { @MainActor in
            withUnsafeCurrentTask { $0?.cancel() }
            await model.reconcileAfterLibraryChange()
        }.value
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
    }

    // MARK: - Selection

    func testTheSelectionKeepsOnlyPhotosThatSurviveAndNeverTheKeeper() async {
        let a = asset("a", side: 300), b = asset("b", side: 200), c = asset("c", side: 100), d = asset("d")
        let model = finishedScan(
            exact: [group("e", [a, b, c], best: "a"), group("gone", [d, asset("x")], best: "d")],
            library: [b, c]
        )
        // a (the keeper) is deleted, so b becomes the keeper while it is checked.
        model.selectedForDeletion = ["b", "c", "d", "unlisted"]
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
        XCTAssertEqual(model.selectedForDeletion, ["c"])
    }

    func testAnUntouchedSelectionIsKept() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [a, b, c])
        model.selectedForDeletion = ["b", "c"]
        await model.reconcileAfterLibraryChange()
        XCTAssertEqual(model.selectedForDeletion, ["b", "c"])
    }

    // MARK: - Badge

    func testAScanThatStartedBeforeAChangeCannotRecordItsCountButTheReconciledListCan() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = finishedScan(exact: [group("e", [a, b, c], best: "a")], library: [a, b])
        let start = ScanResults.captureStart(for: .duplicates)
        ScanResults.invalidate()
        await model.reconcileAfterLibraryChange()
        model.finishScan(epoch: start.epoch)
        ScanResults.record(count: 99, from: start)
        XCTAssertNil(ScanResults.counts[.duplicates])
        // What `scan` records after a reconcile: the list on screen.
        ScanResults.record(.duplicates, count: model.totalDuplicateCount)
        XCTAssertEqual(ScanResults.counts[.duplicates], 1)
        // A later library change keeps the count of a list that was checked.
        ScanResults.invalidate()
        XCTAssertEqual(ScanResults.counts[.duplicates], 1)
    }

    // MARK: - Pending prune

    func testALibraryChangeDuringAScanDoesNotPruneTheGroupsBeingPublished() async {
        let a = asset("a"), b = asset("b")
        let model = finishedScan(exact: [group("e", [a, b], best: "a")], library: [a, b])
        await model.pruneDeleted(authorization: .authorized)
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(model.scanState, .scanning(1))
    }

    // MARK: - Checkpoint total

    func testTheExactCheckpointTotalCountsTheListItsCursorIndexes() {
        let assets = [
            asset("a"), asset("b"),
            asset("c", local: false), // iCloud only: never hashed
            asset("d", side: 200)     // alone in its size: never hashed
        ]
        XCTAssertEqual(DuplicateDetectionService.exactScanCount(of: assets), 2)
        XCTAssertEqual(DuplicateDetectionService.exactScanCount(of: []), 0)
        // The count is the length of the flattened list the scan walks.
        let local = DuplicateDetectionService.splitByLocalAvailability(assets).candidates
        XCTAssertEqual(
            DuplicateDetectionService.exactScanCount(of: assets),
            DuplicateDetectionService.exactHashCandidates(local).flatMap { $0 }.count
        )
    }

    // MARK: - Restoring a saved scan

    private func savedScan(
        exact: [DuplicateFinderViewModel.SavedGroup],
        visual: [DuplicateFinderViewModel.SavedGroup]
    ) -> DuplicateFinderViewModel.SavedScan {
        DuplicateFinderViewModel.SavedScan(
            scannedAt: Self.scanFinished, scanType: .all,
            exactGroups: exact, visualGroups: visual, skippedICloudCount: 2
        )
    }

    private func savedAt(_ name: String) async -> Date? {
        if name.hasSuffix(".selection") {
            let picks = await SavedScanStore.load([String].self, name: name)
            return picks?.savedAt
        }
        let scan = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: name)
        return scan?.savedAt
    }

    func testRestoringAnUnchangedScanRewritesNeitherTheScanNorThePicks() async {
        let name = DuplicateFinderViewModel.savedName
        let live = ["a", "b", "c", "d"].map { asset($0) }
        SavedScanStore.save(savedScan(
            exact: [.init(id: "e", assetIds: ["a", "b"], bestAssetId: "a")],
            visual: [.init(id: "v", assetIds: ["c", "d"], bestAssetId: "c")]
        ), name: name)
        SavedScanStore.saveSelection(["b"], name: name)
        let scanBefore = await savedAt(name)
        let picksBefore = await savedAt("\(name).selection")
        XCTAssertNotNil(scanBefore)
        XCTAssertNotNil(picksBefore)

        let model = DuplicateFinderViewModel()
        await model.restoreSavedScan(loadSummaries: library(live))

        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(ids(model.visualGroups), [["c", "d"]])
        XCTAssertEqual(model.selectedForDeletion, ["b"])
        let scanAfter = await savedAt(name)
        let picksAfter = await savedAt("\(name).selection")
        XCTAssertEqual(scanAfter, scanBefore)
        XCTAssertEqual(picksAfter, picksBefore)
    }

    func testRestoringAScanThatLostPhotosSavesOneCompleteScan() async {
        let name = DuplicateFinderViewModel.savedName
        // b and d are gone, so both lists shrink: the exact group vanishes and
        // the visual group does too, but a third group is untouched.
        let live = ["a", "c", "e", "f"].map { asset($0) }
        SavedScanStore.save(savedScan(
            exact: [
                .init(id: "e1", assetIds: ["a", "b"], bestAssetId: "a"),
                .init(id: "e2", assetIds: ["e", "f"], bestAssetId: "e")
            ],
            visual: [.init(id: "v", assetIds: ["c", "d"], bestAssetId: "c")]
        ), name: name)
        SavedScanStore.saveSelection(["b", "f", "unlisted"], name: name)

        let model = DuplicateFinderViewModel()
        await model.restoreSavedScan(loadSummaries: library(live))

        XCTAssertEqual(model.exactGroups.map(\.id), ["e2"])
        XCTAssertTrue(model.visualGroups.isEmpty)
        XCTAssertEqual(model.selectedForDeletion, ["f"])
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: name)
        XCTAssertEqual(saved?.payload.exactGroups.map(\.id), ["e2"])
        XCTAssertEqual(saved?.payload.exactGroups.first?.assetIds, ["e", "f"])
        XCTAssertEqual(saved?.payload.visualGroups, [])
        XCTAssertEqual(saved?.payload.skippedICloudCount, 2)
        XCTAssertEqual(saved?.payload.scannedAt, Self.scanFinished)
        let picks = await SavedScanStore.selection(name: name)
        XCTAssertEqual(picks, ["f"])
    }

    func testRestoringKeepsBothListsWhenOnlyTheExactListChanged() async {
        let name = DuplicateFinderViewModel.savedName
        // The exact group loses b and vanishes; the visual list is untouched and
        // must still be in the file next to the new, shorter exact list.
        let live = ["a", "c", "d"].map { asset($0) }
        SavedScanStore.save(savedScan(
            exact: [.init(id: "e", assetIds: ["a", "b"], bestAssetId: "a")],
            visual: [.init(id: "v", assetIds: ["c", "d"], bestAssetId: "c")]
        ), name: name)

        let model = DuplicateFinderViewModel()
        await model.restoreSavedScan(loadSummaries: library(live))

        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertEqual(ids(model.visualGroups), [["c", "d"]])
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: name)
        XCTAssertEqual(saved?.payload.exactGroups, [])
        XCTAssertEqual(
            saved?.payload.visualGroups,
            [DuplicateFinderViewModel.SavedGroup(id: "v", assetIds: ["c", "d"], bestAssetId: "c")]
        )
    }

    func testRestoringAGroupThatListsAPhotoTwiceCountsItOnceAndSavesTheFixedFile() async {
        let name = DuplicateFinderViewModel.savedName
        let live = ["a", "b", "c"].map { asset($0) }
        // A file from an earlier version could list one photo twice, which counted
        // it twice in the duplicates and in the bytes selected.
        SavedScanStore.save(savedScan(
            exact: [.init(id: "e", assetIds: ["a", "b", "b", "c"], bestAssetId: "a")],
            visual: []
        ), name: name)

        let model = DuplicateFinderViewModel()
        await model.restoreSavedScan(loadSummaries: library(live))

        XCTAssertEqual(ids(model.exactGroups), [["a", "b", "c"]])
        XCTAssertEqual(model.totalDuplicateCount, 2)
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: name)
        XCTAssertEqual(saved?.payload.exactGroups.first?.assetIds, ["a", "b", "c"])
    }
}
