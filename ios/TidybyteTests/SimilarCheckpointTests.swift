import XCTest
@testable import Tidybyte

/// What a Similar scan leaves in its checkpoint, and when. `scan()` reads the
/// photo library, so these tests drive the model's own checkpoint bookkeeping
/// (`beginCheckpoint`, `recordFinishedCluster`) the way the scan does, with a
/// runner that stays busy so a scan is "in flight".
@MainActor
final class SimilarCheckpointTests: XCTestCase {
    private typealias Payload = SimilarPhotosViewModel.CheckpointPayload

    private let window = 30.0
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
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "SimilarCheckpointTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        SavedScanStore.removeAll()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        ScanResults.resetForTesting()
        try await super.tearDown()
    }

    // MARK: - Helpers

    private func asset(_ id: String, taken: TimeInterval = 0, favorite: Bool = false) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: taken),
            modificationDate: Date(timeIntervalSinceReferenceDate: 100),
            pixelWidth: 10, pixelHeight: 10, duration: 0, fileSize: 100, filename: nil,
            isFavorite: favorite, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func quality(_ id: String, sharpness: Float) -> AssetQuality {
        AssetQuality(
            assetId: id, sharpness: sharpness, luminance: 0.5, isTooDark: false, isOverexposed: false,
            isBlurry: false, usedFallback: false
        )
    }

    private func saved(_ id: String, cluster: String) -> SimilarPhotosViewModel.CheckpointGroup {
        SimilarPhotosViewModel.CheckpointGroup(
            id: id, assetIds: ["\(id)-1", "\(id)-2"], bestAssetId: "\(id)-1", qualityScores: [:],
            bestReason: .sharpest, cluster: cluster
        )
    }

    /// A model with a scan in flight: its runner is busy until cancelled.
    private func runningModel(scope: SavedScanStore.ScanScope? = .full) -> (model: SimilarPhotosViewModel, runner: ScanRunner) {
        let runner = ScanRunner()
        let model = SimilarPhotosViewModel(scanRunner: runner)
        model.currentScope = { scope }
        runner.start { _ in
            _ = try? await Task.sleep(nanoseconds: 60_000_000_000)
        }
        model.scanState = .scanning(0.5)
        return (model, runner)
    }

    /// What `scan()` does once it has the clusters.
    private func begin(_ model: SimilarPhotosViewModel, scope: SavedScanStore.ScanScope? = .full, processed: Int = 0) {
        model.beginCheckpoint(
            runID: UUID(), startedAt: .now, scope: scope, timeWindow: window,
            totalPhotos: 10, processedPhotos: processed, doneKeys: [], found: []
        )
    }

    private func loadCheckpoint() async -> SavedScanStore.ScanCheckpoint<Payload>? {
        await SavedScanStore.loadCheckpoint(Payload.self, name: SimilarPhotosViewModel.savedName, stamp: String(window))
    }

    // MARK: - Cancel keeps the newest progress

    func testCancelWritesEveryClusterFinishedSinceTheLastPeriodicWrite() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [saved("g1", cluster: "k1")])
        // The periodic write that came after the first cluster.
        model.writePeriodicCheckpoint(token: try XCTUnwrap(runner.currentToken))
        let periodic = await loadCheckpoint()
        XCTAssertEqual(periodic?.payload.doneClusters, ["k1"])

        model.recordFinishedCluster(key: "k2", photoCount: 4, groups: [saved("g2", cluster: "k2")])
        model.recordFinishedCluster(key: "k3", photoCount: 2, groups: [])
        model.cancelScan()

        let cancelled = await loadCheckpoint()
        XCTAssertEqual(cancelled?.payload.doneClusters, ["k1", "k2", "k3"])
        XCTAssertEqual(cancelled?.payload.groups.map(\.id), ["g1", "g2"])
        XCTAssertEqual(cancelled?.payload.clusterCursor, 3)
        XCTAssertEqual(cancelled?.phase, "clusters")
        XCTAssertEqual(cancelled?.cursor, 3)
        // Photos, not clusters: the metadata describes the same scan as the periodic writes.
        XCTAssertEqual(cancelled?.processedCount, 9)
        XCTAssertEqual(cancelled?.totalCount, 10)
        XCTAssertEqual(cancelled?.progress ?? 0, 0.9, accuracy: 0.001)
        XCTAssertEqual(cancelled?.scope, .full)
        XCTAssertFalse(runner.isRunning)
        XCTAssertEqual(model.scanState, .idle)
    }

    func testTheFileHoldsNoPhotoIdList() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [saved("g1", cluster: "k1")])
        model.cancelScan()
        _ = await loadCheckpoint()

        let file = SavedScanStore.directory.appending(path: "\(SimilarPhotosViewModel.savedName).progress.json")
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        let checkpoint = try XCTUnwrap(root["checkpoint"] as? [String: Any])
        let payload = try XCTUnwrap(checkpoint["payload"] as? [String: Any])
        XCTAssertNil(payload["assetIds"])
        XCTAssertEqual(Set(payload.keys), ["clusterCursor", "groups", "selectedForDeletion", "doneClusters"])
    }

    func testStartOverWritesNothingNowOrLater() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [saved("g1", cluster: "k1")])
        let token = try XCTUnwrap(runner.currentToken)

        model.cancelScan(persistCheckpoint: false)
        let afterStartOver = await loadCheckpoint()
        XCTAssertNil(afterStartOver)

        // The scan unwinding, and the screen leaving, find nothing to write.
        model.writePeriodicCheckpoint(token: token)
        model.cancelScan()
        let later = await loadCheckpoint()
        XCTAssertNil(later)
    }

    func testCancelWithoutAScanInFlightWritesNothing() async {
        let runner = ScanRunner()
        let model = SimilarPhotosViewModel(scanRunner: runner)
        model.currentScope = { .full }
        // Left over from a scan that ended.
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [saved("g1", cluster: "k1")])

        model.cancelScan()

        let checkpoint = await loadCheckpoint()
        XCTAssertNil(checkpoint)
    }

    func testCancelBeforeTheScanHasItsClustersWritesNothing() async {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        // The run is still reading the library: no `beginCheckpoint` yet.
        model.cancelScan()
        let checkpoint = await loadCheckpoint()
        XCTAssertNil(checkpoint)
    }

    // MARK: - Periodic writes

    func testPeriodicWritesContinueAfterTheLibraryChanged() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [saved("g1", cluster: "k1")])
        // Photos are added, edited or deleted: a cluster is reused only when it
        // still holds the photos it was analyzed with, so this loses nothing.
        ScanResults.invalidate()
        model.recordFinishedCluster(key: "k2", photoCount: 4, groups: [saved("g2", cluster: "k2")])

        model.writePeriodicCheckpoint(token: try XCTUnwrap(runner.currentToken))

        let checkpoint = await loadCheckpoint()
        XCTAssertEqual(checkpoint?.payload.doneClusters, ["k1", "k2"])
    }

    func testAPeriodicWriteFromAReplacedOrCancelledRunWritesNothing() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [])
        let token = try XCTUnwrap(runner.currentToken)

        model.writePeriodicCheckpoint(token: token + 1)
        let wrongToken = await loadCheckpoint()
        XCTAssertNil(wrongToken)

        runner.cancel()
        model.writePeriodicCheckpoint(token: token)
        let cancelled = await loadCheckpoint()
        XCTAssertNil(cancelled)
    }

    func testNothingIsWrittenWithoutAccessToTheLibraryOrAfterTheScopeChanged() async throws {
        let (model, runner) = runningModel(scope: .full)
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [])
        model.currentScope = { .limited }

        model.writePeriodicCheckpoint(token: try XCTUnwrap(runner.currentToken))

        let checkpoint = await loadCheckpoint()
        XCTAssertNil(checkpoint, "a checkpoint of one scope must not be written by a run of another")
    }

    // MARK: - Picks

    func testEveryWriteCarriesThePicksTheRunStartedWith() async throws {
        let (model, runner) = runningModel()
        defer { runner.cancel() }
        // What `scan()` sets when it resumes a checkpoint that had picks.
        model.selectedForDeletion = ["b", "a"]
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [])

        model.writePeriodicCheckpoint(token: try XCTUnwrap(runner.currentToken))
        let periodic = await loadCheckpoint()
        XCTAssertEqual(periodic?.payload.selectedForDeletion, ["a", "b"])

        model.cancelScan()
        let cancelled = await loadCheckpoint()
        XCTAssertEqual(cancelled?.payload.selectedForDeletion, ["a", "b"])
    }

    func testAResumeRestoresTheCheckpointsPicksAndAFreshScanStartsEmpty() {
        let k = ["k1"]
        let withClusters = Payload(
            clusterCursor: 1, groups: [], selectedForDeletion: ["b", "c", "gone"], doneClusters: k
        )
        let beforeClusters = Payload(clusterCursor: 1, groups: [], selectedForDeletion: ["b"], doneClusters: nil)

        XCTAssertEqual(SimilarPhotosViewModel.resumeSelection(from: withClusters), ["b", "c", "gone"])
        XCTAssertNil(SimilarPhotosViewModel.resumeSelection(from: nil), "a fresh scan clears the picks")
        XCTAssertNil(
            SimilarPhotosViewModel.resumeSelection(from: beforeClusters),
            "a checkpoint that resumes as a fresh scan brings no picks"
        )
    }

    func testAResumedScanKeepsThePicksOfGroupsThatExistAndNeverMarksAKeeper() {
        let model = SimilarPhotosViewModel()
        model.scanState = .scanning(0.99)
        let groups = [
            SimilarGroup(id: "one", assets: ["a", "b", "c"].map { asset($0) }, bestAssetId: "a"),
            SimilarGroup(id: "two", assets: ["d", "e"].map { asset($0) }, bestAssetId: "d")
        ]
        let payload = Payload(
            clusterCursor: 2, groups: [], selectedForDeletion: ["a", "c", "e", "no-longer-listed"], doneClusters: ["k1", "k2"]
        )

        model.finishScan(
            groups: groups, epoch: ScanResults.epoch,
            restoringSelection: SimilarPhotosViewModel.resumeSelection(from: payload)
        )

        XCTAssertEqual(model.selectedForDeletion, ["c", "e"])
    }

    // MARK: - The end of a scan

    func testUnderLimitedAccessTheFinishedCheckpointStaysAndGivesItsPicksBack() async throws {
        let (model, runner) = runningModel(scope: .limited)
        defer { runner.cancel() }
        begin(model, scope: .limited)
        model.recordFinishedCluster(key: "k1", photoCount: 10, groups: [saved("g1", cluster: "k1")])
        model.selectedForDeletion = ["g1-2"]

        model.finishCheckpoint()

        let loaded = await loadCheckpoint()
        let checkpoint = try XCTUnwrap(loaded)
        XCTAssertEqual(checkpoint.scope, .limited)
        XCTAssertEqual(checkpoint.payload.doneClusters, ["k1"])
        XCTAssertEqual(SimilarPhotosViewModel.resumeSelection(from: checkpoint.payload), ["g1-2"])

        // The scan is over: a later cancel must not write its state again.
        model.selectedForDeletion = ["other"]
        model.cancelScan()
        let unchanged = await loadCheckpoint()
        XCTAssertEqual(unchanged?.payload.selectedForDeletion, ["g1-2"])
    }

    func testUnderFullAccessTheFinishedScanRemovesItsCheckpoint() async throws {
        let (model, runner) = runningModel(scope: .full)
        defer { runner.cancel() }
        begin(model)
        model.recordFinishedCluster(key: "k1", photoCount: 3, groups: [])
        model.writePeriodicCheckpoint(token: try XCTUnwrap(runner.currentToken))
        let written = await loadCheckpoint()
        XCTAssertNotNil(written)

        model.finishCheckpoint()

        let removed = await loadCheckpoint()
        XCTAssertNil(removed)
    }

    // MARK: - Group delete and the system prompt

    private func twoGroups() -> (SimilarPhotosViewModel, SimilarGroup, SimilarGroup) {
        let first = SimilarGroup(id: "g1", assets: ["a", "b", "e"].map { asset($0) }, bestAssetId: "a")
        let second = SimilarGroup(id: "g2", assets: ["c", "d"].map { asset($0) }, bestAssetId: "c")
        let model = SimilarPhotosViewModel()
        model.groups = [first, second]
        model.selectedForDeletion = ["b", "e", "d"]
        return (model, first, second)
    }

    func testDecliningOrCancellingTheSystemPromptLeavesGroupsAndPicksAsTheyWere() async {
        CleanupLedger.shared.detach()
        defer { CleanupLedger.shared.detach() }
        let failures: [Error] = [
            PhotoServiceError.userDeclined(alreadyAbsentIds: []),
            CancellationError(),
            PhotoServiceError.albumNotFound
        ]
        for failure in failures {
            let (model, first, _) = twoGroups()
            var seenWhilePrompting: Set<String> = []
            model.performDelete = { _ in
                // The picks are what the user left them as while the prompt is up.
                seenWhilePrompting = model.selectedForDeletion
                throw failure
            }

            await model.delete(group: first)
            XCTAssertEqual(seenWhilePrompting, ["b", "e", "d"])
            XCTAssertEqual(model.selectedForDeletion, ["b", "e", "d"])
            XCTAssertEqual(model.groups.map(\.id), ["g1", "g2"])
            XCTAssertEqual(model.groups.first?.assets.map(\.id), ["a", "b", "e"])
            XCTAssertEqual(model.deletedCount, 0)
            XCTAssertFalse(model.isDeleting)

            await model.deleteSelected()
            XCTAssertEqual(model.selectedForDeletion, ["b", "e", "d"])
            XCTAssertEqual(model.groups.map(\.id), ["g1", "g2"])
        }
    }

    func testACancelledPromptReportsNoError() async {
        CleanupLedger.shared.detach()
        defer { CleanupLedger.shared.detach() }
        let (model, first, _) = twoGroups()
        model.performDelete = { _ in throw CancellationError() }
        await model.delete(group: first)
        XCTAssertNil(model.errorMessage)
    }

    func testAPartialDeleteOfTheWholeSelectionKeepsTheRest() async {
        CleanupLedger.shared.detach()
        defer { CleanupLedger.shared.detach() }
        let (model, _, _) = twoGroups()
        model.performDelete = { _ in
            throw PhotoServiceError.partialDeletion(succeededIds: ["b", "d"], failedCount: 1)
        }

        await model.deleteSelected()

        XCTAssertEqual(model.deletedCount, 2)
        XCTAssertNotNil(model.errorMessage)
        XCTAssertEqual(model.groups.map(\.id), ["g1"])
        XCTAssertEqual(model.groups.first?.assets.map(\.id), ["a", "e"])
        XCTAssertEqual(model.selectedForDeletion, ["e"])
    }

    // MARK: - The keeper after photos leave a group

    func testAKeeperWhoLeavesIsReplacedByTheBestRemainingPhotoNotTheFirst() {
        let assets = ["a", "b", "c"].enumerated().map { asset($0.element, taken: TimeInterval($0.offset * 10)) }
        let scores = ["a": quality("a", sharpness: 0.95), "b": quality("b", sharpness: 0.2), "c": quality("c", sharpness: 0.9)]
        let model = SimilarPhotosViewModel()
        model.groups = [SimilarGroup(id: "g", assets: assets, bestAssetId: "a", qualityScores: scores, bestReason: .favorite)]
        model.scanState = .completed
        model.selectedForDeletion = ["b", "c"]

        model.pruneGone(["a"])

        XCTAssertEqual(model.groups.first?.assets.map(\.id), ["b", "c"])
        XCTAssertEqual(model.groups.first?.bestAssetId, "c")
        XCTAssertEqual(model.groups.first?.bestReason, .sharpest)
        XCTAssertEqual(model.selectedForDeletion, ["b"], "the new keeper is never marked")
    }
}
