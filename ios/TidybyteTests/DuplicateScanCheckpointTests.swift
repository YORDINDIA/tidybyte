import XCTest
@testable import Tidybyte

/// What a Duplicates scan leaves in its checkpoint, and when. `scan()` reads the
/// photo library, so these tests drive the model's own checkpoint bookkeeping
/// (`beginCheckpointRun`, `receiveCheckpoint`, `cancelScan`, `resetForScan`)
/// the way the scan does, with a runner that stays busy so a scan is "in flight".
@MainActor
final class DuplicateScanCheckpointTests: XCTestCase {
    private typealias Payload = DuplicateFinderViewModel.CheckpointPayload
    private typealias Report = DuplicateFinderViewModel.CheckpointWrite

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
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "DuplicateScanCheckpointTests-\(UUID().uuidString)")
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

    private struct Run {
        let model: DuplicateFinderViewModel
        let runner: ScanRunner
        let token: Int
        let runID: UUID
        let startedAt: Date
    }

    /// A model with a scan in flight: its runner is busy until cancelled. It has
    /// made the checkpoint run `scan()` makes once the library is read.
    private func startRun(scope: SavedScanStore.ScanScope? = .full) throws -> Run {
        let runner = ScanRunner()
        let model = DuplicateFinderViewModel(scanRunner: runner)
        model.currentScope = { scope }
        runner.start { _ in
            _ = try? await Task.sleep(nanoseconds: 60_000_000_000)
        }
        model.scanState = .scanning(0.5)
        let run = Run(model: model, runner: runner, token: try XCTUnwrap(runner.currentToken),
                      runID: UUID(), startedAt: .now)
        model.beginCheckpointRun(run.runID, startedAt: run.startedAt, scope: scope)
        return run
    }

    /// One report of the exact pass, as the service makes it.
    private func report(
        token: Int, runID: UUID, startedAt: Date, cursor: Int, scope: SavedScanStore.ScanScope? = .full
    ) -> Report {
        Report(
            token: token, phase: "exact", cursor: cursor, processedCount: cursor, totalCount: 100,
            progress: Float(cursor) / 100, stamp: DuplicateScanType.exact.rawValue,
            payload: Payload(
                exact: ExactDuplicateCheckpoint(cursor: cursor, hashGroups: [:], skippedCount: 0, modified: [:]),
                visual: nil
            ),
            epoch: ScanResults.epoch, runID: runID, startedAt: startedAt, scope: scope
        )
    }

    private func report(_ run: Run, cursor: Int) -> Report {
        report(token: run.token, runID: run.runID, startedAt: run.startedAt, cursor: cursor)
    }

    private func loadCheckpoint() async -> SavedScanStore.ScanCheckpoint<Payload>? {
        await SavedScanStore.loadCheckpoint(Payload.self, name: savedName, stamp: DuplicateScanType.exact.rawValue)
    }

    // MARK: - Cancel keeps the newest progress

    func testACancelWritesTheReportTheServiceMakesWhileUnwinding() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        run.model.receiveCheckpoint(report(run, cursor: 10))
        let periodic = await loadCheckpoint()
        XCTAssertEqual(periodic?.cursor, 10)

        run.model.cancelScan()
        XCTAssertEqual(run.model.scanState, .idle)
        XCTAssertFalse(run.runner.isRunning)

        // The hashing since the last periodic write: the service reports it as
        // it unwinds, when the runner no longer names the run.
        run.model.receiveCheckpoint(report(run, cursor: 17))
        let kept = await loadCheckpoint()
        XCTAssertEqual(kept?.cursor, 17)
        XCTAssertEqual(kept?.payload.exact?.cursor, 17)
        XCTAssertEqual(kept?.runID, run.runID)
    }

    func testAReportAlreadyOnItsWayWhenTheUserCancelsIsWrittenToo() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        // Nothing was written yet: the first report is still hopping to the
        // main actor when Cancel is tapped.
        run.model.cancelScan()
        run.model.receiveCheckpoint(report(run, cursor: 4))
        let kept = await loadCheckpoint()
        XCTAssertEqual(kept?.cursor, 4)
    }

    func testReportsKeepVersionedWorkAfterALibraryChange() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        let pendingReport = report(run, cursor: 4)
        ScanResults.invalidate()
        run.model.receiveCheckpoint(pendingReport)
        let periodic = await loadCheckpoint()
        XCTAssertEqual(periodic?.cursor, 4)

        let cancelReport = report(run, cursor: 7)
        ScanResults.invalidate()
        run.model.cancelScan()
        run.model.receiveCheckpoint(cancelReport)
        let kept = await loadCheckpoint()
        XCTAssertEqual(kept?.cursor, 7)
        XCTAssertEqual(kept?.runID, run.runID)
    }

    func testAKeptRunWritesNothingOnceTheAccessScopeChanged() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        run.model.cancelScan()
        run.model.currentScope = { .limited }
        run.model.receiveCheckpoint(report(run, cursor: 4))
        let kept = await loadCheckpoint()
        XCTAssertNil(kept)
    }

    // MARK: - Start Over discards

    func testStartOverWritesNothingAfterTheLastPeriodicReport() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        run.model.receiveCheckpoint(report(run, cursor: 10))
        run.model.cancelScan(persistCheckpoint: false)
        run.model.receiveCheckpoint(report(run, cursor: 17))
        let kept = await loadCheckpoint()
        // What was on disk stays; the unwinding report is not added to it.
        XCTAssertEqual(kept?.cursor, 10)
    }

    func testStartOverAsTheViewDoesItLeavesNoFileAndNoLaterWrite() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        run.model.receiveCheckpoint(report(run, cursor: 10))
        let periodic = await loadCheckpoint()
        XCTAssertEqual(periodic?.cursor, 10)

        // The view removes the file, then cancels without keeping.
        SavedScanStore.removeCheckpoint(name: savedName)
        run.model.cancelScan(persistCheckpoint: false)
        run.model.receiveCheckpoint(report(run, cursor: 17))
        let gone = await loadCheckpoint()
        XCTAssertNil(gone)
    }

    func testACancelThatWasKeptThenDiscardedWritesNothingMore() async throws {
        let run = try startRun()
        run.model.cancelScan()
        // Start Over on the screen that is still showing the cancelled scan.
        run.model.cancelScan(persistCheckpoint: false)
        run.model.receiveCheckpoint(report(run, cursor: 5))
        let gone = await loadCheckpoint()
        XCTAssertNil(gone)
    }

    func testARunThatWasNeverKeptWritesNothingAfterItEnded() async throws {
        let run = try startRun()
        // Ended by something other than a user cancel (a replaced scan).
        run.runner.cancel()
        run.model.receiveCheckpoint(report(run, cursor: 5))
        let gone = await loadCheckpoint()
        XCTAssertNil(gone)
    }

    // MARK: - A newer run owns the file

    func testAKeptRunCannotOverwriteTheRunThatFollowedIt() async throws {
        let first = try startRun()
        first.model.receiveCheckpoint(report(first, cursor: 3))
        first.model.cancelScan()

        // Resume: a second run starts and writes its own checkpoint.
        first.runner.start { _ in
            _ = try? await Task.sleep(nanoseconds: 60_000_000_000)
        }
        defer { first.runner.cancel() }
        let secondToken = try XCTUnwrap(first.runner.currentToken)
        let secondID = UUID()
        let secondStart = first.startedAt.addingTimeInterval(5)
        first.model.beginCheckpointRun(secondID, startedAt: secondStart, scope: .full)
        first.model.receiveCheckpoint(report(token: secondToken, runID: secondID, startedAt: secondStart, cursor: 5))

        // The first run's unwinding report, late.
        first.model.receiveCheckpoint(report(first, cursor: 9))
        let current = await loadCheckpoint()
        XCTAssertEqual(current?.runID, secondID)
        XCTAssertEqual(current?.cursor, 5)
    }

    // MARK: - Picks at the start of a scan

    func testAFreshScanClearsTheSavedPicksAndAResumeLeavesThem() async {
        let model = DuplicateFinderViewModel()
        model.selectedForDeletion = ["b", "c"]
        let saved = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(saved, ["b", "c"])

        // A resume: nothing is marked on screen, and the file is not written over.
        model.resetForScan(resuming: true)
        XCTAssertTrue(model.selectedForDeletion.isEmpty)
        let afterResume = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(afterResume, ["b", "c"])

        // A fresh scan replaces the result its picks belonged to.
        model.resetForScan(resuming: false)
        XCTAssertTrue(model.selectedForDeletion.isEmpty)
        let afterFresh = await SavedScanStore.selection(name: savedName)
        XCTAssertEqual(afterFresh, [])
    }

    func testAScanStartClearsBothListsAndTheCountersWhetherFreshOrResumed() {
        for resuming in [false, true] {
            let model = DuplicateFinderViewModel()
            let a = asset("a"), b = asset("b")
            model.exactGroups = [DuplicateGroup(id: "e", assets: [a, b], bestAssetId: "a", type: .exact)]
            model.visualGroups = [DuplicateGroup(id: "v", assets: [a, b], bestAssetId: "a", type: .visual)]
            model.errorMessage = "old"
            model.skippedICloudCount = 3
            model.deletedCount = 2
            model.selectedForDeletion = ["b"]
            model.resetForScan(resuming: resuming)
            XCTAssertTrue(model.exactGroups.isEmpty)
            XCTAssertTrue(model.visualGroups.isEmpty)
            XCTAssertNil(model.errorMessage)
            XCTAssertEqual(model.skippedICloudCount, 0)
            XCTAssertEqual(model.deletedCount, 0)
            XCTAssertTrue(model.selectedForDeletion.isEmpty)
        }
    }

    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo, creationDate: nil, modificationDate: nil, pixelWidth: 10, pixelHeight: 10,
            duration: 0, fileSize: 100, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
    }

    // MARK: - What the file holds

    private func payloadJSON() throws -> [String: Any] {
        let file = SavedScanStore.directory.appending(path: "\(savedName).progress.json")
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        let checkpoint = try XCTUnwrap(root["checkpoint"] as? [String: Any])
        return try XCTUnwrap(checkpoint["payload"] as? [String: Any])
    }

    func testTheFileHoldsNoPhotoIdListAndNoPicks() async throws {
        let run = try startRun()
        defer { run.runner.cancel() }
        run.model.receiveCheckpoint(report(run, cursor: 10))
        _ = await loadCheckpoint()
        let payload = try payloadJSON()
        XCTAssertNil(payload["assetIds"])
        XCTAssertNil(payload["selectedForDeletion"])
        XCTAssertEqual(Set(payload.keys), ["exact"])
    }

    /// A file an earlier version wrote, with the id list and the picks.
    private struct LegacyPayload: Codable, Sendable {
        let assetIds: [String]
        let exact: ExactDuplicateCheckpoint?
        let visual: VisualDuplicateCheckpoint?
        let selectedForDeletion: [String]
    }

    func testAnOldCheckpointWithTheIdListAndPicksStillDecodesAndTheyAreIgnored() async throws {
        let legacy = LegacyPayload(
            assetIds: ["a", "b", "c"],
            exact: ExactDuplicateCheckpoint(
                cursor: 2, hashGroups: ["X": ["a", "b"]], skippedCount: 1, modified: ["a": 1_000, "b": 1_000]
            ),
            visual: VisualDuplicateCheckpoint(
                generationCursor: 0, anchorCursor: 3, attemptedPairs: 4,
                groups: [DuplicateGroupCheckpoint(id: "g", assetIds: ["a", "b"], bestAssetId: "a")],
                candidateSignature: Data([1, 2, 3])
            ),
            selectedForDeletion: ["b"]
        )
        SavedScanStore.saveCheckpoint(
            legacy, name: savedName, stamp: DuplicateScanType.all.rawValue, phase: "complete",
            cursor: 3, processedCount: 3, totalCount: 3, progress: 1, libraryEpoch: 0, scope: .limited,
            runID: UUID(), startedAt: .now
        )
        let loaded = await SavedScanStore.loadCheckpoint(
            Payload.self, name: savedName, stamp: DuplicateScanType.all.rawValue
        )
        let payload = try XCTUnwrap(loaded?.payload)
        XCTAssertEqual(payload.exact, legacy.exact)
        XCTAssertEqual(payload.visual, legacy.visual)
        XCTAssertEqual(loaded?.scope, .limited)
        XCTAssertEqual(loaded?.phase, "complete")
    }

    func testAnOldCheckpointWithoutAnyOfTheNewerFieldsDecodes() throws {
        let json = #"{"assetIds":["a"],"exact":{"cursor":1,"hashGroups":{"X":["a"]},"skippedCount":0}}"#
        let payload = try JSONDecoder().decode(Payload.self, from: Data(json.utf8))
        XCTAssertEqual(payload.exact?.cursor, 1)
        XCTAssertNil(payload.exact?.modified)
        XCTAssertNil(payload.visual)
    }

    func testANewCheckpointRoundTrips() throws {
        let payload = Payload(
            exact: ExactDuplicateCheckpoint(cursor: 2, hashGroups: ["X": ["a", "b"]], skippedCount: 0, modified: ["a": 1]),
            visual: nil
        )
        let restored = try JSONDecoder().decode(Payload.self, from: JSONEncoder().encode(payload))
        XCTAssertEqual(restored.exact, payload.exact)
        XCTAssertNil(restored.visual)
    }
}
