import XCTest
@testable import Tidybyte

/// The Text Photos scan reads the library newest first and stops at a window
/// (`ScanWindow`) when a lot is left. These tests cover the order, the window
/// rule applied to this tool's candidates, resuming a checkpoint written in
/// another order, and what a restored partial scan shows. `scan(token:)` itself
/// needs the photo library, so it is covered through `TextPhotoScan` and the
/// view model's seams (`finishRun`, `beginContinuation`, `restoreSavedScan`).
@MainActor
final class TextPhotosWindowedScanTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!

    /// Where crash-loop protection counts runs the system ended.
    private static let interruptionKey = "scanInterruptions.textPhotos"

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "TextWindowTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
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

    func testCheckpointRoundTripKeepsVersionsAndDropsAnEditedMatchAndItsPick() throws {
        let model = TextPhotosViewModel()
        let ids = ["edited", "unchanged", "pending"]
        let earlier = Date(timeIntervalSince1970: 1_000)
        let later = earlier.addingTimeInterval(60)
        let checkpoint = TextPhotosViewModel.CheckpointPayload(
            candidateIds: ids, cursor: 2, scanDate: .now,
            photos: [
                "edited": .init(characterCount: 200, modified: earlier),
                "unchanged": .init(characterCount: 200, modified: nil)
            ], skippedAnalysisCount: 0, failedAnalysisCount: 0, selectedIds: ["edited", "unchanged"],
            modificationDates: [earlier, nil, earlier]
        )
        let restored = try JSONDecoder().decode(
            TextPhotosViewModel.CheckpointPayload.self, from: JSONEncoder().encode(checkpoint)
        )
        XCTAssertEqual(restored.modificationDates, [earlier, nil, earlier])
        let current = [
            "edited": photo("edited", modificationDate: later),
            "unchanged": photo("unchanged"),
            "pending": photo("pending", modificationDate: earlier)
        ]
        let reusable = ScanResume.reusableIds(
            in: restored.candidateIds, cursor: restored.cursor, modificationDates: restored.modificationDates,
            current: current, legacyResultDates: { [:] }
        )
        model.restoreCheckpoint(restored, summaries: current, reusableIds: reusable)
        XCTAssertEqual(model.photos.map(\.id), ["unchanged"])
        XCTAssertEqual(model.selectedIds, ["unchanged"])
        XCTAssertEqual(Set(current.keys).subtracting(reusable), ["edited", "pending"])
    }

    // MARK: - Helpers

    private func photo(_ id: String, daysAgo: Int? = 100, modificationDate: Date? = nil) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo,
            creationDate: daysAgo.map { Date.now.addingTimeInterval(-Double($0) * 86_400) },
            modificationDate: modificationDate, pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func photoID(_ index: Int) -> String {
        String(format: "p%05d", index)
    }

    private let textHeavy = TextAmount(characterCount: 200, lineCount: 10)

    /// A model that analyzed `analyzed` photos of a list of `total`, each a text
    /// photo, and ended its run (`partial` or not).
    private func finishedModel(analyzed: Int, total: Int, partial: Bool) -> TextPhotosViewModel {
        let model = TextPhotosViewModel()
        let ids = (0..<total).map(photoID)
        model.beginScan()
        model.beginCheckpoint(candidateIds: ids, cursor: 0)
        for index in 0..<analyzed {
            model.finishCandidate(textHeavy, for: photo(ids[index]), cursor: index + 1, total: total,
                                  publish: { _ in }, checkpoint: { _ in })
        }
        model.finishRun(partial: partial, scanned: analyzed, total: total)
        return model
    }

    /// Runs the scan's window logic over `ids` until a run ends as a full scan,
    /// the way `scan(token:continuing:)` does it: each run analyzes the unfinished
    /// ids before its stop index, and the next run starts from what is finished.
    private struct Run {
        let analyzed: [String]
        let stopIndex: Int
        let isPartial: Bool
        let finishedAfter: Set<String>
    }

    private func runWindows(ids: [String], finished start: Set<String> = []) -> [Run] {
        var finished = start
        var runs: [Run] = []
        while runs.count < 100 {
            let window = TextPhotoScan.window(candidateIds: ids, processed: finished)
            let analyzed = TextPhotoScan.windowIds(in: ids, processed: finished, stopIndex: window.stopIndex)
            finished.formUnion(analyzed)
            runs.append(Run(analyzed: analyzed, stopIndex: window.stopIndex, isPartial: window.isPartial, finishedAfter: finished))
            if !window.isPartial { break }
        }
        return runs
    }

    // MARK: - Order

    func testScanOrderIsNewestFirstWithTheIdSettlingEqualDatesAndUndatedLast() {
        let same = Date(timeIntervalSince1970: 5_000)
        func asset(_ id: String, _ date: Date?) -> AssetSummary {
            AssetSummary(
                id: id, mediaType: .photo, creationDate: date, modificationDate: nil, pixelWidth: 1, pixelHeight: 1,
                duration: 0, fileSize: 1, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
                isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
            )
        }
        let input = [
            asset("c", Date(timeIntervalSince1970: 1_000)), asset("b", same), asset("undated", nil),
            asset("a", same), asset("d", Date(timeIntervalSince1970: 9_000))
        ]
        XCTAssertEqual(TextPhotoScan.scanOrder(input).map(\.id), ["d", "a", "b", "c", "undated"])
        XCTAssertEqual(TextPhotoScan.scanOrder(input.reversed()).map(\.id), ["d", "a", "b", "c", "undated"],
                       "the same list in any input order")
        XCTAssertEqual(TextPhotoScan.scanOrder([]).map(\.id), [])
    }

    // MARK: - The window rule on this tool's candidates

    func testAShortListIsScannedInOneRun() {
        let ids = (0..<2_500).map(photoID)
        let window = TextPhotoScan.window(candidateIds: ids, processed: [])
        XCTAssertEqual(window, TextScanWindow(remaining: 2_500, stopIndex: 2_500, isPartial: false))
        XCTAssertEqual(TextPhotoScan.window(candidateIds: [], processed: []),
                       TextScanWindow(remaining: 0, stopIndex: 0, isPartial: false))
    }

    func testALongListStopsAfterTheWindowSizeOfUnfinishedPhotos() {
        let ids = (0..<2_501).map(photoID)
        let window = TextPhotoScan.window(candidateIds: ids, processed: [])
        XCTAssertEqual(window, TextScanWindow(remaining: 2_501, stopIndex: ScanWindow.windowSize, isPartial: true))

        // Finished photos at the front are skipped and do not use up the window.
        let finished = Set(ids.prefix(500))
        let later = TextPhotoScan.window(candidateIds: ids, processed: finished)
        XCTAssertEqual(later, TextScanWindow(remaining: 2_001, stopIndex: 2_501, isPartial: false),
                       "2,001 left is a short rest: one run takes it all")
    }

    func testTheStopIndexCountsOnlyUnfinishedPhotos() {
        let ids = (0..<6_000).map(photoID)
        let finished = Set(ids.prefix(1_000))
        let window = TextPhotoScan.window(candidateIds: ids, processed: finished)
        XCTAssertEqual(window.remaining, 5_000)
        XCTAssertTrue(window.isPartial)
        XCTAssertEqual(window.stopIndex, 2_000, "1,000 finished, then a window of 1,000 more")
        let analyzed = TextPhotoScan.windowIds(in: ids, processed: finished, stopIndex: window.stopIndex)
        XCTAssertEqual(analyzed, Array(ids[1_000..<2_000]))
    }

    func testWindowIdsAreExactlyTheUnfinishedOnesBeforeTheStop() {
        let ids = ["a", "b", "c", "d", "e", "f"]
        XCTAssertEqual(TextPhotoScan.windowIds(in: ids, processed: ["b", "d"], stopIndex: 5), ["a", "c", "e"])
        XCTAssertEqual(TextPhotoScan.windowIds(in: ids, processed: [], stopIndex: 0), [])
        XCTAssertEqual(TextPhotoScan.windowIds(in: ids, processed: [], stopIndex: 6), ids)
        XCTAssertEqual(TextPhotoScan.windowIds(in: ids, processed: Set(ids), stopIndex: 6), [])
    }

    func testFinishedIdsTheLibraryNoLongerHasDoNotCountAsRemaining() {
        let ids = (0..<2_600).map(photoID)
        // 200 finished photos were deleted since: they are not in the new list.
        let finished = Set((0..<100).map(photoID) + (5_000..<5_200).map(photoID))
        let window = TextPhotoScan.window(candidateIds: ids, processed: finished)
        XCTAssertEqual(window.remaining, 2_500)
        XCTAssertFalse(window.isPartial, "exactly the minimum is still one run")
    }

    func testWindowProgressRunsFromZeroToOneWithinTheWindow() {
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 100, from: 100, to: 1_100), 0)
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 600, from: 100, to: 1_100), 0.5)
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 1_100, from: 100, to: 1_100), 1)
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 5_000, from: 100, to: 1_100), 1)
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 0, from: 100, to: 1_100), 0)
        XCTAssertEqual(TextPhotoScan.windowProgress(cursor: 3, from: 3, to: 3), 1)
    }

    // MARK: - Resuming across orders

    func testACheckpointSavedInIdOrderResumesInDateOrderWithoutRepeatsOrGaps() {
        // The worst case: the newest photos have the highest ids, so the
        // finished prefix of the id-ordered checkpoint is the oldest photos,
        // the tail of the date order.
        let count = 7_000
        let idOrder = (0..<count).map(photoID)
        let dateOrder = Array(idOrder.reversed())
        let savedCursor = 3_333
        let finished = ScanResume.processedIds(in: idOrder, cursor: savedCursor)
        XCTAssertEqual(finished.count, savedCursor)

        // The leading count in the new order is 0: nothing newest is finished.
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: dateOrder, processed: finished), 0)

        let runs = runWindows(ids: dateOrder, finished: finished)
        XCTAssertEqual(runs.map(\.isPartial), [true, true, false])
        let analyzed = runs.flatMap(\.analyzed)
        XCTAssertEqual(analyzed.count, count - savedCursor)
        XCTAssertEqual(Set(analyzed).count, analyzed.count, "no photo is analyzed twice")
        XCTAssertTrue(Set(analyzed).isDisjoint(with: finished), "no finished photo is analyzed again")
        XCTAssertEqual(Set(analyzed).union(finished), Set(idOrder), "no unfinished photo is skipped")
        // Newest first: the first window is the newest photos.
        XCTAssertEqual(runs[0].analyzed, Array(dateOrder[0..<1_000]))
        XCTAssertEqual(runs[1].analyzed, Array(dateOrder[1_000..<2_000]))
    }

    func testEveryIdBeforeTheCursorOfTheOrderTheRunSavesIsFinished() {
        let ids = (0..<5_000).map(photoID).reversed().map { $0 }
        let finished = ScanResume.processedIds(in: (0..<5_000).map(photoID), cursor: 1_200)
        for run in runWindows(ids: ids, finished: finished) {
            // The run's checkpoint is its own list with the cursor at its stop.
            let covered = ScanResume.processedIds(in: ids, cursor: run.stopIndex)
            XCTAssertTrue(covered.isSubset(of: run.finishedAfter), "a cursor never passes an unfinished photo")
            // And resuming from that checkpoint, in the same list, repeats nothing.
            XCTAssertEqual(ScanResume.leadingProcessedCount(in: ids, processed: covered), run.stopIndex)
        }
    }

    func testAnIdOrderedCheckpointAndADateOrderedOneFinishTheSameSet() {
        let idOrder = (0..<6_000).map(photoID)
        let dateOrder = Array(idOrder.reversed())
        // A first run that stopped at the same number of photos in each order.
        let fromIdOrder = ScanResume.processedIds(in: idOrder, cursor: 1_000)
        let fromDateOrder = ScanResume.processedIds(in: dateOrder, cursor: 1_000)
        XCTAssertNotEqual(fromIdOrder, fromDateOrder)
        // Each resumes to the whole library with nothing left over.
        for finished in [fromIdOrder, fromDateOrder] {
            let analyzed = runWindows(ids: dateOrder, finished: finished).flatMap(\.analyzed)
            XCTAssertEqual(Set(analyzed).union(finished), Set(idOrder))
            XCTAssertEqual(analyzed.count, idOrder.count - finished.count)
        }
    }

    func testWindowsCoverTheLibraryOnceNewestFirstAndTheLastRunFinishesIt() {
        let ids = (0..<9_000).map(photoID)
        let runs = runWindows(ids: ids)
        XCTAssertEqual(runs.count, 8, "seven windows of 1,000, then the 2,000 left in one run")
        XCTAssertEqual(runs.map(\.isPartial), [true, true, true, true, true, true, true, false])
        XCTAssertEqual(runs.dropLast().map { $0.analyzed.count }, Array(repeating: 1_000, count: 7))
        XCTAssertEqual(runs.last?.analyzed.count, 2_000)
        XCTAssertEqual(runs.flatMap(\.analyzed), ids, "each photo once, in order")
        XCTAssertEqual(runs.dropLast().map(\.stopIndex), [1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000])
        XCTAssertEqual(runs.last?.stopIndex, 9_000)
    }

    func testNewPhotosAreTheFirstOnesTheNextWindowScans() {
        let old = (0..<6_000).map(photoID)
        let finished = Set(old.prefix(1_000))
        // Five photos newer than all of them arrived since.
        let fresh = (0..<5).map { "new\($0)" }
        let ids = fresh + old
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: ids, processed: finished), 0)
        let window = TextPhotoScan.window(candidateIds: ids, processed: finished)
        XCTAssertTrue(window.isPartial)
        let analyzed = TextPhotoScan.windowIds(in: ids, processed: finished, stopIndex: window.stopIndex)
        XCTAssertEqual(analyzed.count, ScanWindow.windowSize)
        XCTAssertEqual(Array(analyzed.prefix(5)), fresh)
        XCTAssertEqual(analyzed[5], old[1_000])
    }

    func testPhotosDeletedFromTheFrontDoNotStopTheFinishedPrefix() {
        let old = (0..<4_000).map(photoID)
        let finished = Set(old.prefix(1_000))
        // 100 of the finished photos were deleted: the list starts later.
        let ids = Array(old.dropFirst(100))
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: ids, processed: finished), 900)
        let window = TextPhotoScan.window(candidateIds: ids, processed: finished)
        XCTAssertEqual(window.remaining, 3_000)
        XCTAssertTrue(window.isPartial)
        XCTAssertEqual(window.stopIndex, 900 + 1_000)
    }

    // MARK: - Which checkpoint restore continues

    func testOnlyAKeptWindowUnderFullAccessIsShownInsteadOfResumed() {
        let phase = TextPhotoScan.partialPhase
        XCTAssertTrue(TextPhotoScan.isContinuableWindow(phase: phase, cursor: 1_000, listCount: 24_000, scopeMatches: true))
        XCTAssertFalse(TextPhotoScan.isContinuableWindow(phase: TextPhotoScan.analyzePhase, cursor: 1_000, listCount: 24_000, scopeMatches: true),
                       "a run the system ended resumes")
        XCTAssertFalse(TextPhotoScan.isContinuableWindow(phase: phase, cursor: 1_000, listCount: 24_000, scopeMatches: false))
        XCTAssertFalse(TextPhotoScan.isContinuableWindow(phase: phase, cursor: 25_000, listCount: 24_000, scopeMatches: true), "corrupt")
        XCTAssertFalse(TextPhotoScan.isContinuableWindow(phase: phase, cursor: -1, listCount: 24_000, scopeMatches: true))
        XCTAssertFalse(TextPhotoScan.isContinuableWindow(phase: phase, cursor: 24_000, listCount: 24_000, scopeMatches: true), "nothing left")
    }

    func testTheCheckpointStampDoesNotDependOnTheAgeMenu() {
        // One stamp for every age: a checkpoint saved under one choice of the menu
        // is found again after the menu moved, and after a relaunch.
        XCTAssertFalse(TextPhotoAge.allCases.map(\.rawValue).contains(TextPhotoScan.checkpointStamp))
    }

    // MARK: - Scan More: when it starts

    func testScanMoreStartsOnlyFromAFinishedPartialScanWithNothingRunningOrDeleting() {
        func can(hasMore: Bool = true, state: ScanState = .completed, deleting: Bool = false,
                 running: Bool = false, window: Bool = true) -> Bool {
            TextPhotoScan.canScanMore(hasMore: hasMore, state: state, isDeleting: deleting, isRunning: running, hasWindow: window)
        }
        XCTAssertTrue(can())
        XCTAssertFalse(can(hasMore: false))
        XCTAssertFalse(can(state: .idle))
        XCTAssertFalse(can(state: .scanning(0.5)))
        XCTAssertFalse(can(deleting: true))
        XCTAssertFalse(can(running: true), "a second appearance of the footer starts nothing")
        XCTAssertFalse(can(window: false))
    }

    func testScanMoreDoesNothingUnlessAFinishedPartialScanIsOnScreen() {
        // Nothing scanned yet.
        let idle = TextPhotosViewModel()
        idle.scanMore()
        XCTAssertFalse(idle.isScanTaskActive)
        XCTAssertEqual(idle.scanState, .idle)

        // A finished scan of the whole library.
        let full = finishedModel(analyzed: 3, total: 3, partial: false)
        full.scanMore()
        XCTAssertFalse(full.isScanTaskActive)
        XCTAssertEqual(full.scanState, .completed)

        // A partial scan while a delete is in flight.
        let partial = finishedModel(analyzed: 3, total: 5_000, partial: true)
        partial.isDeleting = true
        partial.scanMore()
        XCTAssertFalse(partial.isScanTaskActive)
        XCTAssertEqual(partial.scanState, .completed)

        // A partial scan whose state is not `.completed`.
        partial.isDeleting = false
        partial.scanState = .scanning(0.5)
        partial.scanMore()
        XCTAssertFalse(partial.isScanTaskActive)
        XCTAssertEqual(partial.scanProgress, 0.5)
    }

    // MARK: - The finished window

    func testAPartialRunEndsAsAFinishedScanThatCanBeActedOn() {
        let model = finishedModel(analyzed: 5, total: 3_000, partial: true)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.scannedCount, 5)
        XCTAssertEqual(model.libraryTotal, 3_000)
        XCTAssertEqual(model.photos.count, 5)
        XCTAssertEqual(model.visiblePhotos.count, 5)
        XCTAssertTrue(model.livePhotos.isEmpty, "live results are display only and end with the run")
        // Select, delete and swipe are available, as after any finished scan.
        model.selectAll()
        XCTAssertEqual(model.selectedIds.count, 5)
        XCTAssertEqual(model.swipeReviewRoute.deckKey, "textPhotos.\(model.age.rawValue)")
    }

    func testAFullRunEndsWithNothingMoreToScan() {
        let model = finishedModel(analyzed: 4, total: 4, partial: false)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(model.libraryTotal, 4)
        XCTAssertEqual(model.scannedCount, 4)
    }

    func testAPartialScanRecordsNoBadgeCountAndTheLaterFullRunDoes() {
        let model = finishedModel(analyzed: 5, total: 3_000, partial: true)
        XCTAssertNil(ScanResults.counts[.textPhotos], "a partial count would read as the library's")
        // Deleting from the partial results, and filtering them, record nothing either.
        model.photos.removeAll { $0.id == photoID(0) }
        model.age = .threeMonths
        model.age = .oneMonth
        XCTAssertNil(ScanResults.counts[.textPhotos])

        // The next window keeps the results on screen and picks.
        model.selectAll()
        let picks = model.selectedIds
        model.beginContinuation()
        XCTAssertEqual(model.scanState, .scanning(0))
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(model.photos.count, 4)
        XCTAssertEqual(model.selectedIds, picks, "the picks survive the next window")
        XCTAssertEqual(model.livePhotos.map(\.id), model.photos.map(\.id), "no empty list shows while the window starts")
        XCTAssertEqual(model.liveVisiblePhotos().count, 4)
        XCTAssertNil(ScanResults.counts[.textPhotos])

        // It finds one more and finishes the library.
        let ids = (0..<5).map(photoID)
        model.beginCheckpoint(candidateIds: ids, cursor: 4)
        model.finishCandidate(textHeavy, for: photo("extra"), cursor: 5, total: 5, publish: { _ in }, checkpoint: { _ in })
        model.finishRun(partial: false, scanned: 5, total: 5)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(model.photos.count, 5)
        XCTAssertEqual(model.selectedIds, picks)
        // From here, a change to the list records its count, as for any full scan.
        model.photos.removeAll { $0.id == "extra" }
        XCTAssertEqual(ScanResults.counts[.textPhotos], model.visiblePhotos.count)
    }

    func testAContinuationKeepsTheNotesAndTheErrorIsCleared() {
        let model = TextPhotosViewModel()
        model.beginScan()
        let ids = (0..<4_000).map(photoID)
        model.beginCheckpoint(candidateIds: ids, cursor: 0)
        model.finishCandidate(nil, for: photo(ids[0]), cursor: 1, total: 4_000, publish: { _ in }, checkpoint: { _ in })
        model.finishCandidate(TextAmount(characterCount: 0, lineCount: 0, succeeded: false), for: photo(ids[1]),
                              cursor: 2, total: 4_000, publish: { _ in }, checkpoint: { _ in })
        model.finishRun(partial: true, scanned: 2, total: 4_000)
        model.errorMessage = "old"
        model.beginContinuation()
        XCTAssertEqual(model.skippedAnalysisCount, 1)
        XCTAssertEqual(model.failedAnalysisCount, 1)
        XCTAssertNil(model.errorMessage)
    }

    func testANewScanForgetsTheWindow() {
        let model = finishedModel(analyzed: 3, total: 5_000, partial: true)
        model.beginScan()
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(model.scannedCount, 0)
        XCTAssertEqual(model.libraryTotal, 0)
        XCTAssertTrue(model.photos.isEmpty)
    }

    func testTheCheckpointOfAFinishedWindowCarriesItsListAndCursor() throws {
        let model = finishedModel(analyzed: 3, total: 5_000, partial: true)
        let payload = model.checkpointPayload()
        XCTAssertEqual(payload.candidateIds, (0..<5_000).map(photoID))
        XCTAssertEqual(payload.cursor, 3)
        XCTAssertEqual(Set(payload.photos.keys), Set((0..<3).map(photoID)))
        // And it survives the disk, with everything Scan More needs.
        let data = try JSONEncoder().encode(payload)
        let decoded = try JSONDecoder().decode(TextPhotosViewModel.CheckpointPayload.self, from: data)
        XCTAssertEqual(decoded.cursor, 3)
        XCTAssertEqual(decoded.candidateIds.count, 5_000)
    }

    // MARK: - Restoring a saved scan

    private func restoredModel(
        ids: [String], window: (cursor: Int, listCount: Int)?, phase: String = TextPhotoScan.partialPhase,
        skipped: Int = 0, failed: Int = 0, isPartial: Bool? = nil
    ) async -> TextPhotosViewModel {
        let saved = Dictionary(uniqueKeysWithValues: ids.map {
            ($0, TextPhotosViewModel.SavedPhoto(characterCount: 120, modified: nil))
        })
        SavedScanStore.save(
            TextPhotosViewModel.SavedScan(
                scannedAt: Date(timeIntervalSince1970: 100), age: .oneMonth, photos: saved, isPartial: isPartial
            ),
            name: TextPhotosViewModel.savedName
        )
        if let window {
            let payload = TextPhotosViewModel.CheckpointPayload(
                candidateIds: (0..<window.listCount).map(photoID), cursor: window.cursor, scanDate: .now,
                photos: [:], skippedAnalysisCount: skipped, failedAnalysisCount: failed, selectedIds: []
            )
            SavedScanStore.saveCheckpoint(
                payload, name: TextPhotosViewModel.savedName, stamp: TextPhotoScan.checkpointStamp,
                phase: phase, cursor: window.cursor, processedCount: window.cursor, totalCount: window.listCount,
                progress: Float(window.cursor) / Float(window.listCount),
                libraryEpoch: 0, scope: .full, runID: UUID(), startedAt: .now
            )
        }
        let library = Dictionary(uniqueKeysWithValues: ids.map { ($0, photo($0)) })
        let model = TextPhotosViewModel()
        await model.restoreSavedScan { _ in library }
        return model
    }

    func testRestoringAPartialScanShowsTheFooterStateAndLeavesTheBadgeAlone() async {
        let model = await restoredModel(ids: ["a", "b"], window: (1_000, 24_000), skipped: 3, failed: 2)
        XCTAssertFalse(model.isScanTaskActive, "the saved scan is shown, not scanned again")
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(Set(model.photos.map(\.id)), ["a", "b"])
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.scannedCount, 1_000)
        XCTAssertEqual(model.libraryTotal, 24_000)
        XCTAssertEqual(model.skippedAnalysisCount, 3)
        XCTAssertEqual(model.failedAnalysisCount, 2)
        XCTAssertNil(ScanResults.counts[.textPhotos])
        model.photos.removeAll { $0.id == "a" }
        XCTAssertNil(ScanResults.counts[.textPhotos])

        // The checkpoint stays: Scan More and the next launch go on from it.
        let kept = await SavedScanStore.loadCheckpoint(
            TextPhotosViewModel.CheckpointPayload.self, name: TextPhotosViewModel.savedName,
            stamp: TextPhotoScan.checkpointStamp
        )
        XCTAssertEqual(kept?.phase, TextPhotoScan.partialPhase)
        XCTAssertEqual(kept?.cursor, 1_000)
    }

    func testRestoringAPartialScanWithNoMatchShowsTheFooterStateToo() async {
        let model = await restoredModel(ids: [], window: (1_000, 24_000))
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertTrue(model.photos.isEmpty)
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.libraryTotal, 24_000)
    }

    func testRestoringAFullScanHasNoFooterAndRecordsItsCount() async {
        let model = await restoredModel(ids: ["a", "b"], window: nil)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(ScanResults.counts[.textPhotos], 2)
    }

    func testRestoringWithNothingSavedLeavesTheStartScreen() async {
        let model = await restoredModel(ids: [], window: nil)
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore)
    }

    func testNewScanDropsThePartialScanItsCheckpointAndItsSavedResults() async {
        let model = await restoredModel(ids: ["a"], window: (1_000, 24_000))
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore)
        let checkpoint = await SavedScanStore.loadCheckpoint(
            TextPhotosViewModel.CheckpointPayload.self, name: TextPhotosViewModel.savedName,
            stamp: TextPhotoScan.checkpointStamp
        )
        XCTAssertNil(checkpoint, "the next scan starts from the newest photo")
        // The next launch must not show the partial results as a whole library.
        let next = TextPhotosViewModel()
        await next.restoreSavedScan { _ in ["a": self.photo("a")] }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.photos.isEmpty)
    }

    // MARK: - A partial scan with no window to go on from

    func testASavedPartialScanIsMarkedAndAScanOfTheWholeLibraryIsNot() async throws {
        let partial = finishedModel(analyzed: 3, total: 5_000, partial: true)
        XCTAssertTrue(partial.hasMore)
        await SavedScanStore.flush()
        let savedPartial = await SavedScanStore.load(TextPhotosViewModel.SavedScan.self, name: TextPhotosViewModel.savedName)
        XCTAssertEqual(savedPartial?.payload.isPartial, true)

        let whole = finishedModel(analyzed: 3, total: 3, partial: false)
        XCTAssertFalse(whole.hasMore)
        await SavedScanStore.flush()
        let savedWhole = await SavedScanStore.load(TextPhotosViewModel.SavedScan.self, name: TextPhotosViewModel.savedName)
        XCTAssertNil(savedWhole?.payload.isPartial)
        let json = try JSONEncoder().encode(TextPhotosViewModel.SavedScan(scannedAt: .now, age: .oneMonth, photos: [:]))
        XCTAssertFalse(String(decoding: json, as: UTF8.self).contains("isPartial"), "a file from before windows has no such key")
    }

    /// After two runs in a row that the system ended, the screen stops resuming.
    /// The window's checkpoint is an interrupted run then, and the saved scan is
    /// only what was found before it. Shown as it is, it would look like the
    /// whole library, with no footer and a badge count.
    func testAPartialScanWhoseRunsTheSystemEndedStaysOnTheStartScreen() async {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        let model = await restoredModel(
            ids: ["a"], window: (10, 40), phase: TextPhotoScan.analyzePhase, isPartial: true
        )
        XCTAssertFalse(model.isScanTaskActive)
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertTrue(model.photos.isEmpty)
        XCTAssertFalse(model.hasMore)
        XCTAssertNil(ScanResults.counts[.textPhotos])
        let kept = await SavedScanStore.loadCheckpoint(
            TextPhotosViewModel.CheckpointPayload.self, name: TextPhotosViewModel.savedName,
            stamp: TextPhotoScan.checkpointStamp
        )
        XCTAssertEqual(kept?.phase, TextPhotoScan.analyzePhase, "Start Analysis resumes it")
    }

    func testAPartialScanWithNoCheckpointLeftStaysOnTheStartScreen() async {
        let model = await restoredModel(ids: ["a"], window: nil, isPartial: true)
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertTrue(model.photos.isEmpty)
        XCTAssertNil(ScanResults.counts[.textPhotos])
    }

    func testAFinishedScanStillShowsBehindAnInterruptedRescanWhenResumingIsOff() async {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        let model = await restoredModel(ids: ["a"], window: (10, 40), phase: TextPhotoScan.analyzePhase)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.photos.map(\.id), ["a"])
        XCTAssertFalse(model.hasMore)
    }

    func testAnInterruptedWindowResumesWhenTheScreenOpens() async {
        let model = await restoredModel(
            ids: ["a"], window: (10, 40), phase: TextPhotoScan.analyzePhase, isPartial: true
        )
        defer { model.cancelScan(persistCheckpoint: false) }
        XCTAssertTrue(model.isScanTaskActive, "an interrupted run goes on by itself")
    }

    // MARK: - New Scan and Start Over

    /// Start Over on the banner of the window that Scan More started: the view
    /// removes the checkpoint, and the partial results saved from the windows
    /// before it go with it.
    func testStartOverOnTheBannerOfAScanMoreEmptiesThePartialScan() async {
        let model = await restoredModel(ids: ["a"], window: (10, 40), isPartial: true)
        XCTAssertTrue(model.hasMore)
        model.scanMore()
        XCTAssertTrue(model.isScanTaskActive)
        model.scanState = .scanning(0.3)

        SavedScanStore.removeCheckpoint(name: TextPhotosViewModel.savedName)
        model.cancelScan(persistCheckpoint: false)

        XCTAssertFalse(model.isScanTaskActive)
        XCTAssertEqual(model.scanState, .idle)
        let next = TextPhotosViewModel()
        await next.restoreSavedScan { _ in ["a": self.photo("a")] }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.photos.isEmpty)
    }

    func testNewScanOfAFullScanLeavesItsSavedResults() async {
        let model = await restoredModel(ids: ["a"], window: nil)
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        let next = TextPhotosViewModel()
        await next.restoreSavedScan { _ in ["a": self.photo("a")] }
        XCTAssertEqual(next.photos.map(\.id), ["a"], "the last finished scan is still the one to show")
    }
}
