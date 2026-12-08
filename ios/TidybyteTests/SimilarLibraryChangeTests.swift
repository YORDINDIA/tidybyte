import Photos
import XCTest
@testable import Tidybyte

/// A library change during a Similar scan keeps the scan. Its groups are
/// checked against the library before they are published: a photo that was
/// deleted or edited leaves its group, the rest stays.
@MainActor
final class SimilarLibraryChangeTests: XCTestCase {
    override func setUp() async throws {
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        ScanResults.resetForTesting()
    }

    // MARK: - Helpers

    private func asset(
        _ id: String,
        modified: TimeInterval = 100,
        taken: TimeInterval? = nil,
        isFavorite: Bool = false
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: taken.map { Date(timeIntervalSince1970: $0) },
            modificationDate: Date(timeIntervalSince1970: modified),
            pixelWidth: 10,
            pixelHeight: 10,
            duration: 0,
            fileSize: 100,
            filename: nil,
            isFavorite: isFavorite,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    private func quality(_ id: String, sharpness: Float) -> AssetQuality {
        AssetQuality(
            assetId: id,
            sharpness: sharpness,
            luminance: 0.5,
            isTooDark: false,
            isOverexposed: false,
            isBlurry: false,
            usedFallback: false
        )
    }

    /// A group of the given photos with the first as keeper, `sharpness` as the
    /// quality of each photo in order, and a reason that is easy to recognize.
    private func group(
        _ id: String,
        _ assets: [AssetSummary],
        best: String? = nil,
        sharpness: [Float]? = nil,
        reason: BestReason = .favorite
    ) -> SimilarGroup {
        var scores: [String: AssetQuality] = [:]
        if let sharpness {
            for (asset, value) in zip(assets, sharpness) { scores[asset.id] = quality(asset.id, sharpness: value) }
        }
        return SimilarGroup(
            id: id,
            assets: assets,
            bestAssetId: best ?? assets[0].id,
            qualityScores: scores,
            bestReason: reason
        )
    }

    private func library(_ assets: [AssetSummary]) -> [String: AssetSummary] {
        Dictionary(uniqueKeysWithValues: assets.map { ($0.id, $0) })
    }

    private func makeModel(_ current: [String: AssetSummary]) -> SimilarPhotosViewModel {
        SimilarPhotosViewModel(loadSavedAssets: { ids in
            current.filter { ids.contains($0.key) }
        })
    }

    private func reconcile(
        _ model: SimilarPhotosViewModel,
        _ groups: [SimilarGroup]
    ) async -> [SimilarGroup] {
        await model.reconcileAfterLibraryChange(groups, readAuthorization: { .authorized })
    }

    // MARK: - A scan survives a library change

    func testLibraryChangeWithEveryPhotoStillPresentKeepsEveryGroupAndCompletes() async {
        let all = ["a", "b", "c", "d", "e"].map { asset($0) }
        let found = [
            group("one", Array(all[0..<3]), sharpness: [0.9, 0.5, 0.2]),
            group("two", Array(all[3..<5]), sharpness: [0.6, 0.4])
        ]
        let model = makeModel(library(all))
        model.scanState = .scanning(0.99)
        let startEpoch = ScanResults.epoch
        ScanResults.invalidate()
        ScanResults.invalidate()
        XCTAssertNotEqual(startEpoch, ScanResults.epoch)

        // What `scan()` does: read the epoch, reconcile, then publish.
        let verifiedEpoch = ScanResults.epoch
        let reconciled = await reconcile(model, found)
        XCTAssertEqual(reconciled, found)
        let verified = model.finishScan(groups: reconciled, epoch: verifiedEpoch, restoringSelection: nil)

        XCTAssertTrue(verified)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.groups, found)
        XCTAssertTrue(model.selectedForDeletion.isEmpty)
    }

    func testFinishScanPublishesWhateverTheEpochAndReportsWhetherItIsStillCurrent() {
        let all = ["a", "b"].map { asset($0) }
        let found = [group("one", all)]
        for changes in 0...3 {
            let model = SimilarPhotosViewModel()
            model.scanState = .scanning(0.9)
            let epoch = ScanResults.epoch
            for _ in 0..<changes { ScanResults.invalidate() }

            let current = model.finishScan(groups: found, epoch: epoch, restoringSelection: nil)

            XCTAssertEqual(current, changes == 0)
            XCTAssertEqual(model.scanState, .completed)
            XCTAssertEqual(model.groups.map(\.id), ["one"])
        }
    }

    func testScanThatStartedBeforeALibraryChangeRecordsNoCount() {
        let start = ScanResults.captureStart(for: .similar)
        ScanResults.invalidate()
        ScanResults.record(count: 7, from: start)
        XCTAssertNil(ScanResults.counts[.similar])

        let fresh = ScanResults.captureStart(for: .similar)
        ScanResults.record(count: 7, from: fresh)
        XCTAssertEqual(ScanResults.counts[.similar], 7)
    }

