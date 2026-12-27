import SwiftUI

enum BlurryTab: String, CaseIterable, Sendable, Codable {
    case blurry = "Blurry"
    case tooDark = "Too Dark"
    case overexposed = "Overexposed"
    case lensSmudge = "Lens Smudge"
}

struct AnalyzedPhoto: Identifiable, Sendable {
    let id: String
    let asset: AssetSummary
    let blurScore: Float
    let luminance: Float
    let categories: Set<BlurryTab>
    var smudgeConfidence: Float? = nil
}

/// The photos one Blurry run analyzes, and the order it takes them in.
///
/// Photos an earlier run finished come first, so the checkpoint rule "every id
/// before the cursor is done" holds for this run's own list, whatever order the
/// earlier run used (an older build saved its list sorted by id, and a window
/// stops with finished photos still ahead of it). The rest follow newest first,
/// so each window covers the newest photos not scanned yet.
struct BlurryScanPlan: Sendable {
    /// The library's photos in run order.
    let photos: [AssetSummary]
    /// Photos at the front of `photos` that earlier runs finished. This run
    /// starts after them.
    let resumeIndex: Int
    /// This run stops before this index. It is `photos.count` for a full scan.
    let cutIndex: Int
    /// Photos in the library that pass `shouldAnalyze`.
    let eligibleTotal: Int
    /// Eligible photos that are finished once this run ends.
    let eligibleScanned: Int
    /// True when the run ends at a window and more photos are left to scan.
    let isPartial: Bool

    var ids: [String] { photos.map(\.id) }

    /// `finished` holds the ids earlier runs finished. Ids no longer in the
    /// library do no harm.
    static func make(photos library: [AssetSummary], finished: Set<String>) -> BlurryScanPlan {
        var done: [AssetSummary] = []
        var pending: [AssetSummary] = []
        for photo in BlurryPhotosViewModel.newestFirst(library) {
            if finished.contains(photo.id) {
                done.append(photo)
            } else {
                pending.append(photo)
            }
        }
        let eligibleDone = done.filter { BlurryPhotosViewModel.shouldAnalyze($0) }.count
        let ineligiblePending = pending.filter { !BlurryPhotosViewModel.shouldAnalyze($0) }
        let eligiblePending = pending.count - ineligiblePending.count
        // Only photos the scan analyzes count toward the window. Screenshots
        // and portraits are skipped in an instant.
        //
        // The budget counts photos not finished when this run starts. A run that
        // resumes a window the system ended therefore analyzes up to `windowSize`
        // more photos on top of the ones that window had done, fewer than two
        // windows in all. A window is a soft bound: counting from where the
        // interrupted window began would need its start in every checkpoint, and
        // a resumed run sorts those photos in among the older finished ones. The
        // results show as they are found, Pause and Cancel keep them, and
        // `ScanInterruptionGuard` bounds how often it can happen.
        let budget = ScanWindow.budget(remaining: eligiblePending)
        let ordered = done + pending
        let cut = ScanWindow.cutIndex(
            in: ordered.map(\.id),
            skipping: finished.union(ineligiblePending.map(\.id)),
            budget: budget
        )
        return BlurryScanPlan(
            photos: ordered,
            resumeIndex: done.count,
            cutIndex: cut,
            eligibleTotal: eligibleDone + eligiblePending,
            eligibleScanned: eligibleDone + (budget ?? eligiblePending),
            isPartial: budget != nil
        )
    }
}

@Observable
@MainActor
final class BlurryPhotosViewModel {
    var analyzedPhotos: [AnalyzedPhoto] = [] {
        didSet {
            filterCache = nil
            if scanState == .completed {
                // A partial scan's count is a lower bound, so it is not the
                // tool's badge. The scan that finishes the library records it.
                if !hasMore { ScanResults.record(.blurry, count: analyzedPhotos.count) }
                saveScan()
            }
        }
    }
    /// When the results on screen were scanned, if they came from a saved scan.
    private(set) var savedScanDate: Date?
    /// When the results were scanned. A re-save after a delete keeps it.
    private var scannedAt = Date.now
    /// The sensitivity the results were scanned with: their saved stamp.
    private var scanStamp = ""
    static let savedName = "blurry"
    /// Full checkpoint snapshots are written once per 100 processed items.
    private static let checkpointBatchSize = 100
    /// Shortest time between two periodic checkpoint writes.
    private static let checkpointMinInterval: Duration = .seconds(5)
    /// Keep the progress bar responsive without writing a large snapshot for
    /// every UI tick.
    private static let progressUpdateInterval = 10
    var scanState: ScanState = .idle
    var activeTab: BlurryTab = .blurry
    /// Order inside a tab. The scan reads newest first, so Newest is the default.
    var sortOrder: MediaSortOrder = .newest {
        didSet { filterCache = nil }
    }
    static let sortOptions: [MediaSortOrder] = [.newest, .oldest, .largest]
    var errorMessage: String?
    var isDeleting = false
    /// DUP-04/DUP-09 parity: how many items the last delete actually removed,
    /// so the view can gate the success haptic on a non-zero result (C12).
    private(set) var deletedCount = 0
    /// Number of screenshots excluded from analysis on the most recent scan
    /// (they're covered by the dedicated Screenshots tool) — surfaced in the
    /// results footer (D-04).
    private(set) var skippedScreenshotCount = 0
    private(set) var skippedAnalysisCount = 0
    private(set) var skippedSmudgeCount = 0
    private(set) var supportsLensSmudge = false

