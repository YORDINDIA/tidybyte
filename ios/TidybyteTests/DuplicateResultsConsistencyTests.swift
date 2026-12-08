import Photos
import XCTest
@testable import Tidybyte

/// A Duplicates result stays true after the scan: a keeper is chosen by one
/// rule wherever a group is rebuilt, a photo edited since leaves its group like
/// a deleted one, and a delete changes only what was deleted, whatever the
/// system prompt answers.
@MainActor
final class DuplicateResultsConsistencyTests: XCTestCase {
    private let savedName = DuplicateFinderViewModel.savedName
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
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "DuplicateResultsConsistencyTests-\(UUID().uuidString)")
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
        modified: Date = DuplicateResultsConsistencyTests.analyzed,
        favorite: Bool = false
    ) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 500), modificationDate: modified,
            pixelWidth: side, pixelHeight: side, duration: 0, fileSize: 1_000, filename: "\(id).jpg",
            isFavorite: favorite, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func group(_ id: String, _ assets: [AssetSummary], best: String, type: DuplicateType = .exact) -> DuplicateGroup {
        DuplicateGroup(id: id, assets: assets, bestAssetId: best, type: type)
    }

    private func ids(_ groups: [DuplicateGroup]) -> [[String]] {
        groups.map { $0.assets.map(\.id) }
    }

    private func makeModel() -> DuplicateFinderViewModel {
        DuplicateFinderViewModel(scanRunner: ScanRunner())
    }

    /// A finished result on screen. The groups are set first, while the state is
    /// still idle, so setting them writes no saved scan.
    private func completedModel(
        exact: [DuplicateGroup] = [], visual: [DuplicateGroup] = []
    ) -> DuplicateFinderViewModel {
        let model = makeModel()
        model.exactGroups = exact
        model.visualGroups = visual
        model.scanState = .completed
        return model
    }

    /// The library as it is now: it answers for the photos it has.
    private func library(_ assets: [AssetSummary]) -> @MainActor ([String]) async -> [String: AssetSummary] {
        let byId = Dictionary(uniqueKeysWithValues: assets.map { ($0.id, $0) })
        return { ids in byId.filter { ids.contains($0.key) } }
    }

    private func savedScan(
        exact: [DuplicateFinderViewModel.SavedGroup],
        visual: [DuplicateFinderViewModel.SavedGroup] = []
    ) -> DuplicateFinderViewModel.SavedScan {
        DuplicateFinderViewModel.SavedScan(
            scannedAt: Self.scanFinished, scanType: .all,
            exactGroups: exact, visualGroups: visual, skippedICloudCount: 0
        )
    }

    // MARK: - One keeper rule (restore, live removal, checkpoint)

    func testTheKeeperStaysWhileItIsInTheGroupAndOtherwiseTheBestOfTheRestIsChosen() {
        let small = asset("a", side: 100), big = asset("b", side: 300)
        XCTAssertEqual(DuplicateGroup.keeperId(preferring: "a", in: [small, big]), "a")
        XCTAssertEqual(DuplicateGroup.keeperId(preferring: "gone", in: [small, big]), "b")
        XCTAssertEqual(DuplicateGroup.keeperId(preferring: nil, in: [small, big]), "b")
        XCTAssertNil(DuplicateGroup.keeperId(preferring: "a", in: []))
        // A tie ends on the smallest id, whatever the order.
        XCTAssertEqual(DuplicateGroup.keeperId(preferring: nil, in: [asset("y"), asset("x")]), "x")
    }

    func testARestoredGroupWhoseKeeperLeftGetsTheBestOfTheRestNotTheFirstPhoto() async {
        // After a, b is listed first but c is the larger picture.
        let live = [asset("b", side: 100), asset("c", side: 300)]
        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b", "c"], bestAssetId: "a")]), name: savedName)
        let model = makeModel()
        await model.restoreSavedScan(loadSummaries: library(live))
        XCTAssertEqual(ids(model.exactGroups), [["b", "c"]])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "c")
    }

    func testARestoredGroupKeepsItsSavedKeeperWhileThatPhotoIsStillThere() async {
        let live = [asset("a", side: 100), asset("b", side: 300)]
        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b"], bestAssetId: "a")]), name: savedName)
        let model = makeModel()
        await model.restoreSavedScan(loadSummaries: library(live))
        // The user's own choice, or an earlier scan's, is not second-guessed.
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "a")
    }

    func testARestoreAndALiveRemovalChooseTheSameKeeper() async {
        let a = asset("a", side: 300), b = asset("b", side: 100), c = asset("c", side: 200)
        let live = makeModel()
        live.exactGroups = [group("e", [a, b, c], best: "a")]
        live.pruneGone(["a"])

        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b", "c"], bestAssetId: "a")]), name: savedName)
        let restored = makeModel()
        await restored.restoreSavedScan(loadSummaries: library([b, c]))

        XCTAssertEqual(live.exactGroups.first?.bestAssetId, "c")
        XCTAssertEqual(restored.exactGroups.first?.bestAssetId, live.exactGroups.first?.bestAssetId)
    }

    // MARK: - All mode: an exact group that collapses

    func testACollapsedExactGroupsSurvivorStaysOutOfBothLists() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), x = asset("x"), y = asset("y"), z = asset("z")
        let exact = group("e", [a, b, c], best: "a")
        // The visual pass also matched the exact copies with look-alikes. The
        // scan strips what the exact group claims (DUP-07): the first group
        // keeps y and z, the second is left with x alone and goes.
        let stripped = DuplicateFinderViewModel.deduplicateVisualGroups(
            exactGroups: [exact],
            visualGroups: [
                group("v1", [a, b, y, z], best: "y", type: .visual),
                group("v2", [a, b, c, x], best: "a", type: .visual)
            ]
        )
        XCTAssertEqual(ids(stripped), [["y", "z"]])

        let model = makeModel()
        model.scanType = .all
        model.exactGroups = [exact]
        model.visualGroups = stripped
        model.scanState = .completed
        model.performDelete = { ids in PhotoDeletionOutcome(deletedIds: Set(ids), alreadyAbsentIds: []) }
        model.selectedForDeletion = ["b", "c"]
        await model.deleteSelected()

        // The exact group collapsed. Its survivor, a, is in the library and in
        // no list; the visual group it was stripped from is as it was.
        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertEqual(ids(model.visualGroups), [["y", "z"]])
        XCTAssertEqual(model.visualGroups.first?.bestAssetId, "y")
        XCTAssertFalse(Set(model.allGroups.flatMap { $0.assets.map(\.id) }).contains("a"))
        XCTAssertEqual(model.totalDuplicateCount, 1)
        XCTAssertTrue(model.selectedForDeletion.isEmpty)
    }

    // MARK: - An edited photo leaves its group after the scan

    func testAnEditedPhotoLeavesItsGroupAndItsPick() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = completedModel(exact: [group("e", [a, b, c], best: "a")])
        model.selectedForDeletion = ["b", "c"]
        // b was edited since the scan read it: the library still lists it, with
        // another modification date.
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["a", "c"] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["a", "c"]])
        XCTAssertEqual(model.selectedForDeletion, ["c"])
        XCTAssertEqual(model.totalDuplicateCount, 1)
    }

    func testADeletedPhotoAndAnEditedPhotoBothLeaveInOnePrune() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = completedModel(exact: [group("e", [a, b, c, d], best: "a")])
        // b is deleted, c is edited: neither is in the unchanged set.
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["a", "d"] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["a", "d"]])
    }

    func testAnEditedKeeperIsReplacedAndTheNewKeeperIsNeverMarked() async {
        let a = asset("a", side: 300), b = asset("b", side: 200), c = asset("c", side: 100)
        let model = completedModel(exact: [group("e", [a, b, c], best: "a")])
        model.selectedForDeletion = ["b", "c"]
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["b", "c"] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["b", "c"]])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
        XCTAssertEqual(model.selectedForDeletion, ["c"])
    }

    func testAnExactGroupLeftWithOnePhotoByAnEditGoesAndAnUntouchedVisualGroupStays() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d")
        let model = completedModel(
            exact: [group("e", [a, b], best: "a")],
            visual: [group("v", [c, d], best: "c", type: .visual)]
        )
        model.scanType = .all
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["a", "c", "d"] }
        )
        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertEqual(ids(model.visualGroups), [["c", "d"]])
    }

    func testAnUnchangedResultIsLeftAlone() async {
        let a = asset("a"), b = asset("b")
        let model = completedModel(exact: [group("e", [a, b], best: "a")])
        model.selectedForDeletion = ["b"]
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["a", "b"] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        XCTAssertEqual(model.selectedForDeletion, ["b"])
        // Nothing was removed, so nothing was written.
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: savedName)
        XCTAssertNil(saved)
    }

    func testWithLimitedAccessAMissingPhotoIsKeptButAnEditedOneLeaves() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let model = completedModel(exact: [group("e", [a, b, c], best: "a")])
        // c is not in the part of the library this app can see. b is, edited.
        await model.pruneDeleted(
            authorization: .limited, readAuthorization: { .limited },
            unchangedAssetIDs: { _ in ["a"] }, existingIds: { _ in ["a", "b"] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["a", "c"]])
    }

    func testWithoutAccessNothingIsLookedUpAndNothingLeaves() async {
        for status in [PHAuthorizationStatus.denied, .notDetermined, .restricted] {
            let model = completedModel(exact: [group("e", [asset("a"), asset("b")], best: "a")])
            var asked = false
            await model.pruneDeleted(
                authorization: status, readAuthorization: { status },
                unchangedAssetIDs: { _ in
                    asked = true
                    return []
                },
                existingIds: { _ in
                    asked = true
                    return []
                }
            )
            XCTAssertFalse(asked, "\(status.rawValue)")
            XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
        }
    }

    func testAccessLostWhilePhotoKitAnswersChangesNothing() async {
        let model = completedModel(exact: [group("e", [asset("a"), asset("b")], best: "a")])
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .denied }, unchangedAssetIDs: { _ in [] }
        )
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
    }

    func testAnEditedPhotoOfAVisualGroupLeavesToo() async {
        let c = asset("c"), d = asset("d"), e = asset("e")
        let model = completedModel(visual: [group("v", [c, d, e], best: "c", type: .visual)])
        await model.pruneDeleted(
            authorization: .authorized, readAuthorization: { .authorized }, unchangedAssetIDs: { _ in ["c", "e"] }
        )
        XCTAssertEqual(ids(model.visualGroups), [["c", "e"]])
    }

    // MARK: - A restored scan drops what was modified after it finished

    func testAModifiedSincePhotoIsNotRestoredIntoItsGroupOrItsPick() async {
        let a = asset("a"), c = asset("c")
        let editedB = asset("b", modified: Self.edited)
        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b", "c"], bestAssetId: "a")]), name: savedName)
        SavedScanStore.saveSelection(["b", "c"], name: savedName)

        let model = makeModel()
        await model.restoreSavedScan(loadSummaries: library([a, editedB, c]))

        XCTAssertEqual(ids(model.exactGroups), [["a", "c"]])
        XCTAssertEqual(model.selectedForDeletion, ["c"])
        // The file follows what is on screen.
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: savedName)
        XCTAssertEqual(saved?.payload.exactGroups.first?.assetIds, ["a", "c"])
        let picks = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(picks, ["c"])
    }

    func testARestoredScanWhoseEveryGroupWasEditedShowsNothing() async {
        let editedA = asset("a", modified: Self.edited), editedB = asset("b", modified: Self.edited)
        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b"], bestAssetId: "a")]), name: savedName)
        let model = makeModel()
        await model.restoreSavedScan(loadSummaries: library([editedA, editedB]))
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertTrue(model.exactGroups.isEmpty)
    }

    func testPhotosModifiedBeforeTheScanFinishedAreRestored() async {
        let live = [asset("a"), asset("b")]
        SavedScanStore.save(savedScan(exact: [.init(id: "e", assetIds: ["a", "b"], bestAssetId: "a")]), name: savedName)
        let model = makeModel()
        await model.restoreSavedScan(loadSummaries: library(live))
        XCTAssertEqual(ids(model.exactGroups), [["a", "b"]])
    }

    func testWasModifiedNeedsADateAfterTheScan() {
        let date = Self.scanFinished
        XCTAssertFalse(DuplicateFinderViewModel.wasModified(asset("a", modified: Self.analyzed), after: date))
        XCTAssertFalse(DuplicateFinderViewModel.wasModified(asset("a", modified: date), after: date))
        XCTAssertTrue(DuplicateFinderViewModel.wasModified(asset("a", modified: Self.edited), after: date))
        let undated = AssetSummary(
            id: "n", mediaType: .photo, creationDate: nil, modificationDate: nil, pixelWidth: 10, pixelHeight: 10,
            duration: 0, fileSize: 1, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
        XCTAssertFalse(DuplicateFinderViewModel.wasModified(undated, after: date))
    }

    // MARK: - A group delete changes only what was deleted

    private func twoGroups() -> DuplicateFinderViewModel {
        let model = makeModel()
        model.exactGroups = [
            group("g1", [asset("a"), asset("b"), asset("c")], best: "a"),
            group("g2", [asset("d"), asset("e")], best: "d")
        ]
        model.scanType = .exact
        model.scanState = .completed
        model.selectedForDeletion = ["b", "c", "e"]
        return model
    }

    func testTheSelectionIsNeverNarrowedWhileTheSystemPromptIsUp() async {
        let model = twoGroups()
        var duringPrompt: Set<String> = []
        var savedDuringPrompt: Set<String> = []
        var requested: Set<String> = []
        model.performDelete = { [unowned model] ids in
            duringPrompt = model.selectedForDeletion
            savedDuringPrompt = await SavedScanStore.selection(name: DuplicateFinderViewModel.savedName)
            requested = Set(ids)
            throw PhotoServiceError.userDeclined()
        }
        await model.delete(group: model.exactGroups[0])
        // Only this group's checked copies were asked for, and nothing else moved.
        XCTAssertEqual(requested, ["b", "c"])
        XCTAssertEqual(duringPrompt, ["b", "c", "e"])
        XCTAssertEqual(savedDuringPrompt, ["b", "c", "e"])
    }

    func testDecliningThePromptLeavesEverySelectionAsItWas() async {
        let model = twoGroups()
        model.performDelete = { _ in throw PhotoServiceError.userDeclined() }
        await model.delete(group: model.exactGroups[0])
        XCTAssertEqual(model.selectedForDeletion, ["b", "c", "e"])
        XCTAssertEqual(ids(model.exactGroups), [["a", "b", "c"], ["d", "e"]])
        XCTAssertEqual(model.deletedCount, 0)
        XCTAssertEqual(model.errorMessage, PhotoServiceError.userDeclined().localizedDescription)
        // A declined prompt removes nothing, so no saved scan was written either.
        let saved = await SavedScanStore.load(DuplicateFinderViewModel.SavedScan.self, name: savedName)
        XCTAssertNil(saved)
        let picks = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(picks, ["b", "c", "e"])
    }

    func testACancelledDeleteLeavesEverySelectionAsItWasAndSaysNothing() async {
        let model = twoGroups()
        model.performDelete = { _ in throw CancellationError() }
        await model.delete(group: model.exactGroups[0])
        XCTAssertEqual(model.selectedForDeletion, ["b", "c", "e"])
        XCTAssertEqual(ids(model.exactGroups), [["a", "b", "c"], ["d", "e"]])
        XCTAssertNil(model.errorMessage)
        XCTAssertEqual(model.deletedCount, 0)
    }

    func testAFailedDeleteLeavesEverySelectionAsItWas() async {
        struct Failure: Error {}
        let model = twoGroups()
        model.performDelete = { _ in throw Failure() }
        await model.delete(group: model.exactGroups[0])
        XCTAssertEqual(model.selectedForDeletion, ["b", "c", "e"])
        XCTAssertEqual(ids(model.exactGroups), [["a", "b", "c"], ["d", "e"]])
        XCTAssertNotNil(model.errorMessage)
        XCTAssertEqual(model.deletedCount, 0)
    }

    func testAPartlyDoneGroupDeleteRemovesOnlyWhatWasDeleted() async {
        let model = twoGroups()
        model.performDelete = { _ in throw PhotoServiceError.partialDeletion(succeededIds: ["b"], failedCount: 1) }
        await model.delete(group: model.exactGroups[0])
        XCTAssertEqual(ids(model.exactGroups), [["a", "c"], ["d", "e"]])
        // c failed and is still checked; e, in the other group, never moved.
        XCTAssertEqual(model.selectedForDeletion, ["c", "e"])
        XCTAssertEqual(model.deletedCount, 1)
        XCTAssertNotNil(model.errorMessage)
    }

    func testACopyThatWasAlreadyGoneLeavesEvenWhenThePromptIsDeclined() async {
        let model = twoGroups()
        model.performDelete = { _ in throw PhotoServiceError.userDeclined(alreadyAbsentIds: ["b"]) }
        await model.delete(group: model.exactGroups[0])
        XCTAssertEqual(ids(model.exactGroups), [["a", "c"], ["d", "e"]])
        XCTAssertEqual(model.selectedForDeletion, ["c", "e"])
        XCTAssertEqual(model.deletedCount, 0)
    }

    func testAGroupDeleteThatSucceedsKeepsTheOtherGroupsPicksAndDropsItsOwn() async {
        let model = twoGroups()
        model.performDelete = { ids in PhotoDeletionOutcome(deletedIds: Set(ids), alreadyAbsentIds: []) }
        await model.delete(group: model.exactGroups[0])
        // Both of g1's copies went, so g1 is a single photo and leaves.
        XCTAssertEqual(ids(model.exactGroups), [["d", "e"]])
        XCTAssertEqual(model.selectedForDeletion, ["e"])
        XCTAssertEqual(model.deletedCount, 2)
        XCTAssertNil(model.errorMessage)
        let picks = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(picks, ["e"])
    }

    func testAGroupDeleteWithNothingCheckedAsksForNothing() async {
        let model = twoGroups()
        model.selectedForDeletion = ["e"]
        var asked = false
        model.performDelete = { _ in
            asked = true
            return PhotoDeletionOutcome(deletedIds: [], alreadyAbsentIds: [])
        }
        await model.delete(group: model.exactGroups[0])
        XCTAssertFalse(asked)
        XCTAssertEqual(model.selectedForDeletion, ["e"])
    }
}