    // MARK: - Deleted photos

    func testDeletedPhotoLeavesItsGroupAndKeeperStaysWhenItSurvives() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let found = [group("g", [a, b, c], sharpness: [0.9, 0.5, 0.2], reason: .favorite)]
        let model = makeModel(library([a, c]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result.count, 1)
        XCTAssertEqual(result[0].id, "g")
        XCTAssertEqual(result[0].assets.map(\.id), ["a", "c"])
        XCTAssertEqual(result[0].bestAssetId, "a")
        XCTAssertEqual(result[0].bestReason, .favorite)
        XCTAssertEqual(Set(result[0].qualityScores.keys), ["a", "c"])
    }

    func testDeletedKeeperIsReplacedByTheBestSurvivorFromItsQualityScores() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        // The keeper is "a". "c" is sharper than "b" in the scan but listed after it.
        let found = [group("g", [a, b, c], sharpness: [0.95, 0.2, 0.9], reason: .favorite)]
        let model = makeModel(library([b, c]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result.map(\.id), ["g"])
        XCTAssertEqual(result[0].assets.map(\.id), ["b", "c"])
        XCTAssertEqual(result[0].bestAssetId, "c")
        XCTAssertEqual(result[0].bestReason, .sharpest)
        XCTAssertEqual(Set(result[0].qualityScores.keys), ["b", "c"])
    }

    func testDeletedKeeperWithoutQualityScoresFallsBackToTheMetadataRule() async {
        let a = asset("a", taken: 10), b = asset("b", taken: 20), c = asset("c", taken: 30)
        let found = [group("g", [a, b, c])]
        let model = makeModel(library([b, c]))

        let result = await reconcile(model, found)
        let again = await reconcile(model, found)

        XCTAssertEqual(result[0].bestAssetId, "c")
        XCTAssertEqual(result[0].bestReason, .mostRecent)
        XCTAssertTrue(result[0].qualityScores.isEmpty)
        XCTAssertEqual(again, result, "The pick must not depend on anything but the survivors")
    }

    func testGroupLeftWithOnePhotoOrNoneIsDroppedAndTheOthersStay() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d"), e = asset("e"), f = asset("f")
        let found = [
            group("pair", [a, b]),
            group("gone", [c, d]),
            group("trio", [e, f, asset("g")])
        ]
        // "b" is gone: "pair" keeps one photo. "c" and "d" are gone: "gone" keeps none.
        let model = makeModel(library([a, e, f, asset("g")]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result.map(\.id), ["trio"])
        XCTAssertEqual(result[0].assets.map(\.id), ["e", "f", "g"])
    }

    func testEverythingDeletedLeavesNoGroups() async {
        let found = [group("g", [asset("a"), asset("b")])]
        let result = await reconcile(makeModel([:]), found)
        XCTAssertTrue(result.isEmpty)
    }

    // MARK: - Edited photos

    func testPhotoEditedInPlaceLeavesItsGroup() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let editedB = asset("b", modified: 5_000)
        let found = [group("g", [a, b, c], sharpness: [0.9, 0.5, 0.2])]
        let model = makeModel(library([a, editedB, c]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result[0].assets.map(\.id), ["a", "c"])
        XCTAssertEqual(result[0].bestAssetId, "a")
        XCTAssertEqual(Set(result[0].qualityScores.keys), ["a", "c"])
    }