    /// True when the finished scan covers part of the library: the run stopped
    /// at a window (`ScanWindow`) with more photos left. The results can be
    /// acted on like any finished scan, and `scanMore()` scans the next window.
    private(set) var hasMore = false
    /// Photos the scan has analyzed so far, of `libraryTotal`. Both count only
    /// photos that pass `shouldAnalyze`, and describe the library as the last
    /// window saw it.
    private(set) var scannedCount = 0
    private(set) var libraryTotal = 0
    /// Whether the completed window still has its cursor and versions in memory.
    @ObservationIgnored private var hasWindowInMemory = false
    /// Checkpoint phase of a scan that stopped at a window. Opening the screen
    /// restores such a scan; any other checkpoint is an interrupted run, which
    /// resumes by itself.
    private static let windowPhase = "window"

    /// C1/C2: owns the cancellable scan task + generation token.
    private let scanRunner = ScanRunner(name: "blurry")
    private var suppressCheckpointSaves = false

    var sensitivity: BlurSensitivity {
        AppPreferences.blurSensitivity()
    }

    private let photoService = PhotoLibraryService.shared
    private let visionService = VisionAnalysisService()

    private let loadSavedAssets: @MainActor ([String]) async -> [String: AssetSummary]
    private let existingAssetIDs: @MainActor ([String]) async -> Set<String>

