import os
import XCTest
@testable import Tidybyte

/// Smart Categories scans a large library in windows, newest photos first. These
/// tests pin the pure rules (order, the window, where a run starts and stops,
/// progress), prove that a checkpoint written in another order resumes without
/// scanning a finished photo again or skipping an unfinished one, and cover how a
/// partial scan is saved, restored and offered for scanning more.
@MainActor
final class SmartCategoriesWindowedScanTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!

    /// Where crash-loop protection counts runs the system ended.
    private static let interruptionKey = "scanInterruptions.smartCategories"

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "SmartWindowTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
        // The screen restores an interrupted scan by itself only while crash-loop
        // protection allows it; start every test from a clean count.
        UserDefaults.standard.removeObject(forKey: Self.interruptionKey)
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        UserDefaults.standard.removeObject(forKey: Self.interruptionKey)
        SavedScanStore.removeAll()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        ScanResults.resetForTesting()
        try await super.tearDown()
    }

    // MARK: - Order

    func testPhotosAreTakenNewestFirstWithTiesByIdAndUndatedLast() {
        let day = Date(timeIntervalSince1970: 1_700_000_000)
        let photos = [
            makeAsset(id: "b", creationDate: day),
            makeAsset(id: "undated-2", creationDate: nil),
            makeAsset(id: "newest", creationDate: day.addingTimeInterval(60)),
            makeAsset(id: "a", creationDate: day),
            makeAsset(id: "oldest", creationDate: day.addingTimeInterval(-60)),
            makeAsset(id: "undated-1", creationDate: nil)
        ]
        XCTAssertEqual(
            SmartCategoriesViewModel.newestFirst(photos).map(\.id),
            ["newest", "a", "b", "oldest", "undated-1", "undated-2"]
        )
        // The same list in any order gives the same run order.
        XCTAssertEqual(
            SmartCategoriesViewModel.newestFirst(photos.reversed()).map(\.id),
            SmartCategoriesViewModel.newestFirst(photos).map(\.id)
        )
    }

    // MARK: - The plan of a run

    func testALibraryUnderTheWindowRuleIsOneFullRun() {
        for count in [0, 1, 1_000, ScanWindow.minimumRemaining] {
            let plan = CategoryScanPlan.make(photos: makePhotos(count), finished: [])
            XCTAssertEqual(plan.resumeIndex, 0, "count=\(count)")
            XCTAssertEqual(plan.cutIndex, count, "count=\(count)")
            XCTAssertFalse(plan.isPartial, "count=\(count)")
        }
    }

    func testALargerLibraryStartsWithTheNewestWindow() {
        let photos = makePhotos(ScanWindow.minimumRemaining + 1)
        let plan = CategoryScanPlan.make(photos: photos, finished: [])
        XCTAssertTrue(plan.isPartial)
        XCTAssertEqual(plan.resumeIndex, 0)
        XCTAssertEqual(plan.cutIndex, ScanWindow.windowSize)
        let newest = SmartCategoriesViewModel.newestFirst(photos).prefix(ScanWindow.windowSize).map(\.id)
        XCTAssertEqual(Array(plan.ids.prefix(plan.cutIndex)), newest)
    }

    func testOnlyPhotosNotFinishedCountTowardTheWindowRule() {
        let photos = makePhotos(ScanWindow.minimumRemaining + 1_000)
        // 1,000 finished leave exactly the limit: the rest is one run.
        let finished = Set(SmartCategoriesViewModel.newestFirst(photos).prefix(1_000).map(\.id))
        let last = CategoryScanPlan.make(photos: photos, finished: finished)
        XCTAssertFalse(last.isPartial)
        XCTAssertEqual(last.resumeIndex, 1_000)
        XCTAssertEqual(last.cutIndex, photos.count)
        // 999 finished leave one more than the limit: another window.
        let one = Set(SmartCategoriesViewModel.newestFirst(photos).prefix(999).map(\.id))
        let window = CategoryScanPlan.make(photos: photos, finished: one)
        XCTAssertTrue(window.isPartial)
        XCTAssertEqual(window.resumeIndex, 999)
        XCTAssertEqual(window.cutIndex, 999 + ScanWindow.windowSize)
    }

    func testFinishedIdsOfDeletedPhotosDoNotMoveTheCursor() {
        let photos = makePhotos(10)
        let present = Set(photos.prefix(4).map(\.id))
        let plan = CategoryScanPlan.make(photos: photos, finished: present.union(["deleted-1", "deleted-2"]))
        XCTAssertEqual(plan.resumeIndex, 4)
        XCTAssertEqual(Set(plan.ids.prefix(4)), present)
    }

    // MARK: - Resume proof

    /// A checkpoint of an older build lists its ids sorted by id, and a window
    /// leaves finished photos behind it. Resumed under date order, it must not
    /// scan a finished photo again, nor skip an unfinished one, and the cursor
    /// of every checkpoint this run writes must mean "every id before it is done".
    func testACheckpointInIdOrderResumesUnderDateOrderWithoutRepeatsOrGaps() async {
        let photos = makePhotos(4_000)
        let oldIds = photos.map(\.id).sorted()
        let oldCursor = 1_000
        let finished = ScanResume.processedIds(in: oldIds, cursor: oldCursor)
        XCTAssertEqual(finished.count, oldCursor)

        let plan = CategoryScanPlan.make(photos: photos, finished: finished)
        XCTAssertEqual(plan.resumeIndex, oldCursor)
        XCTAssertEqual(Set(plan.ids.prefix(plan.resumeIndex)), finished, "finished photos lead the list")
        XCTAssertEqual(plan.cutIndex, oldCursor + ScanWindow.windowSize)
        XCTAssertTrue(plan.isPartial)
        // The unfinished photos follow newest first.
        let pending = plan.photos[plan.resumeIndex...].map { $0.creationDate ?? .distantPast }
        XCTAssertEqual(pending, pending.sorted(by: >))

        let run = await runWindow(plan, finished: finished)
        XCTAssertEqual(run.analyzed, Array(plan.ids[plan.resumeIndex..<plan.cutIndex]))
        XCTAssertTrue(run.analyzed.allSatisfy { !finished.contains($0) }, "no finished photo is scanned again")
        XCTAssertEqual(run.cursorViolations, 0, "every id before a reported cursor is done")
        XCTAssertEqual(run.resultIds, run.analyzed)

        // The cursor this run saves covers its window, in its own list.
        let nextFinished = ScanResume.processedIds(in: plan.ids, cursor: plan.cutIndex)
        XCTAssertEqual(nextFinished, finished.union(run.analyzed))
        let next = CategoryScanPlan.make(photos: photos, finished: nextFinished)
        XCTAssertEqual(next.resumeIndex, plan.cutIndex)
        // 2,000 are left: the rest is one full run.
        XCTAssertFalse(next.isPartial)
        let last = await runWindow(next, finished: nextFinished)
        XCTAssertEqual(last.cursorViolations, 0)
        XCTAssertTrue(Set(last.analyzed).isDisjoint(with: nextFinished))
        XCTAssertEqual(Set(last.analyzed).union(nextFinished), Set(photos.map(\.id)), "no photo is skipped")
        XCTAssertEqual(last.analyzed.count + nextFinished.count, photos.count, "none is scanned twice")
    }

    func testWindowsCoverTheLibraryOnceNewestFirstAndTheLastRunIsComplete() {
        let photos = makePhotos(7_300)
        var finished: Set<String> = []
        var windows: [[AssetSummary]] = []
        var runs = 0
        while true {
            let plan = CategoryScanPlan.make(photos: photos, finished: finished)
            runs += 1
            let window = Array(plan.photos[plan.resumeIndex..<plan.cutIndex])
            XCTAssertTrue(window.allSatisfy { !finished.contains($0.id) })
            windows.append(window)
            finished = ScanResume.processedIds(in: plan.ids, cursor: plan.cutIndex)
            if !plan.isPartial { break }
            XCTAssertEqual(window.count, ScanWindow.windowSize)
        }
        XCTAssertEqual(runs, 6)
        XCTAssertEqual(windows.last?.count, 2_300)
        XCTAssertEqual(finished, Set(photos.map(\.id)))
        XCTAssertEqual(windows.flatMap { $0 }.count, photos.count)
        // Each window is older than the one before it.
        for (earlier, later) in zip(windows, windows.dropFirst()) {
            let oldestOfEarlier = earlier.compactMap(\.creationDate).min()
            let newestOfLater = later.compactMap(\.creationDate).max()
            XCTAssertNotNil(oldestOfEarlier)
            XCTAssertNotNil(newestOfLater)
            XCTAssertGreaterThan(oldestOfEarlier ?? .distantPast, newestOfLater ?? .distantFuture)
        }
    }

    func testAPhotoAddedBetweenWindowsIsScannedFirstInTheNextOne() {
        var photos = makePhotos(4_000)
        let first = CategoryScanPlan.make(photos: photos, finished: [])
        let finished = ScanResume.processedIds(in: first.ids, cursor: first.cutIndex)
        let added = makeAsset(id: "added", creationDate: .distantFuture)
        photos.append(added)
        let second = CategoryScanPlan.make(photos: photos, finished: finished)
        XCTAssertEqual(second.resumeIndex, first.cutIndex)
        XCTAssertEqual(second.ids[second.resumeIndex], "added")
    }

    func testAPhotoDeletedBetweenWindowsKeepsTheFinishedPrefixIntact() {
        var photos = makePhotos(4_000)
        let first = CategoryScanPlan.make(photos: photos, finished: [])
        let finished = ScanResume.processedIds(in: first.ids, cursor: first.cutIndex)
        let gone = first.ids[3]
        photos.removeAll { $0.id == gone }
        let second = CategoryScanPlan.make(photos: photos, finished: finished)
        XCTAssertEqual(second.resumeIndex, first.cutIndex - 1)
        XCTAssertFalse(second.ids.contains(gone))
    }

    // MARK: - Progress

    func testAWindowsProgressRunsFromZeroToOne() {
        // A run from the start is not changed.
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(0.4, from: 0, to: 1_000), 0.4)
        // A window of photos 1,000 to 2,000: the first photo is 0, the last is 1.
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(0.5, from: 1_000, to: 2_000), 0, accuracy: 0.0001)
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(0.75, from: 1_000, to: 2_000), 0.5, accuracy: 0.0001)
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(1, from: 1_000, to: 2_000), 1)
        // Never outside 0...1, and a window with nothing in it is left alone.
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(0.2, from: 1_000, to: 2_000), 0)
        XCTAssertEqual(SmartCategoriesViewModel.windowProgress(1, from: 5, to: 5), 1)
    }

    // MARK: - Saved scans

    func testAScanSavedBeforeWindowsDecodesAsAWholeScan() throws {
        let json = #"{"scannedAt":0,"photos":[],"skippedAnalysisCount":0,"analyzedPhotoCount":12}"#
        let saved = try JSONDecoder().decode(SmartCategoriesViewModel.SavedScan.self, from: Data(json.utf8))
        XCTAssertNil(saved.scannedCount)
        XCTAssertNil(saved.libraryTotal)
        XCTAssertFalse(SmartCategoriesViewModel.isPartialScan(scanned: saved.scannedCount, total: saved.libraryTotal))
    }

    func testAPartialScanRoundTripsItsCounts() throws {
        let scan = SmartCategoriesViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 5), photos: [], skippedAnalysisCount: 1,
            analyzedPhotoCount: 1_000, scannedCount: 1_000, libraryTotal: 4_000
        )
        let decoded = try JSONDecoder().decode(SmartCategoriesViewModel.SavedScan.self, from: JSONEncoder().encode(scan))
        XCTAssertEqual(decoded.scannedCount, 1_000)
        XCTAssertEqual(decoded.libraryTotal, 4_000)
        XCTAssertTrue(SmartCategoriesViewModel.isPartialScan(scanned: 1_000, total: 4_000))
        XCTAssertFalse(SmartCategoriesViewModel.isPartialScan(scanned: 4_000, total: 4_000))
        XCTAssertFalse(SmartCategoriesViewModel.isPartialScan(scanned: nil, total: 4_000))
        XCTAssertFalse(SmartCategoriesViewModel.isPartialScan(scanned: 1_000, total: nil))
    }

    func testOnlyAnInterruptedRunResumesByItself() {
        XCTAssertTrue(SmartCategoriesViewModel.resumesOnOpen(checkpointPhase: "categorize"))
        XCTAssertFalse(SmartCategoriesViewModel.resumesOnOpen(checkpointPhase: "window"))
    }

    // MARK: - The view model

    func testARestoredPartialScanOffersScanMoreAndKeepsTheBadgeEmpty() async throws {
        let model = SmartCategoriesViewModel()
        try await saveScan(scanned: 1_000, total: 4_000)
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.categorizedPhotos.map(\.id), ["a", "b"])
        XCTAssertTrue(model.hasMore)
        XCTAssertTrue(model.canScanMore)
        XCTAssertEqual(model.scannedCount, 1_000)
        XCTAssertEqual(model.libraryTotal, 4_000)
        XCTAssertNil(ScanResults.counts[.smartCategories], "a partial count is not the tool's badge")
        // Restoring saved the scan again, still as a partial one.
        let again = await SavedScanStore.load(
            SmartCategoriesViewModel.SavedScan.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(again?.payload.scannedCount, 1_000)
        XCTAssertEqual(again?.payload.libraryTotal, 4_000)
    }

    func testAnEmptyOrInvalidatedPartialScanStillRestoresScanMore() async throws {
        await saveWindowCheckpoint(phase: "window")
        for saved in [[], savedPhotos()] {
            try await saveScan(scanned: 2, total: 4, photos: saved)
            SavedScanStore.saveSelection(["a"], name: SmartCategoriesViewModel.savedName)
            let model = SmartCategoriesViewModel()
            // Empty whether there were no matches or all saved assets vanished.
            await model.restoreSavedScan { _ in [:] }
            XCTAssertEqual(model.scanState, .completed)
            XCTAssertTrue(model.canScanMore)
            XCTAssertTrue(model.categorizedPhotos.isEmpty)
            XCTAssertTrue(model.selectedIds.isEmpty)
            XCTAssertEqual(model.scannedCount, 2)
            XCTAssertEqual(model.libraryTotal, 4)
            XCTAssertNil(ScanResults.counts[.smartCategories])
        }
    }

    func testARestoredWholeScanHasNoFooterAndRecordsTheBadge() async throws {
        let model = SmartCategoriesViewModel()
        try await saveScan(scanned: nil, total: nil)
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertFalse(model.hasMore)
        XCTAssertFalse(model.canScanMore)
        XCTAssertEqual(ScanResults.counts[.smartCategories], 2)
        let again = await SavedScanStore.load(
            SmartCategoriesViewModel.SavedScan.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertNil(again?.payload.scannedCount)
    }

    func testAScanThatStoppedAtAWindowIsShownNotResumedByItself() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "window")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(model.scanState, .completed, "the saved scan shows; no scan started")
        XCTAssertTrue(model.hasMore)
    }

    func testScanMoreWaitsForAFinishedScanWithNothingInFlight() async throws {
        // No partial scan: nothing to scan more of.
        let whole = SmartCategoriesViewModel()
        whole.scanMore()
        await Task.yield()
        XCTAssertEqual(whole.scanState, .idle)

        // A partial scan, with a delete in flight.
        let model = SmartCategoriesViewModel()
        try await saveScan(scanned: 1_000, total: 4_000)
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertTrue(model.canScanMore)
        model.isDeleting = true
        model.scanMore()
        await Task.yield()
        XCTAssertEqual(model.scanState, .completed)
        model.isDeleting = false
    }

    func testScanMoreWaitsForASearchInFlight() async throws {
        let started = expectation(description: "search starts")
        let (gate, release) = AsyncStream<Void>.makeStream()
        let model = SmartCategoriesViewModel(search: { _, _ in
            started.fulfill()
            for await _ in gate { break }
            return PhotoSearchResult(query: PhotoSearchQuery(requiredGroups: [["dog"]], excludedLabels: []), message: nil)
        })
        try await saveScan(scanned: 1_000, total: 4_000)
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        model.searchText = "dog"
        let search = model.submitSearch()
        await fulfillment(of: [started], timeout: 2)
        XCTAssertTrue(model.isSearching)
        model.scanMore()
        await Task.yield()
        XCTAssertEqual(model.scanState, .completed)
        release.finish()
        await search?.value
    }

    /// New Scan in the results menu drops what the next scan must not continue
    /// from: the checkpoint, and the partial results saved beside it. Left behind,
    /// the next launch would restore them with a footer, and Scan More would scan
    /// photos that have no result again.
    func testANewScanEmptiesThePartialScanAndDropsItsCheckpoint() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "window")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertTrue(model.hasMore)
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore)
        XCTAssertFalse(model.canScanMore)
        XCTAssertEqual(model.scannedCount, 0)
        let checkpoint = await SavedScanStore.loadCheckpoint(
            WindowCheckpointPayload.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertNil(checkpoint, "the next scan starts from the newest photo")

        let saved = await SavedScanStore.load(
            SmartCategoriesViewModel.SavedScan.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(saved?.payload.photos.count, 0, "the partial results are gone from disk")
        XCTAssertNil(saved?.payload.scannedCount)

        // The next launch shows the start screen, not a partial scan with a footer.
        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.categorizedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    func testANewScanLeavesAFinishedScanOfTheWholeLibraryAlone() async throws {
        try await saveScan(scanned: nil, total: nil)
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(next.categorizedPhotos.map(\.id), ["a", "b"], "the last finished scan is still the one to show")
        XCTAssertFalse(next.hasMore)
    }

    /// Start Over on the banner of the window that Scan More started: the view
    /// removes the checkpoint, and cancelling without a checkpoint empties the
    /// partial results saved from the windows before it.
    func testStartOverOnTheBannerOfAScanMoreEmptiesThePartialScan() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "window")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        model.scanMore()
        model.scanState = .scanning(0.3)

        SavedScanStore.removeCheckpoint(name: SmartCategoriesViewModel.savedName)
        model.cancelScan(persistCheckpoint: false)

        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore)
        XCTAssertFalse(model.canScanMore)
        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.categorizedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    /// Cancel keeps both files: the checkpoint resumes the window, and the saved
    /// scan is what the screen shows until it does.
    func testStartOverDuringAutoResumeClearsPartialResultsBeforeTheyWereLoaded() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "categorize")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }

        SavedScanStore.removeCheckpoint(name: SmartCategoriesViewModel.savedName)
        model.cancelScan(persistCheckpoint: false)

        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertFalse(next.hasMore)
        XCTAssertTrue(next.categorizedPhotos.isEmpty)
    }

    func testStartOverWithLimitedAccessPreservesTheFullLibraryPartialScan() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        SavedScanStore.canTrustLibrary = { false }
        SmartCategoriesViewModel().discardSavedPartialScan()

        let saved = await SavedScanStore.load(
            SmartCategoriesViewModel.SavedScan.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(saved?.payload.scannedCount, 1_000)
        XCTAssertEqual(saved?.payload.libraryTotal, 4_000)
        XCTAssertEqual(saved?.payload.photos.map(\.id), ["a", "b"])
    }

    func testCancelBeforeTheNextWindowStartsPreservesTheWindowCheckpoint() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "window")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        model.scanMore()
        model.cancelScan()

        let checkpoint = await SavedScanStore.loadCheckpointHeader(
            name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(checkpoint?.phase, "window")
    }

    func testCancelOnTheBannerKeepsThePartialScan() async throws {
        try await saveScan(scanned: 1_000, total: 4_000)
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        model.scanMore()
        model.scanState = .scanning(0.3)
        model.cancelScan()
        XCTAssertEqual(model.scanState, .idle)

        let saved = await SavedScanStore.load(
            SmartCategoriesViewModel.SavedScan.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(saved?.payload.photos.map(\.id), ["a", "b"])
        XCTAssertEqual(saved?.payload.scannedCount, 1_000)
    }

    /// After two runs in a row that the system ended, the screen stops resuming.
    /// The saved scan is the part found before the interrupted window, and Scan
    /// More over it would skip the photos that window did, with their results
    /// only in the checkpoint. The start screen stays, and Start Analysis resumes.
    func testAPartialScanBehindAnInterruptedCheckpointStaysOnTheStartScreenWhenResumingIsOff() async throws {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        try await saveScan(scanned: 1_000, total: 4_000)
        await saveWindowCheckpoint(phase: "categorize")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertTrue(model.categorizedPhotos.isEmpty)
        XCTAssertFalse(model.hasMore)
        let kept = await SavedScanStore.loadCheckpoint(
            WindowCheckpointPayload.self, name: SmartCategoriesViewModel.savedName, stamp: currentStamp
        )
        XCTAssertEqual(kept?.phase, "categorize", "Start Analysis resumes it")
    }

    func testAFinishedScanStillShowsBehindAnInterruptedCheckpointWhenResumingIsOff() async throws {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        try await saveScan(scanned: nil, total: nil)
        await saveWindowCheckpoint(phase: "categorize")
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.categorizedPhotos.map(\.id), ["a", "b"])
        XCTAssertFalse(model.hasMore)
    }

    func testChangingTheSensitivityEndsTheOfferToScanMore() async throws {
        let key = AppPreferences.Key.smartCategorySensitivity
        let previous = UserDefaults.standard.object(forKey: key)
        defer { UserDefaults.standard.set(previous, forKey: key) }
        UserDefaults.standard.set(CategorySensitivity.balanced.rawValue, forKey: key)
        let model = SmartCategoriesViewModel()
        try await saveScan(scanned: 1_000, total: 4_000)
        await model.restoreSavedScan { _ in self.library(["a", "b"]) }
        XCTAssertTrue(model.canScanMore)
        let other = CategorySensitivity.allCases.first { $0 != .balanced } ?? .balanced
        UserDefaults.standard.set(other.rawValue, forKey: key)
        XCTAssertTrue(model.hasMore)
        XCTAssertFalse(model.canScanMore, "a window with another setting would mix two in one list")
        model.scanMore()
        await Task.yield()
        XCTAssertEqual(model.scanState, .completed)
    }

    // MARK: - Helpers

    private struct RunOutcome {
        let analyzed: [String]
        let resultIds: [String]
        let cursorViolations: Int
    }

    /// Runs the service over a plan the way the view model does: only the photos
    /// up to the cut, starting after the finished ones, which are skipped. Checks
    /// each reported cursor against "every id before it is done".
    private func runWindow(_ plan: CategoryScanPlan, finished: Set<String>) async -> RunOutcome {
        let service = PhotoCategorizationService(photoService: PhotoLibraryService(), visionService: VisionAnalysisService())
        let window = Array(plan.photos.prefix(plan.cutIndex))
        let ids = window.map(\.id)
        let analyzed = OSAllocatedUnfairLock(initialState: [String]())
        let violations = OSAllocatedUnfairLock(initialState: 0)
        let results = await Task {
            await service.scan(
                photoCount: window.count,
                startIndex: plan.resumeIndex,
                progress: { _ in },
                checkpoint: { _, next in
                    let done = analyzed.withLock { Set($0) }.union(finished)
                    if !ids.prefix(next).allSatisfy(done.contains) { violations.withLock { $0 += 1 } }
                },
                classify: { @Sendable index in
                    let asset = window[index]
                    if finished.contains(asset.id) { return nil }
                    analyzed.withLock { $0.append(asset.id) }
                    return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                }
            )
        }.value
        return RunOutcome(
            analyzed: analyzed.withLock { $0 },
            resultIds: results.map(\.id),
            cursorViolations: violations.withLock { $0 }
        )
    }

    private var currentStamp: String { AppPreferences.smartCategorySensitivity().rawValue }

    private func library(_ ids: [String]) -> [String: AssetSummary] {
        Dictionary(uniqueKeysWithValues: ids.map { ($0, makeAsset(id: $0, creationDate: nil)) })
    }

    private func savedPhotos() -> [SmartCategoriesViewModel.SavedPhoto] {
        ["a", "b"].map {
            .init(id: $0, categories: [.memes], contentLabels: [:], wasAnalyzed: true, modified: nil)
        }
    }

    /// Writes the scan the screen restores, and waits until it is on disk.
    private func saveScan(scanned: Int?, total: Int?, photos: [SmartCategoriesViewModel.SavedPhoto]? = nil) async throws {
        let scan = SmartCategoriesViewModel.SavedScan(
            scannedAt: .now, photos: photos ?? savedPhotos(), skippedAnalysisCount: 0, analyzedPhotoCount: scanned ?? 2,
            scannedCount: scanned, libraryTotal: total
        )
        SavedScanStore.save(scan, name: SmartCategoriesViewModel.savedName, stamp: currentStamp)
        await SavedScanStore.flush()
    }

    private struct WindowCheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let cursor: Int
        let photos: [SmartCategoriesViewModel.SavedPhoto]
        let skippedAnalysisCount: Int
        let analyzedPhotoCount: Int
        let selectedIds: [String]
    }

    private func saveWindowCheckpoint(phase: String) async {
        let payload = WindowCheckpointPayload(
            assetIds: ["a", "b", "c", "d"], cursor: 2, photos: savedPhotos(),
            skippedAnalysisCount: 0, analyzedPhotoCount: 2, selectedIds: []
        )
        SavedScanStore.saveCheckpoint(
            payload, name: SmartCategoriesViewModel.savedName, stamp: currentStamp, phase: phase,
            cursor: 2, processedCount: 2, totalCount: 4, progress: 0.5, libraryEpoch: 0,
            scope: .full, runID: UUID(), startedAt: .now
        )
        await SavedScanStore.flush()
    }

    /// Photos with distinct dates in a scrambled order, so the order a run takes
    /// them in is not the order they are listed or sorted by id.
    private func makePhotos(_ count: Int) -> [AssetSummary] {
        let origin = Date(timeIntervalSince1970: 1_600_000_000)
        return (0..<count).map { index in
            let rank = (index * 7_919) % max(count, 1)
            return makeAsset(id: String(format: "p%05d", index), creationDate: origin.addingTimeInterval(Double(rank) * 60))
        }
    }

    private func makeAsset(id: String, creationDate: Date?) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: creationDate,
            modificationDate: nil,
            pixelWidth: 4000,
            pixelHeight: 3000,
            duration: 0,
            fileSize: 1_000_000,
            filename: "photo.jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }
}