    func testEditedKeeperIsReplacedAndAPairWithAnEditedPhotoIsDropped() async {
        let a = asset("a"), b = asset("b"), c = asset("c"), d = asset("d"), e = asset("e")
        let found = [
            group("trio", [a, b, c], sharpness: [0.95, 0.9, 0.1]),
            group("pair", [d, e])
        ]
        let model = makeModel(library([asset("a", modified: 5_000), b, c, d, asset("e", modified: 5_000)]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result.map(\.id), ["trio"])
        XCTAssertEqual(result[0].assets.map(\.id), ["b", "c"])
        XCTAssertEqual(result[0].bestAssetId, "b")
        XCTAssertEqual(Set(result[0].qualityScores.keys), ["b", "c"])
    }

    func testModificationDatesWithinAMillisecondCountAsUnchanged() async {
        let a = asset("a"), b = asset("b")
        let found = [group("g", [a, b])]
        let model = makeModel(library([asset("a", modified: 100.0004), b]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result.map(\.id), ["g"])
        XCTAssertEqual(result[0].assets.map(\.id), ["a", "b"])
    }

    func testSurvivorsCarryTheLibrarysCurrentSummary() async {
        let a = asset("a"), b = asset("b")
        let favoriteB = asset("b", isFavorite: true)
        let found = [group("g", [a, b])]
        let model = makeModel(library([a, favoriteB]))

        let result = await reconcile(model, found)

        XCTAssertEqual(result[0].assets.map(\.isFavorite), [false, true])
    }

    // MARK: - Selection

    func testRestoredSelectionIsIntersectedWithTheSurvivorsAndNeverMarksAKeeper() async {
        let a = asset("a"), b = asset("b"), c = asset("c")
        let d = asset("d"), e = asset("e"), f = asset("f")
        let found = [
            group("one", [a, b, c], sharpness: [0.9, 0.5, 0.2]),
            group("two", [d, e, f], sharpness: [0.95, 0.9, 0.1])
        ]
        // "b" is gone, and "d" (the keeper of "two") is gone: "e" becomes the keeper.
        let model = makeModel(library([a, c, e, f]))
        model.scanState = .scanning(0.99)

        let reconciled = await reconcile(model, found)
        model.finishScan(
            groups: reconciled,
            epoch: ScanResults.epoch,
            restoringSelection: ["b", "c", "d", "e", "f", "never-listed"]
        )

        XCTAssertEqual(reconciled.map(\.bestAssetId), ["a", "e"])
        XCTAssertEqual(model.selectedForDeletion, ["c", "f"])
        XCTAssertEqual(model.scanState, .completed)
    }

    // MARK: - A library that cannot be read keeps the scan

    func testLibraryThatCannotBeReadKeepsEveryGroupWithoutLookingItUp() async {
        let found = [group("g", [asset("a"), asset("b")])]
        for status in [PHAuthorizationStatus.limited, .denied, .restricted, .notDetermined] {
            var lookups = 0
            let model = SimilarPhotosViewModel(loadSavedAssets: { _ in
                lookups += 1
                return [:]
            })

            let result = await model.reconcileAfterLibraryChange(found, readAuthorization: { status })

            XCTAssertEqual(result, found, "\(status.rawValue)")
            XCTAssertEqual(lookups, 0, "\(status.rawValue)")
        }
    }

    func testAccessLostWhileTheLookupRunsKeepsEveryGroup() async {
        let found = [group("g", [asset("a"), asset("b")])]
        var reads = 0
        // PhotoKit answers an empty list once access is gone.
        let model = SimilarPhotosViewModel(loadSavedAssets: { _ in [:] })

        let result = await model.reconcileAfterLibraryChange(found, readAuthorization: {
            reads += 1
            return reads == 1 ? .authorized : .denied
        })

        XCTAssertEqual(result, found)
        XCTAssertEqual(reads, 2)
    }

    func testNoGroupsNeedNoLookup() async {
        var lookups = 0
        let model = SimilarPhotosViewModel(loadSavedAssets: { _ in
            lookups += 1
            return [:]
        })

        let result = await model.reconcileAfterLibraryChange([], readAuthorization: { .authorized })

        XCTAssertTrue(result.isEmpty)
        XCTAssertEqual(lookups, 0)
    }

    func testLookupAsksOnceForEveryDistinctPhoto() async {
        let found = [group("one", [asset("b"), asset("a")]), group("two", [asset("c"), asset("d")])]
        var requests: [[String]] = []
        let all = library(["a", "b", "c", "d"].map { asset($0) })
        let model = SimilarPhotosViewModel(loadSavedAssets: { ids in
            requests.append(ids)
            return all.filter { ids.contains($0.key) }
        })

        _ = await reconcile(model, found)

        XCTAssertEqual(requests, [["a", "b", "c", "d"]])
    }

    // MARK: - Cancellation

    func testCancelledReconcileReturnsTheGroupsForTheCallerToDrop() async {
        let found = [group("g", [asset("a"), asset("b")])]
        let model = SimilarPhotosViewModel(loadSavedAssets: { _ in
            withUnsafeCurrentTask { $0?.cancel() }
            return [:]
        })

        let result = await Task { @MainActor in
            await model.reconcileAfterLibraryChange(found, readAuthorization: { .authorized })
        }.value

        XCTAssertEqual(result, found)
        // The model itself stays as it was: nothing is published by reconciling.
        XCTAssertTrue(model.groups.isEmpty)
        XCTAssertEqual(model.scanState, .idle)
    }

    func testReconcilingPublishesNothingByItself() async {
        let a = asset("a"), b = asset("b")
        let model = makeModel(library([a, b]))
        model.scanState = .scanning(0.99)

        _ = await reconcile(model, [group("g", [a, b])])

        XCTAssertTrue(model.groups.isEmpty)
        XCTAssertEqual(model.scanState, .scanning(0.99))
    }
}