    init(
        loadSavedAssets: @escaping @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:),
        existingAssetIDs: (@MainActor ([String]) async -> Set<String>)? = nil
    ) {
        self.loadSavedAssets = loadSavedAssets
        self.existingAssetIDs = existingAssetIDs ?? { await PhotoLibraryService.shared.existingIds($0) }
    }


    /// One selection per photo, shared by all tabs. A photo that is both
    /// blurry and too dark shows the same check on both tabs, and the action
    /// bar, the confirm and the delete all count the same set. Switching tabs
    /// keeps every pick (C11).
    var selectedIds: Set<String> = [] {
        didSet { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
    }

    var totalSelectedCount: Int { selectedIds.count }

    /// Selected photos not shown on the active tab.
    var selectedOnOtherTabs: Int {
        selectedIds.subtracting(filteredPhotos.map(\.id)).count
    }

    /// Eligibility for quality analysis: screenshots are excluded because they
    /// are covered by the dedicated Screenshots tool. Portrait-mode photos
    /// are excluded because their intentional depth blur is not a quality issue.
    /// Live Photos remain eligible because their still frame can be blurry or
    /// overexposed and no other tool covers them (D-04).
    nonisolated static func shouldAnalyze(_ asset: AssetSummary) -> Bool {
        !asset.isScreenshot && !asset.isPortraitMode
    }

    /// Newest photo first, ties by id so two runs agree on the order. A photo
    /// without a date goes last.
    nonisolated static func newestFirst(_ photos: [AssetSummary]) -> [AssetSummary] {
        photos.sorted { lhs, rhs in
            let left = lhs.creationDate ?? .distantPast
            let right = rhs.creationDate ?? .distantPast
            return left != right ? left > right : lhs.id < rhs.id
        }
    }

    /// Starts the scan unless one is already in flight. The scan runs in a
    /// tracked task so `cancelScan()` can stop it (D-01).
    func startScan() {
        beginScan(continuing: false)
    }

    private func beginScan(continuing: Bool) {
        suppressCheckpointSaves = false
        scanRunner.start { [weak self] token in
            guard let self else { return }
            await self.scan(token: token, continuing: continuing)
        }
    }

    /// The finished scan can go on: it stopped at a window, and its results
    /// were made with today's sensitivity.
    var canScanMore: Bool {
        hasMore && scanStamp == sensitivity.rawValue
    }

    /// Scans the next window and adds what it finds to the results on screen.
    /// Safe to call again and again: it does nothing while a scan runs, while a
    /// delete is in flight, or when the results are not a partial scan.
    func scanMore() {
        guard canScanMore, scanState == .completed, !isDeleting, !isScanTaskActive else { return }
        beginScan(continuing: true)
    }

    /// Whether the footer may start Scan More by itself when it appears. After
    /// runs the system ended, only the button starts one (`ScanInterruptionGuard`).
    var allowsAutomaticScanMore: Bool { scanRunner.mayAutoResume }

    /// Leaves the results for the start screen. The next scan starts from the
    /// newest photo, not from the checkpoint a partial scan keeps. A partial
    /// saved scan goes with the checkpoint: left behind, the next launch would
    /// restore it with a footer, and Scan More would scan photos that have no
    /// result again. A saved scan of the whole library stays.
    func discardForNewScan() {
        cancelScan(persistCheckpoint: false)
        SavedScanStore.removeCheckpoint(name: Self.savedName)
        discardSavedPartialScan()
        forgetWindow()
        scanState = .idle
    }

    /// Forgets which window the results on screen came from.
    private func forgetWindow() {
        hasMore = false
        scannedCount = 0
        libraryTotal = 0
        hasWindowInMemory = false
    }

    /// A scan task exists, even if it has not reached `.scanning` yet.
    var isScanTaskActive: Bool { scanRunner.isRunning }

    /// Progress of the run in flight, for the banner above live results.
    var scanProgress: Float {
        if case .scanning(let progress) = scanState { return progress }
        return 0
    }

    /// Pause and resume, for the scan screen's button.
    var isScanPaused: Bool { scanRunner.isPaused }

    func toggleScanPause() {
        scanRunner.togglePause()
    }

    /// Cancels an in-flight scan and returns the tool to `.idle`. No-op when
    /// nothing is scanning.
    func cancelScan(persistCheckpoint: Bool = true) {
        guard let token = scanRunner.currentToken else { return }
        suppressCheckpointSaves = !persistCheckpoint
        if persistCheckpoint { saveCheckpoint(token: token) }
        let cancelled = scanRunner.cancel()
        if cancelled, !persistCheckpoint {
            // Start Over on the scan banner. Its caller removes the checkpoint a
            // partial scan continues from, so the partial results saved beside
            // it must go too, and the window they came from is forgotten.
            discardSavedPartialScan()
            forgetWindow()
        }
        if cancelled, case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    /// Memoized filter + per-tab counts (C13 parity with
    /// `ScreenshotCleanerViewModel.sortedScreenshots`): the results view reads
    /// `filteredPhotos` in the toolbar, grid, alert, and preview sheet, so the
    /// computed filters re-ran ~9 full-array passes per render — including on
    /// every selection toggle, which changes no photo. Keyed by tab; the
    /// `analyzedPhotos` didSet invalidates on every mutation (scan appends,
    /// deletes). During a scan each progress tick still rebuilds once, same as
    /// before; after the scan, renders are free.
    private var filterCache: (tab: BlurryTab, order: MediaSortOrder, filtered: [AnalyzedPhoto], counts: [BlurryTab: Int])?

    /// What the results grid shows while the scan runs: a snapshot of
    /// `analyzedPhotos`, refreshed at most once a second. Binding the grid to
    /// `analyzedPhotos` itself would re-filter and re-sort the whole list for
    /// every hit.
    private(set) var livePhotos: [AnalyzedPhoto] = []
    @ObservationIgnored private var livePublishThrottle = CheckpointThrottle(minInterval: .seconds(1))
    @ObservationIgnored private var liveVersion = 0
    @ObservationIgnored private var liveCache: (version: Int, tab: BlurryTab, order: MediaSortOrder, filtered: [AnalyzedPhoto], counts: [BlurryTab: Int])?

    /// True while a scan runs, so the view can show results beside its status.
    var isScanning: Bool {
        if case .scanning = scanState { return true }
        return false
    }

    /// Publishes the results found so far. Throttled unless `force`.
    private func publishLiveResults(force: Bool = false) {
        guard force || livePublishThrottle.shouldWrite() else { return }
        if force { livePublishThrottle.reset() }
        liveVersion += 1
        livePhotos = analyzedPhotos
    }

    private func clearLiveResults() {
        livePublishThrottle.reset()
        liveVersion += 1
        liveCache = nil
        if !livePhotos.isEmpty { livePhotos = [] }
    }

    /// The scan-time counterpart of the cached path below. Reads `livePhotos`
    /// only, so a hit appended between two publishes does not re-render.
    private func liveFilteredAndCounts() -> (filtered: [AnalyzedPhoto], counts: [BlurryTab: Int]) {
        if let cache = liveCache, cache.version == liveVersion,
           cache.tab == activeTab, cache.order == sortOrder {
            return (cache.filtered, cache.counts)
        }
        var counts: [BlurryTab: Int] = [:]
        var filtered: [AnalyzedPhoto] = []
        for photo in livePhotos {
            for category in photo.categories { counts[category, default: 0] += 1 }
            if photo.categories.contains(activeTab) { filtered.append(photo) }
        }
        filtered = sortOrder.sorted(filtered, asset: \.asset)
        liveCache = (liveVersion, activeTab, sortOrder, filtered, counts)
        return (filtered, counts)
    }

    private func filteredAndCounts() -> (filtered: [AnalyzedPhoto], counts: [BlurryTab: Int]) {
        if isScanning { return liveFilteredAndCounts() }
        if let cache = filterCache, cache.tab == activeTab, cache.order == sortOrder {
            return (cache.filtered, cache.counts)
        }
        var counts: [BlurryTab: Int] = [:]
        var filtered: [AnalyzedPhoto] = []
        for photo in analyzedPhotos {
            for category in photo.categories {
                counts[category, default: 0] += 1
            }
            if photo.categories.contains(activeTab) {
                filtered.append(photo)
            }
        }
        // Counts are tab membership, which the sort does not change.
        filtered = sortOrder.sorted(filtered, asset: \.asset)
        filterCache = (activeTab, sortOrder, filtered, counts)
        return (filtered, counts)
    }

    var filteredPhotos: [AnalyzedPhoto] {
        filteredAndCounts().filtered
    }

    var blurryCount: Int { filteredAndCounts().counts[.blurry] ?? 0 }
    var darkCount: Int { filteredAndCounts().counts[.tooDark] ?? 0 }
    var overexposedCount: Int { filteredAndCounts().counts[.overexposed] ?? 0 }
    var smudgeCount: Int { filteredAndCounts().counts[.lensSmudge] ?? 0 }

    var selectedSize: Int64 {
        analyzedPhotos.totalFileSize(selectedIds: selectedIds, idOf: \.id, sizeOf: { $0.asset.fileSize })
    }

    /// Scans the library newest photo first. `continuing` is the next window of
    /// a partial scan (`scanMore()`): the results, the picks and the counts on
    /// screen stay, and only photos no earlier window finished are analyzed.
    func scan(token: Int, continuing: Bool = false) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        PartialScanDiscard.register(.blurry) { [weak self] in self?.discardSavedPartialScan() }
        // Captured before any await: a library change during the scan bumps the
        // epoch, and this run's result must then be dropped rather than
        // published as a pre-change count.
        let scanStart = ScanResults.captureStart(for: .blurry)
        let scanEpoch = scanStart.epoch
        // The next window of a scan on screen already knows what the windows so
        // far finished (`hasWindowInMemory`), so it does not read the
        // checkpoint: on a large library that is megabytes. A scan restored from
        // disk has no ids in memory, so its first Scan More reads the file.
        // Decided before any await, and with the rule `isContinuation` applies
        // below, so a run that is not a continuation still reads it.
        let continuesInMemory = continuing && canScanMore && scanState == .completed && hasWindowInMemory
        var savedCheckpoint: SavedScanStore.ScanCheckpoint<CheckpointPayload>?
        if !continuesInMemory {
            savedCheckpoint = await SavedScanStore.loadCheckpoint(
                CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
            )
        }
        // Cancelled while the checkpoint was read: `cancelScan()` has already
        // settled the UI, and this run must not move it to `.scanning` again.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        // Checked after the read, which gives up the main actor: the results on
        // screen must still be the partial scan this window continues.
        let isContinuation = continuing && canScanMore && scanState == .completed
        scanState = .scanning(0)
        if isContinuation {
            // The first scanning frame already lists the results, so the
            // screen does not empty and refill.
            publishLiveResults(force: true)
        } else {
            analyzedPhotos = []
            clearLiveResults()
            // D-02: stale selections from a previous scan must not persist across
            // rescans (all tabs — mirrors SmartCategoriesViewModel.scan()).
            selectedIds.removeAll()
            skippedScreenshotCount = 0
            skippedAnalysisCount = 0
            skippedSmudgeCount = 0
            hasMore = false
            scannedCount = 0
            libraryTotal = 0
            hasWindowInMemory = false
            // The results are gone, so a Cancel before this run has its own
            // list must not save the last run's cursor beside an empty list.
            checkpointRunID = nil
        }
        supportsLensSmudge = await visionService.supportsLensSmudge()
        deletedCount = 0
        pendingPrune = false

        // Date order is applied by the plan below, which also needs the
        // finished ids, so the fetch itself is not sorted.
        let library = await photoService.fetchAllPhotos(sortByCreationDate: false)
        // One batched PhotoKit resolve for the whole scan — the per-image
        // loaders below would otherwise do one identifier lookup per photo
        // (plus a second for every iCloud fallback). Off the main actor: it
        // reads the whole library.
        let phById = await Task.detached(priority: .userInitiated) { [photoService] in
            UncheckedSendableBox(photoService.phAssetsById(library.map(\.id)))
        }.value.value

        // Start Over may cancel while PhotoKit is fetching. Do not create a
        // new run after cancellation, because its timestamp would be newer
        // than the checkpoint tombstone and could recreate the cleared file.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let scope = SavedScanStore.currentScanScope()
        let resume = savedCheckpoint.flatMap { checkpoint in
            checkpoint.scope == scope
                && ScanResume.isUsable(cursor: checkpoint.payload.cursor, listCount: checkpoint.payload.assetIds.count)
                ? checkpoint.payload : nil
        }
        let summaries = isContinuation || resume != nil
            ? Dictionary(library.lazy.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            : [:]
        let finished: Set<String>
        if continuesInMemory, checkpointScope == scope, scope != nil {
            finished = ScanResume.reusableIds(
                in: checkpointAssetIds, cursor: checkpointCursor, modificationDates: checkpointModificationDates,
                current: summaries, legacyResultDates: { [:] }
            )
        } else if let resume {
            finished = ScanResume.reusableIds(
                in: resume.assetIds, cursor: resume.cursor, modificationDates: resume.modificationDates,
                current: summaries
            ) {
                Dictionary(resume.photos.lazy.map { ($0.id, $0.modified) }, uniquingKeysWith: { first, _ in first })
            }
        } else {
            finished = []
        }
        if isContinuation {
            // The same old result (and pick) must not survive while its edited
            // asset is analyzed again, or be appended alongside the new result.
            let reusableResults = analyzedPhotos.filter { result in
                guard finished.contains(result.id), let asset = summaries[result.id] else { return false }
                return Self.shouldAnalyze(asset)
                    && SavedScanStore.sameModification(result.asset.modificationDate, asset.modificationDate)
            }
            if reusableResults.count != analyzedPhotos.count {
                analyzedPhotos = reusableResults
                selectedIds.formIntersection(reusableResults.map(\.id))
            }
        }
        let plan = BlurryScanPlan.make(photos: library, finished: finished)
        let ordered = plan.photos
        let total = ordered.count
        let cut = plan.cutIndex
        // Finished photos lead the list, so every id before the cursor is done
        // in this run's own order, which is the order the checkpoint saves.
        checkpointAssetIds = plan.ids
        checkpointModificationDates = ordered.map(\.modificationDate)
        checkpointCursor = plan.resumeIndex
        // A window's progress runs from where it starts to where it stops.
        let progressBase = plan.isPartial ? plan.resumeIndex : 0
        let progressSpan = max(cut - progressBase, 1)
        lastCheckpointAt = nil
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = scope
        if let resume, !isContinuation {
            analyzedPhotos = resume.photos.compactMap { photo in
                guard finished.contains(photo.id), let asset = summaries[photo.id],
                      Self.shouldAnalyze(asset),
                      SavedScanStore.sameModification(photo.modified, asset.modificationDate) else { return nil }
                return AnalyzedPhoto(id: photo.id, asset: asset, blurScore: photo.blurScore,
                                     luminance: photo.luminance, categories: photo.categories,
                                     smudgeConfidence: photo.smudgeConfidence)
            }
            selectedIds = Set(resume.selectedIds).intersection(analyzedPhotos.map(\.id))
            supportsLensSmudge = resume.supportsLensSmudge
            skippedScreenshotCount = resume.skippedScreenshotCount
            skippedAnalysisCount = resume.skippedAnalysisCount
            skippedSmudgeCount = resume.skippedSmudgeCount
        }
        publishLiveResults(force: true)
        saveCheckpoint(token: token, progress: Float(checkpointCursor) / Float(max(total, 1)))

        // Photos before `resumeIndex` are finished (the plan puts them first),
        // and a window stops at `cut`.
        for (index, photo) in ordered.prefix(cut).enumerated() where index >= checkpointCursor {
            // A cancelled scan leaves the state alone: `cancelScan()` already
            // moved the UI to `.idle`, and writing it here would stomp a scan
            // the user restarted while this one was unwinding (C1/C2).
            if Task.isCancelled { return }
            // Yield periodically to reduce memory pressure and allow UI updates
            if index % 20 == 0 {
                await Task.yield()
            }

            // D-04: screenshots are handled by the dedicated Screenshots tool;
            // Portrait-mode depth blur is intentional; Live Photos stay
            // eligible (see `shouldAnalyze`).
            guard Self.shouldAnalyze(photo) else {
                if photo.isScreenshot { skippedScreenshotCount += 1 }
                checkpointCursor = index + 1
                if (index + 1) % Self.progressUpdateInterval == 0 {
                    updateProgress(token: token, processedCount: index + 1 - progressBase, total: progressSpan)
                }
                saveCheckpointIfDue(token: token, processedCount: index + 1, total: total)
                continue
            }

            // Waits while the user has paused the scan, and slows or waits as the
            // device's heat, battery and memory require.
            await scanRunner.pace()
            if Task.isCancelled { return }

            guard let phAsset = phById[photo.id],
                  let uiImage = await photoService.loadAnalysisImage(for: phAsset, targetSize: CGSize(width: 512, height: 512)),
                  let cgImage = uiImage.cgImage else {
                if scanRunner.isCurrent(token) { skippedAnalysisCount += 1 }
                checkpointCursor = index + 1
                if (index + 1) % Self.progressUpdateInterval == 0 {
                    updateProgress(token: token, processedCount: index + 1 - progressBase, total: progressSpan)
                }
                saveCheckpointIfDue(token: token, processedCount: index + 1, total: total)
                continue
            }

            let blurResult = await visionService.analyzeBlurriness(image: cgImage, assetId: photo.id, sensitivity: sensitivity)
            let exposureResult = await visionService.analyzeExposure(image: cgImage)

            var smudgeResult: LensSmudgeResult?
            if supportsLensSmudge {
                smudgeResult = await visionService.analyzeLensSmudge(image: cgImage)
                guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
                if smudgeResult == nil { supportsLensSmudge = await visionService.supportsLensSmudge() }
            }
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            if supportsLensSmudge && smudgeResult == nil { skippedSmudgeCount += 1 }

            var categories = Set<BlurryTab>()
            if blurResult.isBlurry {
                categories.insert(.blurry)
            }
            if exposureResult.isTooDark {
                categories.insert(.tooDark)
            }
            if exposureResult.isOverexposed {
                categories.insert(.overexposed)
            }

            if smudgeResult?.isSmudged == true { categories.insert(.lensSmudge) }
            if !categories.isEmpty {
                analyzedPhotos.append(AnalyzedPhoto(
                    id: photo.id,
                    asset: photo,
                    blurScore: blurResult.blurScore,
                    luminance: exposureResult.meanLuminance,
                    categories: categories,
                    smudgeConfidence: smudgeResult?.confidence
                ))
                publishLiveResults()
            }

            checkpointCursor = index + 1

            if (index + 1) % Self.progressUpdateInterval == 0 {
                updateProgress(token: token, processedCount: index + 1 - progressBase, total: progressSpan)
            }
            saveCheckpointIfDue(token: token, processedCount: index + 1, total: total)
        }

        // A cancelled or superseded run must never publish progress/results.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }

        // The library changed while this scan ran, which on an iCloud library
        // is nearly always. Each result describes one photo, so keep the ones
        // whose photo still exists and was not edited, instead of throwing
        // the whole scan away.
        if scanEpoch != ScanResults.epoch {
            await reconcileAfterLibraryChange()
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        }
        if !supportsLensSmudge && activeTab == .lensSmudge { activeTab = .blurry }
        if !analyzedPhotos.contains(where: { $0.categories.contains(activeTab) }),
           let firstNonEmpty = BlurryTab.allCases.first(where: { tab in
               (tab != .lensSmudge || supportsLensSmudge)
               && analyzedPhotos.contains(where: { $0.categories.contains(tab) })
           }) {
            activeTab = firstNonEmpty
        }
        // Set before the state moves to `.completed`: the results' didSet and
        // the saved scan read them.
        let isPartial = plan.isPartial
        hasMore = isPartial
        scannedCount = plan.eligibleScanned
        libraryTotal = plan.eligibleTotal
        hasWindowInMemory = isPartial
        scanState = .scanning(1.0)
        scanState = .completed
        clearLiveResults()
        scannedAt = .now
        scanStamp = sensitivity.rawValue
        savedScanDate = nil
        saveScan()
        if isPartial {
            // Kept, with the cursor at the end of the window: the next window
            // (or the next launch) continues from it.
            saveCheckpoint(token: token, progress: Float(cut) / Float(max(total, 1)))
        } else if checkpointScope == .limited {
            saveCheckpoint(token: token, progress: 1)
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        // A library change that landed mid-scan: prune now that publishing
        // can't be overwritten by a later tick.
        if pendingPrune {
            pendingPrune = false
            await pruneDeleted()
        }
        // A partial scan's count is a lower bound, not the library's count.
        if !isPartial {
            ScanResults.record(count: analyzedPhotos.count, from: scanStart)
        }
    }

    /// Periodic checkpoints are written at most every `checkpointMinInterval`.
    /// A full snapshot of a large scan is megabytes, so writing one every 100
    /// photos made the checkpoint cost grow faster than the scan.
    private func saveCheckpointIfDue(token: Int, processedCount: Int, total: Int) {
        guard processedCount % Self.checkpointBatchSize == 0 else { return }
        let now = ContinuousClock.now
        if let last = lastCheckpointAt, now - last < Self.checkpointMinInterval { return }
        lastCheckpointAt = now
        saveCheckpoint(token: token, progress: Float(processedCount) / Float(max(total, 1)))
    }

    private func updateProgress(token: Int, processedCount: Int, total: Int) {
        let progress = Float(processedCount) / Float(max(total, 1))
        // C2: dropped when the scan is no longer current.
        scanRunner.update(token, progress: progress) { self.scanState = .scanning(progress) }
    }

    // MARK: - Saved scan

    /// One saved result. The summary is read again from the library on restore.
    struct SavedPhoto: Codable, Sendable {
        let id: String
        let blurScore: Float
        let luminance: Float
        let categories: Set<BlurryTab>
        let smudgeConfidence: Float?
        /// A photo edited since the scan is not restored: its scores may be wrong.
        let modified: Date?
    }

    struct SavedScan: Codable, Sendable {
        let scannedAt: Date
        let photos: [SavedPhoto]
        let supportsLensSmudge: Bool
        let skippedScreenshotCount: Int
        let skippedAnalysisCount: Int
        let skippedSmudgeCount: Int
        /// Set when the scan stopped at a window with photos left to scan. A
        /// file saved before windows existed has no such key and decodes as nil,
        /// which is a scan of the whole library.
        var window: Window? = nil

        struct Window: Codable, Sendable, Equatable {
            let scanned: Int
            let total: Int
        }
    }

    struct CheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let cursor: Int
        let photos: [SavedPhoto]
        let supportsLensSmudge: Bool
        let skippedScreenshotCount: Int
        let skippedAnalysisCount: Int
        let skippedSmudgeCount: Int
        let selectedIds: [String]
        var modificationDates: [Date?]? = nil
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    private var checkpointAssetIds: [String] = []
    private var checkpointModificationDates: [Date?]?
    private var checkpointCursor = 0
    private var lastCheckpointAt: ContinuousClock.Instant?

    private func checkpointPayload() -> CheckpointPayload {
        CheckpointPayload(
            assetIds: checkpointAssetIds,
            cursor: checkpointCursor,
            photos: analyzedPhotos.map {
                SavedPhoto(id: $0.id, blurScore: $0.blurScore, luminance: $0.luminance,
                           categories: $0.categories, smudgeConfidence: $0.smudgeConfidence,
                           modified: $0.asset.modificationDate)
            },
            supportsLensSmudge: supportsLensSmudge,
            skippedScreenshotCount: skippedScreenshotCount,
            skippedAnalysisCount: skippedAnalysisCount,
            skippedSmudgeCount: skippedSmudgeCount,
            selectedIds: selectedIds.sorted(),
            modificationDates: checkpointModificationDates
        )
    }

    private func saveCheckpoint(token: Int, progress: Float? = nil) {
        guard !suppressCheckpointSaves, !Task.isCancelled, scanRunner.isCurrent(token), SavedScanStore.canPersistScan(),
              let runID = checkpointRunID,
              let startedAt = checkpointStartedAt,
              let scope = checkpointScope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(), name: Self.savedName, stamp: sensitivity.rawValue,
            phase: hasMore && !isScanning ? Self.windowPhase : "analyze", cursor: checkpointCursor,
            processedCount: checkpointCursor, totalCount: checkpointAssetIds.count,
            progress: progress ?? Float(checkpointCursor) / Float(max(checkpointAssetIds.count, 1)),
            libraryEpoch: ScanResults.epoch, scope: scope, runID: runID, startedAt: startedAt
        )
    }

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        let photos = analyzedPhotos.map {
            SavedPhoto(id: $0.id, blurScore: $0.blurScore, luminance: $0.luminance,
                       categories: $0.categories, smudgeConfidence: $0.smudgeConfidence,
                       modified: $0.asset.modificationDate)
        }
        let window = hasMore ? SavedScan.Window(scanned: scannedCount, total: libraryTotal) : nil
        let scan = SavedScan(scannedAt: scannedAt, photos: photos, supportsLensSmudge: supportsLensSmudge,
                             skippedScreenshotCount: skippedScreenshotCount,
                             skippedAnalysisCount: skippedAnalysisCount, skippedSmudgeCount: skippedSmudgeCount,
                             window: window)
        // The sensitivity of the scan on screen, not today's setting.
        SavedScanStore.save(scan, name: Self.savedName, stamp: scanStamp)
        savedScanIsPartial = hasMore
    }

    /// True when the saved scan on disk is a partial one.
    @ObservationIgnored private var savedScanIsPartial = false

    /// Empties the saved scan when it is a partial one. Start Over on the
    /// Cleanup home runs it for a scan still in flight (`PartialScanDiscard`):
    /// the checkpoint is removed there, and the partial results left in the
    /// saved scan would come back as a scan to go on with.
    func discardSavedPartialScan() {
        guard savedScanIsPartial else { return }
        savedScanIsPartial = false
        guard SavedScanStore.canTrustLibrary() else { return }
        SavedScanStore.save(
            SavedScan(scannedAt: scannedAt, photos: [], supportsLensSmudge: supportsLensSmudge,
                      skippedScreenshotCount: 0, skippedAnalysisCount: 0, skippedSmudgeCount: 0),
            name: Self.savedName, stamp: scanStamp
        )
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do picks that are no longer listed.
    func restoreSavedScan() async {
        guard scanState == .idle, analyzedPhotos.isEmpty else { return }
        // A checkpoint of a run that stopped at a window is not an interrupted
        // scan: its results are the saved scan below, and Scan More continues
        // it.
        // Only the phase decides, so the checkpoint's payload (every result of
        // the scan) is not read here. `scan` reads it when a run resumes. A
        // checkpoint whose payload turns out unreadable then starts a scan from
        // the newest photo, which replaces the checkpoint on its first write and
        // leaves the saved scan alone until it finishes.
        var interrupted = false
        if let checkpoint = await SavedScanStore.loadCheckpointHeader(
            name: Self.savedName, stamp: sensitivity.rawValue
        ), checkpoint.phase != Self.windowPhase {
            guard scanState == .idle, analyzedPhotos.isEmpty else { return }
            if scanRunner.mayAutoResume {
                startScan()
                return
            }
            interrupted = true
        }
        guard scanState == .idle, analyzedPhotos.isEmpty, SavedScanStore.canTrustLibrary() else { return }
        let stamp = sensitivity.rawValue
        guard let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName, stamp: stamp) else { return }
        // The system ended runs of this scan, so it no longer resumes by itself.
        // Its saved scan is only the part found before the last window, and the
        // checkpoint holds what the window found since. Showing the saved scan
        // with a footer would let Scan More skip those photos with their results
        // lost, so the start screen stays, and Start Analysis resumes the
        // checkpoint. A finished scan of the whole library still shows.
        if interrupted, saved.payload.window != nil { return }
        let epoch = ScanResults.epoch
        let summaries = await loadSavedAssets(saved.payload.photos.map(\.id))
        let picks = await SavedScanStore.selection(name: Self.savedName)
        // The user left, or started a scan meanwhile: that wins.
        guard !Task.isCancelled, scanState == .idle, analyzedPhotos.isEmpty else { return }
        let restored = saved.payload.photos.compactMap { photo -> AnalyzedPhoto? in
            guard let asset = summaries[photo.id],
                  Self.shouldAnalyze(asset),
                  SavedScanStore.sameModification(photo.modified, asset.modificationDate) else { return nil }
            return AnalyzedPhoto(id: photo.id, asset: asset, blurScore: photo.blurScore, luminance: photo.luminance,
                                 categories: photo.categories, smudgeConfidence: photo.smudgeConfidence)
        }
        guard !restored.isEmpty else { return }
        supportsLensSmudge = saved.payload.supportsLensSmudge
        skippedScreenshotCount = saved.payload.skippedScreenshotCount
        skippedAnalysisCount = saved.payload.skippedAnalysisCount
        skippedSmudgeCount = saved.payload.skippedSmudgeCount
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        scanStamp = stamp
        // Before the results land: their didSet saves the scan again, and
        // records a badge count only for a scan of the whole library.
        if let window = saved.payload.window {
            hasMore = true
            scannedCount = window.scanned
            libraryTotal = window.total
        } else {
            hasMore = false
            scannedCount = 0
            libraryTotal = 0
        }
        scanState = .completed
        analyzedPhotos = restored
        selectedIds = picks.intersection(restored.map(\.id))
        if !restored.contains(where: { $0.categories.contains(activeTab) }),
           let first = BlurryTab.allCases.first(where: { tab in restored.contains { $0.categories.contains(tab) } }) {
            activeTab = first
        }
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    /// Keeps the results whose photo still exists and has the modification
    /// date it was analyzed with. Selections follow the results.
    private func reconcileAfterLibraryChange() async {
        let ids = analyzedPhotos.map(\.id)
        guard !ids.isEmpty else { return }
        let current = await loadSavedAssets(ids)
        guard !Task.isCancelled else { return }
        let kept = analyzedPhotos.filter { photo in
            guard let asset = current[photo.id] else { return false }
            return SavedScanStore.sameModification(photo.asset.modificationDate, asset.modificationDate)
        }
        guard kept.count != analyzedPhotos.count else { return }
        analyzedPhotos = kept
        selectedIds.formIntersection(kept.map(\.id))
    }

    /// Drops results deleted elsewhere (Swipe Review, the Photos app).
    /// A library change that lands mid-scan can't prune yet (results are
    /// still landing), so it's remembered and applied when the scan
    /// completes instead of being lost.
    private var pendingPrune = false

    func pruneDeleted() async {
        if case .scanning = scanState {
            pendingPrune = true
            return
        }
        guard scanState == .completed, !analyzedPhotos.isEmpty, !isDeleting else { return }
        // Snapshot before the await: a new scan can replace `analyzedPhotos`
        // while we suspend, and applying the old membership set to the fresh
        // results would drop them.
        let scannedIds = analyzedPhotos.map(\.id)
        let present = await existingAssetIDs(scannedIds)
        guard present.count < scannedIds.count else { return }
        guard !Task.isCancelled, scanState == .completed, !isDeleting else { return }
        let goneIds = Set(scannedIds.filter { !present.contains($0) })
        analyzedPhotos.removeAll { goneIds.contains($0.id) }
        selectedIds.subtract(goneIds)
    }

    func toggleSelection(_ id: String) {
        selectedIds.toggle(id)
    }

    /// `allSatisfy` rather than count equality: `selectedIds` also holds picks
    /// from other tabs.
    var allVisibleSelected: Bool {
        !filteredPhotos.isEmpty && filteredPhotos.allSatisfy { selectedIds.contains($0.id) }
    }

    /// Select All / Deselect All act on the visible tab only.
    func selectAll() {
        selectedIds.formUnion(filteredPhotos.map(\.id))
    }

    func deselectAll() {
        selectedIds.subtract(filteredPhotos.map(\.id))
    }

    func deleteSelected() async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        // C11: delete across ALL tabs' selections — a batch isn't limited to
        // the visible tab.
        let allSelected = selectedIds
        guard !allSelected.isEmpty, !isDeleting else { return }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Sizes captured before the await (the assets are gone afterwards).
        let sizeById = analyzedPhotos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: allSelected,
            kind: .blurry,
            sizeById: sizeById,
            apply: { deletedIds in
                analyzedPhotos.removeAll { deletedIds.contains($0.id) }
                selectedIds.subtract(deletedIds)
            },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }

    func delete(assetId: String) async -> Bool {
        guard !isDeleting else { return !analyzedPhotos.contains(where: { $0.id == assetId }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        let sizeById = analyzedPhotos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: [assetId],
            kind: .blurry,
            sizeById: sizeById,
            apply: { deletedIds in
                analyzedPhotos.removeAll { deletedIds.contains($0.id) }
                selectedIds.subtract(deletedIds)
            },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
        return !analyzedPhotos.contains(where: { $0.id == assetId })
    }
}
