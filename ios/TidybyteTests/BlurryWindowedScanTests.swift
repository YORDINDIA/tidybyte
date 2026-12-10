import XCTest
@testable import Tidybyte

/// The Blurry scan reads the library newest first and stops at a window
/// (`ScanWindow`) when a lot is left. These tests cover the order, the window
/// rule applied to this tool's photos, resuming a checkpoint written in another
/// order, and what a restored partial scan shows. `scan(token:)` itself needs
/// the photo library, so it is covered through `BlurryScanPlan` and the saved
/// scan.
@MainActor
final class BlurryWindowedScanTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!
    private var originalSensitivity: Any?

    private typealias Window = BlurryPhotosViewModel.SavedScan.Window

    /// Where crash-loop protection counts runs the system ended.
    private static let interruptionKey = "scanInterruptions.blurry"

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        originalSensitivity = UserDefaults.standard.object(forKey: AppPreferences.Key.blurSensitivity)
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "BlurryWindowTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
        AppPreferences.saveBlurSensitivity(.medium)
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
        UserDefaults.standard.set(originalSensitivity, forKey: AppPreferences.Key.blurSensitivity)
        ScanResults.resetForTesting()
        try await super.tearDown()
    }

    // MARK: - Helpers

    private func photo(_ id: String, day: Int? = 0, screenshot: Bool = false, portrait: Bool = false) -> AssetSummary {
        var asset = AssetSummary(
            id: id, mediaType: .photo,
            creationDate: day.map { Date(timeIntervalSince1970: Double($0) * 86_400) },
            modificationDate: nil, pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: screenshot, isLocallyAvailable: true
        )
        asset.isPortraitMode = portrait
        return asset
    }

    private func photoID(_ index: Int) -> String {
        String(format: "p%05d", index)
    }

    /// `count` photos where a smaller index is a newer photo.
    private func library(_ count: Int, screenshotEvery: Int? = nil) -> [AssetSummary] {
        (0..<count).map { index in
            photo(photoID(index), day: 100_000 - index, screenshot: screenshotEvery.map { index % $0 == 0 } ?? false)
        }
    }

    private func savedScan(ids: [String], window: Window?) -> BlurryPhotosViewModel.SavedScan {
        BlurryPhotosViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 100),
            photos: ids.map { .init(id: $0, blurScore: 0.8, luminance: 0.4, categories: [.blurry],
                                    smudgeConfidence: nil, modified: nil) },
            supportsLensSmudge: false, skippedScreenshotCount: 0, skippedAnalysisCount: 0, skippedSmudgeCount: 0,
            window: window
        )
    }

    // MARK: - Order

    func testNewestFirstOrdersByDateThenIdAndPutsUndatedLast() {
        let photos = [
            photo("z", day: 1), photo("b", day: 3), photo("a", day: 3),
            photo("m", day: 2), photo("n", day: nil), photo("c", day: nil)
        ]
        XCTAssertEqual(BlurryPhotosViewModel.newestFirst(photos).map(\.id), ["a", "b", "m", "z", "c", "n"])
        XCTAssertEqual(BlurryPhotosViewModel.newestFirst(photos.reversed()).map(\.id), ["a", "b", "m", "z", "c", "n"],
                       "the same order whatever order PhotoKit lists them in")
    }

    // MARK: - The window rule on this tool's photos

    func testALibraryWithNothingFinishedRunsInOneGoWhenSmall() {
        let photos = library(10) + [photo("shot", day: 5, screenshot: true), photo("portrait", day: 6, portrait: true)]
        let plan = BlurryScanPlan.make(photos: photos, finished: [])
        XCTAssertFalse(plan.isPartial)
        XCTAssertEqual(plan.resumeIndex, 0)
        XCTAssertEqual(plan.cutIndex, photos.count)
        XCTAssertEqual(plan.eligibleTotal, 10)
        XCTAssertEqual(plan.eligibleScanned, 10)
    }

    func testTheWindowStartsPastTheMinimumAndStopsAtItsSize() {
        let atLimit = BlurryScanPlan.make(photos: library(ScanWindow.minimumRemaining), finished: [])
        XCTAssertFalse(atLimit.isPartial)
        XCTAssertEqual(atLimit.cutIndex, ScanWindow.minimumRemaining)

        let over = BlurryScanPlan.make(photos: library(ScanWindow.minimumRemaining + 1), finished: [])
        XCTAssertTrue(over.isPartial)
        XCTAssertEqual(over.cutIndex, ScanWindow.windowSize)
        XCTAssertEqual(over.eligibleScanned, ScanWindow.windowSize)
        XCTAssertEqual(over.eligibleTotal, ScanWindow.minimumRemaining + 1)
        XCTAssertEqual(over.photos.prefix(over.cutIndex).map(\.id), (0..<ScanWindow.windowSize).map(photoID),
                       "the window holds the newest photos")
    }

    func testScreenshotsAndPortraitsDoNotUseUpTheWindow() {
        // Every tenth photo is a screenshot: 3,100 photos, 2,790 to analyze.
        let photos = library(3_100, screenshotEvery: 10)
        let plan = BlurryScanPlan.make(photos: photos, finished: [])
        XCTAssertTrue(plan.isPartial)
        XCTAssertEqual(plan.eligibleTotal, 2_790)
        XCTAssertEqual(plan.eligibleScanned, ScanWindow.windowSize)
        let window = plan.photos.prefix(plan.cutIndex)
        XCTAssertEqual(window.filter { BlurryPhotosViewModel.shouldAnalyze($0) }.count, ScanWindow.windowSize)
        XCTAssertTrue(BlurryPhotosViewModel.shouldAnalyze(window[window.endIndex - 1]),
                      "the window ends on a photo that was analyzed")
        XCTAssertGreaterThan(plan.cutIndex, ScanWindow.windowSize, "the screenshots inside the window ride along")

        // Few photos to analyze: no window, even though the list is long.
        let mostlyScreenshots = (0..<4_000).map { photo(photoID($0), day: 100_000 - $0, screenshot: $0 % 4 != 0) }
        let small = BlurryScanPlan.make(photos: mostlyScreenshots, finished: [])
        XCTAssertFalse(small.isPartial)
        XCTAssertEqual(small.cutIndex, mostlyScreenshots.count)
        XCTAssertEqual(small.eligibleTotal, 1_000)
    }

    func testAnEmptyOrAllIneligibleLibraryIsAFullScan() {
        let none = BlurryScanPlan.make(photos: [], finished: [])
        XCTAssertFalse(none.isPartial)
        XCTAssertEqual(none.cutIndex, 0)
        XCTAssertEqual(none.eligibleTotal, 0)

        let shots = (0..<5).map { photo(photoID($0), day: $0, screenshot: true) }
        let plan = BlurryScanPlan.make(photos: shots, finished: [])
        XCTAssertFalse(plan.isPartial)
        XCTAssertEqual(plan.cutIndex, 5)
        XCTAssertEqual(plan.eligibleTotal, 0)
        XCTAssertEqual(plan.eligibleScanned, 0)
    }

    // MARK: - Resuming in another order

    /// A checkpoint an older build wrote lists the ids sorted by id. Resuming it
    /// in date order must not scan a finished photo again or skip an unfinished
    /// one, and the cursor the new run saves must name exactly the finished ones.
    func testACheckpointWrittenInIdOrderResumesInDateOrderWithoutRepeatsOrGaps() {
        // Dates unrelated to ids, so the two orders disagree.
        let photos = (0..<3_000).map { photo(photoID($0), day: ($0 * 7_919) % 3_000) }
        let idOrder = photos.map(\.id).sorted()
        let cursor = 1_200
        let finished = ScanResume.processedIds(in: idOrder, cursor: cursor)
        XCTAssertEqual(finished.count, cursor)

        let plan = BlurryScanPlan.make(photos: photos.shuffled(), finished: finished)

        XCTAssertEqual(plan.resumeIndex, cursor)
        XCTAssertTrue(plan.photos.prefix(plan.resumeIndex).allSatisfy { finished.contains($0.id) },
                      "everything before the cursor is finished")
        XCTAssertTrue(plan.photos.dropFirst(plan.resumeIndex).allSatisfy { !finished.contains($0.id) },
                      "nothing after the cursor is finished, so nothing finished is scanned again")
        XCTAssertEqual(Set(plan.ids), Set(photos.map(\.id)), "every photo is in the list: none is skipped")
        XCTAssertEqual(plan.ids.count, photos.count)
        let unfinished = photos.filter { !finished.contains($0.id) }
        XCTAssertEqual(plan.photos.dropFirst(plan.resumeIndex).map(\.id),
                       BlurryPhotosViewModel.newestFirst(unfinished).map(\.id),
                       "the rest is scanned newest first")
        // The cursor the checkpoint uses to find the leading finished photos.
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: plan.ids, processed: finished), plan.resumeIndex)
        // 1,800 left is under the minimum, so this run scans them all.
        XCTAssertFalse(plan.isPartial)
        XCTAssertEqual(plan.cutIndex, photos.count)
    }

    /// A window that stops with finished photos still ahead of it (the first
    /// run after an upgrade) must save a cursor that covers all of them, or the
    /// next window would scan them again.
    func testAWindowSavesACursorThatCoversEveryFinishedPhoto() {
        let photos = (0..<6_000).map { photo(photoID($0), day: ($0 * 7_919) % 6_000) }
        let idOrder = photos.map(\.id).sorted()
        let finished = ScanResume.processedIds(in: idOrder, cursor: 2_000)

        let plan = BlurryScanPlan.make(photos: photos, finished: finished)
        XCTAssertTrue(plan.isPartial)
        let saved = ScanResume.processedIds(in: plan.ids, cursor: plan.cutIndex)
        let window = Set(plan.photos[plan.resumeIndex..<plan.cutIndex].map(\.id))
        XCTAssertEqual(window.count, ScanWindow.windowSize)
        XCTAssertTrue(window.isDisjoint(with: finished))
        XCTAssertEqual(saved, finished.union(window),
                       "the next resume finishes exactly what was finished before plus this window")
    }

    func testIdsTheLibraryNoLongerHasDoNotMoveTheCursor() {
        let photos = library(20)
        let finished: Set<String> = [photoID(0), photoID(1), photoID(2), "deleted-elsewhere"]
        let plan = BlurryScanPlan.make(photos: photos, finished: finished)
        XCTAssertEqual(plan.resumeIndex, 3)
        XCTAssertEqual(plan.eligibleTotal, 20)
        XCTAssertEqual(plan.eligibleScanned, 20)
    }

    /// The budget counts from the cursor the run resumes at, so a window the
    /// system ended is followed by a run of a full window, not by its remainder.
    /// A window is a soft bound (see `BlurryScanPlan.make`); this pins that choice.
    func testAResumedWindowCountsItsBudgetFromTheCursorAndMayRunPastTheWindow() {
        let photos = library(4_000)
        let finished = Set(photos.prefix(400).map(\.id))
        let plan = BlurryScanPlan.make(photos: photos, finished: finished)
        XCTAssertTrue(plan.isPartial)
        XCTAssertEqual(plan.resumeIndex, 400)
        XCTAssertEqual(plan.cutIndex - plan.resumeIndex, ScanWindow.windowSize)
        XCTAssertEqual(plan.eligibleScanned, 400 + ScanWindow.windowSize)
        XCTAssertLessThan(plan.cutIndex, 2 * ScanWindow.windowSize, "fewer than two windows in all")
    }

    // MARK: - Windows across runs

    func testWindowsCoverTheLibraryOnceNewestFirstAndTheLastRunFinishesIt() {
        let photos = library(6_500)
        var finished = Set<String>()
        var scanned: [String] = []
        var partialRuns = 0
        var last: BlurryScanPlan?
        for _ in 0..<20 {
            let plan = BlurryScanPlan.make(photos: photos.shuffled(), finished: finished)
            let run = plan.photos[plan.resumeIndex..<plan.cutIndex].map(\.id)
            XCTAssertTrue(Set(run).isDisjoint(with: finished), "a photo is never scanned twice")
            scanned += run
            // What the checkpoint says is finished once this run ends.
            let after = ScanResume.processedIds(in: plan.ids, cursor: plan.cutIndex)
            XCTAssertEqual(after, finished.union(run))
            finished = after
            XCTAssertEqual(plan.eligibleScanned, finished.count)
            last = plan
            guard plan.isPartial else { break }
            partialRuns += 1
            XCTAssertEqual(run.count, ScanWindow.windowSize)
        }
        // 6,500 left, then 5,500, 4,500 and 3,500 are windows; 2,500 is the end.
        XCTAssertEqual(partialRuns, 4)
        XCTAssertEqual(last?.isPartial, false)
        XCTAssertEqual(last?.eligibleTotal, 6_500)
        XCTAssertEqual(last?.eligibleScanned, 6_500)
        XCTAssertEqual(last?.cutIndex, 6_500)
        XCTAssertEqual(scanned, photos.map(\.id), "newest first, each photo once")
    }

    func testNewPhotosAreTheFirstOnesTheNextWindowScans() {
        let photos = library(4_000)
        let first = BlurryScanPlan.make(photos: photos, finished: [])
        XCTAssertTrue(first.isPartial)
        let finished = Set(first.photos.prefix(first.cutIndex).map(\.id))

        let fresh = (0..<3).map { photo("new\($0)", day: 200_000 + $0) }
        let next = BlurryScanPlan.make(photos: fresh + photos, finished: finished)
        XCTAssertEqual(next.resumeIndex, first.cutIndex)
        XCTAssertEqual(next.photos[next.resumeIndex..<(next.resumeIndex + 3)].map(\.id), ["new2", "new1", "new0"])
        XCTAssertEqual(next.eligibleTotal, 4_003)
    }

    // MARK: - Saved scan

    func testASavedScanFromBeforeWindowsDecodesAsAFullScan() throws {
        let json = #"{"scannedAt":0,"photos":[],"supportsLensSmudge":false,"skippedScreenshotCount":0,"skippedAnalysisCount":0,"skippedSmudgeCount":0}"#
        let scan = try JSONDecoder().decode(BlurryPhotosViewModel.SavedScan.self, from: Data(json.utf8))
        XCTAssertNil(scan.window)
    }

    func testAPartialScanRoundTripsItsWindowAndAFullScanWritesNone() throws {
        let partial = savedScan(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        let decoded = try JSONDecoder().decode(BlurryPhotosViewModel.SavedScan.self,
                                               from: JSONEncoder().encode(partial))
        XCTAssertEqual(decoded.window, Window(scanned: 1_000, total: 24_000))

        let full = try JSONEncoder().encode(savedScan(ids: ["a"], window: nil))
        XCTAssertFalse(String(decoding: full, as: UTF8.self).contains("window"))
    }

    // MARK: - Restoring

    private func restoredModel(ids: [String], window: Window?) async -> BlurryPhotosViewModel {
        let byID = Dictionary(uniqueKeysWithValues: ids.map { ($0, photo($0, day: 1)) })
        SavedScanStore.save(savedScan(ids: ids, window: window), name: BlurryPhotosViewModel.savedName,
                            stamp: BlurSensitivity.medium.rawValue)
        let model = BlurryPhotosViewModel(loadSavedAssets: { _ in byID }, existingAssetIDs: { Set($0) })
        await model.restoreSavedScan()
        return model
    }

    func testRestoringAPartialScanShowsTheFooterStateAndLeavesTheBadgeAlone() async {
        let model = await restoredModel(ids: ["a", "b"], window: Window(scanned: 1_000, total: 24_000))
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.analyzedPhotos.map(\.id), ["a", "b"])
        XCTAssertTrue(model.hasMore)
        XCTAssertTrue(model.canScanMore)
        XCTAssertEqual(model.scannedCount, 1_000)
        XCTAssertEqual(model.libraryTotal, 24_000)
        XCTAssertNil(ScanResults.counts[.blurry], "a partial count is a lower bound, not the library's")

        // Deleting results must not record one either.
        model.analyzedPhotos.removeAll { $0.id == "a" }
        XCTAssertNil(ScanResults.counts[.blurry])

        // Saving again keeps the window, so the next launch still offers more.
        let saved = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: BlurryPhotosViewModel.savedName,
                                              stamp: BlurSensitivity.medium.rawValue)
        XCTAssertEqual(saved?.payload.window, Window(scanned: 1_000, total: 24_000))
        XCTAssertEqual(saved?.payload.photos.map(\.id), ["b"])
    }

    func testRestoringAFullScanHasNoFooterAndRecordsItsCount() async {
        let model = await restoredModel(ids: ["a", "b"], window: nil)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertFalse(model.hasMore)
        XCTAssertFalse(model.canScanMore)
        XCTAssertEqual(ScanResults.counts[.blurry], 2)
    }

    func testAScanSavedWithAnotherSensitivityCannotBeContinued() async {
        let model = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        XCTAssertTrue(model.canScanMore)
        AppPreferences.saveBlurSensitivity(.high)
        XCTAssertTrue(model.hasMore)
        XCTAssertFalse(model.canScanMore, "its results were made with the old setting")
        model.scanMore()
        XCTAssertFalse(model.isScanTaskActive)
    }

    func testAKeptWindowCheckpointIsNotResumedWhenTheScreenOpens() async {
        let ids = ["a", "b"]
        let payload = BlurryPhotosViewModel.CheckpointPayload(
            assetIds: ["a", "b", "c"], cursor: 2,
            photos: ids.map { .init(id: $0, blurScore: 0.8, luminance: 0.4, categories: [.blurry],
                                    smudgeConfidence: nil, modified: nil) },
            supportsLensSmudge: false, skippedScreenshotCount: 0, skippedAnalysisCount: 0, skippedSmudgeCount: 0,
            selectedIds: []
        )
        SavedScanStore.saveCheckpoint(
            payload, name: BlurryPhotosViewModel.savedName, stamp: BlurSensitivity.medium.rawValue,
            phase: "window", cursor: 2, processedCount: 2, totalCount: 3, progress: 0.66,
            libraryEpoch: 0, scope: .full, runID: UUID(), startedAt: .now
        )
        let model = await restoredModel(ids: ids, window: Window(scanned: 2, total: 3))
        defer { model.cancelScan(persistCheckpoint: false) }
        XCTAssertFalse(model.isScanTaskActive, "the saved scan is shown, not scanned again")
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertTrue(model.hasMore)
        let kept = await SavedScanStore.loadCheckpoint(BlurryPhotosViewModel.CheckpointPayload.self,
                                                       name: BlurryPhotosViewModel.savedName,
                                                       stamp: BlurSensitivity.medium.rawValue)
        XCTAssertEqual(kept?.phase, "window")
        XCTAssertEqual(kept?.cursor, 2)
    }

    // MARK: - Scan More

    func testScanMoreDoesNothingUnlessAFinishedPartialScanIsOnScreen() async {
        // Nothing scanned yet.
        let idle = BlurryPhotosViewModel()
        idle.scanMore()
        XCTAssertFalse(idle.isScanTaskActive)

        // A finished scan of the whole library.
        let full = await restoredModel(ids: ["a"], window: nil)
        full.scanMore()
        XCTAssertFalse(full.isScanTaskActive)

        // A partial scan while a delete is in flight.
        let partial = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        partial.isDeleting = true
        partial.scanMore()
        XCTAssertFalse(partial.isScanTaskActive)

        // A partial scan whose state is not `.completed` (a scan is starting).
        partial.isDeleting = false
        partial.scanState = .scanning(0.5)
        partial.scanMore()
        XCTAssertFalse(partial.isScanTaskActive)
        XCTAssertEqual(partial.scanProgress, 0.5)
    }

    private func writeCheckpoint(phase: String) async {
        SavedScanStore.saveCheckpoint(
            BlurryPhotosViewModel.CheckpointPayload(
                assetIds: ["a", "b", "c"], cursor: 2,
                photos: ["a", "b"].map { .init(id: $0, blurScore: 0.8, luminance: 0.4, categories: [.blurry],
                                              smudgeConfidence: nil, modified: nil) },
                supportsLensSmudge: false, skippedScreenshotCount: 0, skippedAnalysisCount: 0,
                skippedSmudgeCount: 0, selectedIds: []
            ),
            name: BlurryPhotosViewModel.savedName, stamp: BlurSensitivity.medium.rawValue,
            phase: phase, cursor: 2, processedCount: 2, totalCount: 3, progress: 0.66,
            libraryEpoch: 0, scope: .full, runID: UUID(), startedAt: .now
        )
        await SavedScanStore.flush()
    }

    private func freshModel(ids: [String]) -> BlurryPhotosViewModel {
        let byID = Dictionary(uniqueKeysWithValues: ids.map { ($0, photo($0, day: 1)) })
        return BlurryPhotosViewModel(loadSavedAssets: { _ in byID }, existingAssetIDs: { Set($0) })
    }

    // MARK: - New Scan and Start Over

    /// New Scan in the results menu drops what the next scan must not continue
    /// from: the checkpoint, and the partial results saved beside it. Left behind,
    /// the next launch would restore them with a footer, and Scan More would scan
    /// photos that have no result again.
    func testNewScanEmptiesThePartialScanAndDropsItsCheckpoint() async {
        let model = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        await writeCheckpoint(phase: "window")
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore)
        XCTAssertEqual(model.scannedCount, 0)
        XCTAssertEqual(model.libraryTotal, 0)
        let checkpoint = await SavedScanStore.loadCheckpoint(BlurryPhotosViewModel.CheckpointPayload.self,
                                                             name: BlurryPhotosViewModel.savedName,
                                                             stamp: BlurSensitivity.medium.rawValue)
        XCTAssertNil(checkpoint, "the next scan starts from the newest photo")

        let saved = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: BlurryPhotosViewModel.savedName,
                                              stamp: BlurSensitivity.medium.rawValue)
        XCTAssertEqual(saved?.payload.photos.count, 0, "the partial results are gone from disk")
        XCTAssertNil(saved?.payload.window)

        // The next launch shows the start screen, not a partial scan with a footer.
        let next = freshModel(ids: ["a"])
        await next.restoreSavedScan()
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.analyzedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    func testNewScanLeavesAFinishedScanOfTheWholeLibraryAlone() async {
        let model = await restoredModel(ids: ["a"], window: nil)
        model.discardForNewScan()
        XCTAssertEqual(model.scanState, .idle)
        let next = freshModel(ids: ["a"])
        await next.restoreSavedScan()
        XCTAssertEqual(next.analyzedPhotos.map(\.id), ["a"], "the last finished scan is still the one to show")
        XCTAssertFalse(next.hasMore)
    }

    /// Start Over on the banner of the window that Scan More started: the view
    /// removes the checkpoint, and cancelling without a checkpoint empties the
    /// partial results saved from the windows before it.
    func testStartOverOnTheBannerOfAScanMoreEmptiesThePartialScan() async {
        let model = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        await writeCheckpoint(phase: "window")
        model.scanMore()
        XCTAssertTrue(model.isScanTaskActive)
        model.scanState = .scanning(0.3)

        SavedScanStore.removeCheckpoint(name: BlurryPhotosViewModel.savedName)
        model.cancelScan(persistCheckpoint: false)

        XCTAssertFalse(model.isScanTaskActive)
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertFalse(model.hasMore, "the window those results came from is forgotten")
        XCTAssertFalse(model.canScanMore)
        let next = freshModel(ids: ["a"])
        await next.restoreSavedScan()
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.analyzedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    /// Cancel keeps both files: the checkpoint resumes the window, and the saved
    /// scan is what the screen shows until it does.
    func testCancelOnTheBannerKeepsThePartialScan() async {
        let model = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        model.scanMore()
        XCTAssertTrue(model.isScanTaskActive)
        model.scanState = .scanning(0.3)
        model.cancelScan()
        XCTAssertEqual(model.scanState, .idle)

        let saved = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: BlurryPhotosViewModel.savedName,
                                              stamp: BlurSensitivity.medium.rawValue)
        XCTAssertEqual(saved?.payload.photos.map(\.id), ["a"])
        XCTAssertEqual(saved?.payload.window, Window(scanned: 1_000, total: 24_000))
    }

    // MARK: - Restoring after runs the system ended

    func testAnInterruptedCheckpointResumesWhenTheScreenOpens() async {
        await writeCheckpoint(phase: "analyze")
        let model = await restoredModel(ids: ["a", "b"], window: Window(scanned: 2, total: 3))
        defer { model.cancelScan(persistCheckpoint: false) }
        XCTAssertTrue(model.isScanTaskActive, "an interrupted run goes on by itself")
    }

    /// After two runs in a row that the system ended, the screen stops resuming.
    /// The saved scan is the part found before the interrupted window, and Scan
    /// More over it would skip the photos that window did, with their results
    /// only in the checkpoint. The start screen stays, and Start Analysis resumes.
    func testAPartialScanBehindAnInterruptedCheckpointStaysOnTheStartScreenWhenResumingIsOff() async {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        await writeCheckpoint(phase: "analyze")
        let model = await restoredModel(ids: ["a"], window: Window(scanned: 1_000, total: 24_000))
        XCTAssertFalse(model.isScanTaskActive)
        XCTAssertEqual(model.scanState, .idle)
        XCTAssertTrue(model.analyzedPhotos.isEmpty)
        XCTAssertFalse(model.hasMore)
        let kept = await SavedScanStore.loadCheckpoint(BlurryPhotosViewModel.CheckpointPayload.self,
                                                       name: BlurryPhotosViewModel.savedName,
                                                       stamp: BlurSensitivity.medium.rawValue)
        XCTAssertEqual(kept?.phase, "analyze", "Start Analysis resumes it")
    }

    func testAFinishedScanStillShowsBehindAnInterruptedCheckpointWhenResumingIsOff() async {
        UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: Self.interruptionKey)
        await writeCheckpoint(phase: "analyze")
        let model = await restoredModel(ids: ["a"], window: nil)
        XCTAssertFalse(model.isScanTaskActive)
        XCTAssertEqual(model.scanState, .completed)
        XCTAssertEqual(model.analyzedPhotos.map(\.id), ["a"])
        XCTAssertFalse(model.hasMore)
    }
}
