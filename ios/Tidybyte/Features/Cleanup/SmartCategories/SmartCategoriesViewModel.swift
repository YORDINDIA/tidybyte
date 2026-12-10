import SwiftUI

/// The photos one Smart Categories run covers, in the order it takes them.
///
/// Photos an earlier run finished come first, so the checkpoint rule "every id
/// before the cursor is done" holds for this run's own list, whatever order the
/// earlier run used (an older build saved its list sorted by id, and a window
/// stops with finished photos still ahead of it). The rest follow newest first,
/// so each window covers the newest photos not scanned yet.
struct CategoryScanPlan: Sendable {
    /// The library's photos in run order.
    let photos: [AssetSummary]
    /// Photos at the front of `photos` that earlier runs finished. This run
    /// starts after them.
    let resumeIndex: Int
    /// This run stops before this index. It is `photos.count` for a full scan.
    let cutIndex: Int

    var ids: [String] { photos.map(\.id) }

    /// True when the run ends at a window and photos are left to scan.
    var isPartial: Bool { cutIndex < photos.count }

    /// `finished` holds the ids earlier runs finished. Ids no longer in the
    /// library do no harm.
    static func make(photos library: [AssetSummary], finished: Set<String>) -> CategoryScanPlan {
        var done: [AssetSummary] = []
        var pending: [AssetSummary] = []
        for photo in SmartCategoriesViewModel.newestFirst(library) {
            if finished.contains(photo.id) {
                done.append(photo)
            } else {
                pending.append(photo)
            }
        }
        let ordered = done + pending
        let budget = ScanWindow.budget(remaining: pending.count)
        let cut = ScanWindow.cutIndex(in: ordered.map(\.id), skipping: finished, budget: budget)
        return CategoryScanPlan(photos: ordered, resumeIndex: done.count, cutIndex: cut)
    }
}

@Observable
@MainActor
final class SmartCategoriesViewModel {
    var categorizedPhotos: [CategorizedPhoto] = [] {
        didSet {
            indexRevision += 1
            cancelSearch()
            recomputeCategoryCounts()
            recomputeFiltered()
            if scanState == .completed {
                // A partial scan's count is a lower bound, so it is not the
                // tool's badge. The scan that finishes the library records it.
                if !hasMore { ScanResults.record(.smartCategories, count: categorizedPhotos.count) }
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
    static let savedName = "smartCategories"
    /// Per-category counts, recomputed only when `categorizedPhotos` changes so the
    /// chip row doesn't run an O(categories × photos) pass on every view update.
    private(set) var categoryCounts: [PhotoCategory: Int] = [:]
    /// Memoized active-category filter + combined size (C13 parity with
    /// `ScreenshotCleanerViewModel.sortedScreenshots`): the results view reads
    /// `filteredPhotos` in the toolbar, grid, alert, and preview sheet, so a
    /// computed filter re-ran on every render. Refreshed by the `didSet`s above.
    private(set) var cachedFilteredPhotos: [CategorizedPhoto] = []
    private(set) var cachedActiveCategorySize: Int64 = 0
    var scanState: ScanState = .idle
    var activeCategory: PhotoCategory = .memes {
        didSet { recomputeFiltered() }
    }
    /// Order inside a category. The scan reads newest first, so Newest is the default.
    var sortOrder: MediaSortOrder = .newest {
        didSet { recomputeFiltered() }
    }
    static let sortOptions: [MediaSortOrder] = [.newest, .oldest, .largest]
    var errorMessage: String?
    var searchText = "" {
        didSet {
            cancelSearch()
            appliedSearch = nil
            searchMessage = nil
            recomputeFiltered()
        }
    }
    private(set) var searchMessage: String?
    private(set) var isSearching = false
    private(set) var skippedAnalysisCount = 0
    private var appliedSearch: PhotoSearchQuery?
    private var searchTask: Task<Void, Never>?
    private var searchGeneration = 0
    private var indexRevision = 0
    private let searchOperation: @Sendable (String, Set<String>) async -> PhotoSearchResult

    var isSearchActive: Bool { !searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    func cancelSearch() {
        searchGeneration += 1
        searchTask?.cancel()
        searchTask = nil
        isSearching = false
    }

    @discardableResult
    func submitSearch() -> Task<Void, Never>? {
        cancelSearch()
        let text = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        appliedSearch = nil
        recomputeFiltered()
        isSearching = true
        let token = searchGeneration
        let epoch = ScanResults.epoch
        let vocabulary = Set(categorizedPhotos.flatMap { $0.contentLabels.keys })
        searchTask = Task {
            let result = await searchOperation(text, vocabulary)
            guard !Task.isCancelled, token == searchGeneration else { return }
            guard epoch == ScanResults.epoch else {
                isSearching = false
                searchMessage = L10n.string("Your library changed. Scan again before searching.")
                return
            }
            appliedSearch = result.query
            searchMessage = result.message
            isSearching = false
            recomputeFiltered()
        }
        return searchTask
    }
    var isDeleting = false
    /// DUP-04/DUP-09 parity: how many items the last delete actually removed,
    /// so the view can gate the success haptic on a non-zero result (C12).
    private(set) var deletedCount = 0
    /// Number of photos the most recent scan attempted to categorize (used to
    /// judge whether a heuristic bucket is disproportionately large — D-06).
    /// Updated live during the scan so the "N sorted" counter ticks (C9).
    private(set) var analyzedPhotoCount = 0

    /// True when the finished scan covers part of the library: the run stopped
    /// at a window (`ScanWindow`) with photos left to scan. The results can be
    /// acted on like any finished scan, and `scanMore()` scans the next window.
    private(set) var hasMore = false
    /// Photos the scan has covered, of `libraryTotal` photos in the library as
    /// the last window saw it.
    private(set) var scannedCount = 0
    private(set) var libraryTotal = 0
    /// Ids of every photo the windows so far finished, kept in memory so the
    /// next window needs neither the checkpoint file nor a read of it. Empty
    /// for a scan restored from disk: its first `scanMore()` reads the file.
    @ObservationIgnored private var hasWindowInMemory = false
    /// Checkpoint phase of a scan that stopped at a window. Opening the screen
    /// restores such a scan; any other checkpoint is an interrupted run, which
    /// resumes by itself.
    private static let windowPhase = "window"

    /// C1/C2: owns the cancellable scan task + generation token.
    private let scanRunner = ScanRunner(name: "smartCategories")
    private var suppressCheckpointSaves = false

    /// One selection per photo, shared by all categories (a screenshot that
    /// is also a document shows the same check in both). The action bar, the
    /// confirm and the delete all count this one set (C11).
    var selectedIds: Set<String> = [] {
        didSet { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
    }

    var totalSelectedCount: Int { selectedIds.count }

    /// Selected photos not shown in the active category.
    var selectedInOtherCategories: Int {
        selectedIds.subtracting(filteredPhotos.map(\.id)).count
    }

    var sensitivity: CategorySensitivity {
        AppPreferences.smartCategorySensitivity()
    }

    private let photoService = PhotoLibraryService.shared
    private let visionService = VisionAnalysisService()
    private let categorizationService: PhotoCategorizationService

    init(search: (@Sendable (String, Set<String>) async -> PhotoSearchResult)? = nil) {
        let intelligence = LocalPhotoIntelligence()
        searchOperation = search ?? { text, vocabulary in await intelligence.search(text, vocabulary: vocabulary) }
        categorizationService = PhotoCategorizationService(
            photoService: photoService,
            visionService: visionService
        )
    }

    var filteredPhotos: [CategorizedPhoto] {
        cachedFilteredPhotos
    }

    /// A content search spans categories and its decisions stay in memory.
    var swipeReviewRoute: SwipeSessionRoute {
        SwipeSessionRoute(
            filter: .customAssetIds(filteredPhotos.map(\.id)),
            deckKey: isSearchActive ? nil : "smartCategory.\(activeCategory.rawValue)"
        )
    }

    /// Categories that actually have matches, in canonical order — drives the
    /// chip selector so empty buckets aren't shown.
    var nonEmptyCategories: [PhotoCategory] {
        PhotoCategory.allCases.filter { (categoryCounts[$0] ?? 0) > 0 }
    }

    func count(for category: PhotoCategory) -> Int {
        categoryCounts[category] ?? 0
    }

    private func recomputeCategoryCounts() {
        var counts: [PhotoCategory: Int] = [:]
        for photo in displayedPhotos {
            for category in photo.categories {
                counts[category, default: 0] += 1
            }
        }
        categoryCounts = counts
    }

    var selectedSize: Int64 {
        categorizedPhotos.totalFileSize(selectedIds: selectedIds, idOf: \.id, sizeOf: { $0.asset.fileSize })
    }

    /// Combined size of every photo in the active category (the whole list, not
    /// just the selection) — drives the count·size summary above the grid.
    var activeCategorySize: Int64 {
        cachedActiveCategorySize
    }

    /// True when every photo currently visible (active category) is selected —
    /// drives the Select All / Deselect All toolbar toggle.
    var allVisibleSelected: Bool {
        !cachedFilteredPhotos.isEmpty && cachedFilteredPhotos.allSatisfy { selectedIds.contains($0.id) }
    }

    private func recomputeFiltered() {
        let filtered = displayedPhotos.filter { photo in
            if isSearchActive {
                return photo.wasAnalyzed && appliedSearch?.matches(labels: photo.contentLabels) == true
            }
            return photo.categories.contains(activeCategory)
        }
        cachedFilteredPhotos = sortOrder.sorted(filtered, asset: \.asset)
        cachedActiveCategorySize = filtered.reduce(0) { $0 + $1.asset.fileSize }
    }

    // MARK: - Live results

    /// What the results screen shows while the scan runs: the resumed results
    /// plus everything found so far, republished at most once a second. The
    /// category counts and the active category's list are derived from it by
    /// the same `recompute…` passes that serve the finished scan, so the view
    /// reads the same properties in both phases and never the growing array
    /// the scan appends to.
    @ObservationIgnored private var livePhotos: [CategorizedPhoto] = []
    /// True from the first publish until the scan ends or is cancelled. While
    /// set, `displayedPhotos` is the snapshot instead of `categorizedPhotos`.
    @ObservationIgnored private var showsLive = false
    /// The first snapshot with results moves the chip row to a category that
    /// has some; after that the user's choice stands.
    @ObservationIgnored private var liveCategoryPicked = false
    @ObservationIgnored private var livePublishThrottle = CheckpointThrottle(minInterval: .seconds(1))
    /// True once the snapshot holds a result. Until then the view shows the
    /// full-screen scan card. Only flips at the first result, so it does not
    /// invalidate the view on every publish.
    private(set) var hasLiveResults = false

    /// True while a scan runs, so the view can show results beside its status
    /// and keep them read-only.
    var isScanning: Bool {
        if case .scanning = scanState { return true }
        return false
    }

    /// The list the counts and the active category are computed from.
    private var displayedPhotos: [CategorizedPhoto] {
        showsLive ? livePhotos : categorizedPhotos
    }

    /// Publishes the results found so far. Throttled unless `force`, and a
    /// publish with nothing new does not use up the throttle.
    private func publishLiveResults(partial: [CategorizedPhoto], force: Bool = false) {
        let total = categorizedPhotos.count + partial.count
        guard force || total != livePhotos.count else { return }
        guard force || livePublishThrottle.shouldWrite() else { return }
        if force { livePublishThrottle.reset() }
        // Always a new array: the snapshot must not share a buffer with
        // `checkpointPartial`, or the next append to it would copy every result.
        livePhotos = categorizedPhotos + partial
        showsLive = true
        let hasResults = !livePhotos.isEmpty
        if hasLiveResults != hasResults { hasLiveResults = hasResults }
        recomputeCategoryCounts()
        if !liveCategoryPicked, let first = nonEmptyCategories.first {
            liveCategoryPicked = true
            if !nonEmptyCategories.contains(activeCategory) { activeCategory = first }
        }
        recomputeFiltered()
    }

    /// Drops the snapshot. `refresh` recomputes the counts and list from
    /// `categorizedPhotos`; the caller passes false when it assigns
    /// `categorizedPhotos` next, whose `didSet` does that.
    private func clearLiveResults(refresh: Bool = true) {
        livePublishThrottle.reset()
        liveCategoryPicked = false
        let wasShowing = showsLive
        showsLive = false
        livePhotos = []
        if hasLiveResults { hasLiveResults = false }
        if refresh && wasShowing {
            recomputeCategoryCounts()
            recomputeFiltered()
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
    /// were made with today's sensitivity (a window scanned with another one
    /// would mix two settings in one list).
    var canScanMore: Bool {
        hasMore && scanStamp == sensitivity.rawValue
    }

    /// Scans the next window and adds what it finds to the results on screen.
    /// Safe to call again and again: it does nothing while a scan runs, while a
    /// delete or a search is in flight, or when the results are not a partial
    /// scan. The results screen calls it when the user reaches the end of the
    /// grid, and from the Scan More button.
    func scanMore() {
        guard canScanMore, scanState == .completed, !isDeleting, !isSearching, !scanRunner.isRunning else { return }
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
        cancelSearch()
        if hasMore { SavedScanStore.removeCheckpoint(name: Self.savedName) }
        discardSavedPartialScan()
        hasMore = false
        scannedCount = 0
        libraryTotal = 0
        hasWindowInMemory = false
        scanState = .idle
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

    /// A window's progress runs from where it starts to where it stops, not
    /// from the first photo of the library. `value` is the service's progress
    /// through the first `end` photos; a run that starts at 0 is not changed.
    nonisolated static func windowProgress(_ value: Float, from start: Int, to end: Int) -> Float {
        guard start > 0, end > start else { return value }
        let shown = (value * Float(end) - Float(start)) / Float(end - start)
        return min(max(shown, 0), 1)
    }

    /// Whether a saved scan stopped at a window: it scanned fewer photos than
    /// the library had. A file from before windows has neither number.
    nonisolated static func isPartialScan(scanned: Int?, total: Int?) -> Bool {
        guard let scanned, let total else { return false }
        return scanned < total
    }

    /// Opening the screen resumes an interrupted run by itself, but shows the
    /// scan a window ended as the saved result it is.
    static func resumesOnOpen(checkpointPhase phase: String) -> Bool {
        phase != windowPhase
    }

    /// Progress of the run in flight, for the banner above live results.
    var scanProgress: Float {
        if case .scanning(let progress) = scanState { return progress }
        return 0
    }

    /// Pause and resume, for the scan screen's button.
    var isScanPaused: Bool { scanRunner.isPaused }

    func toggleScanPause() {
        scanRunner.togglePause()
        // Show what the last second added before the scan goes quiet.
        if scanRunner.isPaused, hasLiveResults {
            publishLiveResults(partial: checkpointPartial, force: true)
        }
    }

    /// Cancels an in-flight scan and returns the tool to `.idle`. No-op when
    /// nothing is scanning.
    func cancelScan(persistCheckpoint: Bool = true) {
        guard let token = scanRunner.currentToken else { return }
        suppressCheckpointSaves = !persistCheckpoint
        if persistCheckpoint { saveCheckpoint(token: token) }
        let cancelled = scanRunner.cancel()
        // Start Over on the scan banner. Its caller removes the checkpoint a
        // partial scan continues from, so the partial results saved beside it
        // must go too: they would come back as a scan to go on with.
        if cancelled, !persistCheckpoint { discardSavedPartialScan() }
        if cancelled, case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
            // A cancelled window leaves the start screen. Its checkpoint
            // resumes it, so the partial scan on screen before it is not
            // offered again.
            hasMore = false
            hasWindowInMemory = false
        }
    }

    /// Scans the library newest photo first. `continuing` is the next window of
    /// a partial scan (`scanMore()`): the results, the picks and the category on
    /// screen stay, and only photos no earlier window finished are analyzed.
    func scan(token: Int, continuing: Bool = false) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        PartialScanDiscard.register(.smartCategories) { Self.clearPartialScanOnDisk() }
        // The next window continues the scan on screen. If that scan is gone
        // (New Scan, a delete in flight) there is nothing to continue.
        if continuing, !(canScanMore && scanState == .completed && !isDeleting) { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch, and this run's result must then be dropped rather than
        // published as a pre-change count.
        let scanStart = ScanResults.captureStart(for: .smartCategories)
        let scanEpoch = scanStart.epoch
        searchText = ""
        scanState = .scanning(0)
        clearLiveResults(refresh: false)
        if continuing {
            // The first scanning frame already lists the results, so the
            // screen does not empty and refill.
            publishLiveResults(partial: [], force: true)
        } else {
            categorizedPhotos = []
            selectedIds.removeAll()
            deletedCount = 0
            analyzedPhotoCount = 0
            hasMore = false
            scannedCount = 0
            libraryTotal = 0
            hasWindowInMemory = false
        }

        // Date order is applied by the plan below, which also needs the
        // finished ids, so the fetch itself is not sorted.
        let library = await photoService.fetchAllPhotos(sortByCreationDate: false)
        let photos = library.filter { $0.mediaType == .photo }
        // Right after a window the finished ids are in memory. A scan restored
        // from disk reads them from the checkpoint.
        var checkpoint: SavedScanStore.ScanCheckpoint<CheckpointPayload>?
        if !continuing || !hasWindowInMemory {
            checkpoint = await SavedScanStore.loadCheckpoint(
                CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
            )
        }
        // Start Over may cancel while PhotoKit or checkpoint storage is
        // suspended. Do not create a new run after cancellation, because its
        // timestamp could be newer than the checkpoint tombstone.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let scope = SavedScanStore.currentScanScope()
        let resume = checkpoint.flatMap { saved in
            saved.scope == scope
                && ScanResume.isUsable(cursor: saved.payload.cursor, listCount: saved.payload.assetIds.count)
                ? saved.payload : nil
        }
        let summaries = continuing || resume != nil
            ? Dictionary(photos.lazy.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            : [:]
        let finished: Set<String>
        if continuing, hasWindowInMemory, checkpointScope == scope, scope != nil {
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
        if continuing {
            let reusableResults = categorizedPhotos.filter { result in
                guard finished.contains(result.id), let asset = summaries[result.id] else { return false }
                return SavedScanStore.sameModification(result.asset.modificationDate, asset.modificationDate)
            }
            if reusableResults.count != categorizedPhotos.count {
                categorizedPhotos = reusableResults
                selectedIds.formIntersection(reusableResults.map(\.id))
            }
            publishLiveResults(partial: [], force: true)
        }
        let plan = CategoryScanPlan.make(photos: photos, finished: finished)
        let cut = plan.cutIndex
        // Finished photos lead the list, so every id before the cursor is done
        // in this run's own order, which is the order the checkpoint saves.
        checkpointAssetIds = plan.ids
        checkpointModificationDates = plan.photos.map(\.modificationDate)
        checkpointCursor = plan.resumeIndex
        checkpointPartial = []
        checkpointThrottle.reset()
        checkpointRunToken = token
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = scope
        // C9: the photos this run covers, so the "N photos" indicator counts
        // what the scan is working through, not the whole library.
        analyzedPhotoCount = cut
        if let resume, !continuing {
            skippedAnalysisCount = resume.skippedAnalysisCount
            categorizedPhotos = resume.photos.compactMap { photo in
                guard finished.contains(photo.id), let asset = summaries[photo.id],
                      SavedScanStore.sameModification(photo.modified, asset.modificationDate) else { return nil }
                return CategorizedPhoto(id: photo.id, asset: asset, categories: photo.categories,
                                        contentLabels: photo.contentLabels, wasAnalyzed: photo.wasAnalyzed)
            }
            selectedIds = Set(resume.selectedIds).intersection(categorizedPhotos.map(\.id))
            // What the earlier run found is on screen before this one adds to it.
            publishLiveResults(partial: [], force: true)
        }
        saveCheckpoint(token: token, progress: Float(checkpointCursor) / Float(max(plan.photos.count, 1)))
        // A window's progress runs from where it starts to where it stops.
        let progressStart = plan.isPartial ? plan.resumeIndex : 0
        // The service sees only the photos up to the cut. That is a prefix of
        // the run's list, so its indexes, and the cursor it reports, are the
        // same numbers in the full list.
        let results = await categorizationService.categorize(
            assets: plan.isPartial ? Array(plan.photos.prefix(cut)) : plan.photos,
            sensitivity: sensitivity,
            startIndex: plan.resumeIndex,
            skipping: finished,
            pace: { [runner = self.scanRunner] in await runner.pace() },
            progress: { [weak self] progress in
                let shown = SmartCategoriesViewModel.windowProgress(progress, from: progressStart, to: cut)
                Task { @MainActor in
                    self?.scanRunner.update(token, progress: shown) { self?.scanState = .scanning(shown) }
                }
            },
            checkpoint: { [weak self] added, cursor in
                guard let self else { return }
                await self.recordCheckpoint(added, cursor: cursor, token: token)
            }
        )

        // A cancelled or superseded run must never publish results: the user may
        // have restarted the scan while this one was still unwinding, and
        // `cancelScan()` already moved the UI to `.idle` (C1/C2).
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }

        // The library changed while this scan ran, which on an iCloud library
        // is nearly always. Each result describes one photo, so keep the ones
        // whose photo still exists and was not edited.
        var merged = categorizedPhotos + results
        if scanEpoch != ScanResults.epoch {
            let summaries = await SavedScanStore.summaries(for: merged.map(\.id))
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            merged = ScanResume.keepingUnchanged(
                merged, id: \.id, modified: { $0.asset.modificationDate },
                current: { (summaries[$0] != nil, summaries[$0]?.modificationDate) }
            )
            selectedIds.formIntersection(merged.map(\.id))
        }
        // Counted against the photos this scan covers, not the whole library:
        // the ones past the cut were not tried.
        skippedAnalysisCount = max(0, cut - merged.filter(\.wasAnalyzed).count)
        // The final list replaces the snapshot with no suspension in between.
        clearLiveResults(refresh: false)
        categorizedPhotos = Self.orderedCategorizedPhotos(
            merged,
            assetIds: checkpointAssetIds
        )
        // A new scan lands on the first category that actually has results. A
        // window that adds to the list stays on the category the user is in.
        if let first = nonEmptyCategories.first, !continuing || !nonEmptyCategories.contains(activeCategory) {
            activeCategory = first
        }
        scanState = .completed
        scannedAt = .now
        scanStamp = sensitivity.rawValue
        savedScanDate = nil
        hasMore = plan.isPartial
        scannedCount = cut
        libraryTotal = plan.photos.count
        hasWindowInMemory = plan.isPartial
        saveScan()
        // A partial scan's count is only a lower bound. The window that
        // finishes the library records it, with every result found so far.
        if !plan.isPartial {
            ScanResults.record(count: categorizedPhotos.count, from: scanStart)
        }
        checkpointPartial = []
        if plan.isPartial {
            // Kept for the next window, and for the next launch: the cursor
            // covers every photo up to the cut.
            checkpointCursor = cut
            saveCheckpoint(token: token, progress: Float(cut) / Float(max(plan.photos.count, 1)), phase: Self.windowPhase)
        } else if checkpointScope == .limited {
            checkpointCursor = checkpointAssetIds.count
            saveCheckpoint(token: token, progress: 1)
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
    }

    // MARK: - Saved scan

    /// One saved result. The summary is read again from the library on restore.
    struct SavedPhoto: Codable, Sendable {
        let id: String
        let categories: Set<PhotoCategory>
        let contentLabels: [String: Float]
        let wasAnalyzed: Bool
        /// A photo edited since the scan is not restored: its categories may differ.
        let modified: Date?
    }

    struct SavedScan: Codable, Sendable {
        let scannedAt: Date
        let photos: [SavedPhoto]
        let skippedAnalysisCount: Int
        let analyzedPhotoCount: Int
        /// Set when the scan stopped at a window: photos scanned, of
        /// `libraryTotal` in the library. A scan of the whole library, and a
        /// file saved before windows existed, leave both nil.
        var scannedCount: Int? = nil
        var libraryTotal: Int? = nil
    }

    private struct CheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let cursor: Int
        let photos: [SavedPhoto]
        let skippedAnalysisCount: Int
        let analyzedPhotoCount: Int
        let selectedIds: [String]
        var modificationDates: [Date?]? = nil
    }

    @ObservationIgnored private var checkpointRunToken: Int?
    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    private var checkpointAssetIds: [String] = []
    private var checkpointModificationDates: [Date?]?
    private var checkpointCursor = 0
    /// Results found since the scan started or resumed. They are not in
    /// `categorizedPhotos` until the scan ends, so every checkpoint, including
    /// one written on cancel, carries them with the cursor that covers them.
    /// The scan hands over only the results added since its last callback and
    /// this is the one long-lived buffer they are appended to, so a batch costs
    /// its own size. Nothing else keeps this buffer: a stored copy would make
    /// the next append copy the whole array.
    @ObservationIgnored private(set) var checkpointPartial: [CategorizedPhoto] = []
    @ObservationIgnored private var checkpointThrottle = CheckpointThrottle()

    /// Merges resumed and newly analyzed results in the same order as the
    /// deterministic library snapshot used by the scan cursor.
    static func orderedCategorizedPhotos(
        _ photos: [CategorizedPhoto],
        assetIds: [String]
    ) -> [CategorizedPhoto] {
        var remaining = Dictionary(photos.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        // Read backwards so repeated snapshot IDs retain their last position.
        var ordered = assetIds.reversed().compactMap { remaining.removeValue(forKey: $0) }
        ordered.reverse()
        ordered.append(contentsOf: remaining.values.sorted { $0.id < $1.id })
        return ordered
    }

    private func checkpointPayload(with additional: [CategorizedPhoto] = []) -> CheckpointPayload {
        let ordered = Self.orderedCategorizedPhotos(
            categorizedPhotos + additional,
            assetIds: checkpointAssetIds
        )
        return CheckpointPayload(
            assetIds: checkpointAssetIds,
            cursor: checkpointCursor,
            photos: ordered.map { photo in
                SavedPhoto(id: photo.id, categories: photo.categories,
                           contentLabels: photo.contentLabels, wasAnalyzed: photo.wasAnalyzed,
                           modified: photo.asset.modificationDate)
            },
            skippedAnalysisCount: skippedAnalysisCount,
            analyzedPhotoCount: analyzedPhotoCount,
            selectedIds: selectedIds.sorted(),
            modificationDates: checkpointModificationDates
        )
    }

    private func saveCheckpoint(token: Int, progress: Float? = nil, phase: String = "categorize") {
        // Until this run reads the library, these fields may describe the
        // preceding window. A quick Cancel must not rewrite that checkpoint.
        guard !suppressCheckpointSaves, !Task.isCancelled, scanRunner.isCurrent(token),
              checkpointRunToken == token, SavedScanStore.canPersistScan(), let runID = checkpointRunID,
              let startedAt = checkpointStartedAt, let scope = checkpointScope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(with: checkpointPartial), name: Self.savedName, stamp: sensitivity.rawValue,
            phase: phase, cursor: checkpointCursor,
            processedCount: checkpointCursor, totalCount: checkpointAssetIds.count,
            progress: progress ?? Float(checkpointCursor) / Float(max(checkpointAssetIds.count, 1)),
            libraryEpoch: ScanResults.epoch, scope: scope, runID: runID, startedAt: startedAt
        )
    }

    /// `added` holds the results found since the previous call, not the running
    /// total. A call dropped here by the guard drops every later one too (a
    /// cancelled or superseded run stays so), so the cursor and the results
    /// always move together.
    private func recordCheckpoint(_ added: [CategorizedPhoto], cursor: Int, token: Int) {
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        accumulateCheckpoint(added, cursor: cursor)
        publishLiveResults(partial: checkpointPartial)
        guard checkpointThrottle.shouldWrite() else { return }
        saveCheckpoint(token: token, progress: Float(cursor) / Float(max(checkpointAssetIds.count, 1)))
    }

    /// Appends a batch to `checkpointPartial` and moves the cursor past it.
    /// Split out of `recordCheckpoint`, which needs a live scan token, so the
    /// accumulation can be tested on its own.
    func accumulateCheckpoint(_ added: [CategorizedPhoto], cursor: Int) {
        checkpointCursor = cursor
        checkpointPartial.append(contentsOf: added)
    }

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        let photos = categorizedPhotos.map {
            SavedPhoto(id: $0.id, categories: $0.categories, contentLabels: $0.contentLabels,
                       wasAnalyzed: $0.wasAnalyzed, modified: $0.asset.modificationDate)
        }
        // The sensitivity of the scan on screen, not today's setting.
        SavedScanStore.save(
            SavedScan(scannedAt: scannedAt, photos: photos, skippedAnalysisCount: skippedAnalysisCount,
                      analyzedPhotoCount: analyzedPhotoCount,
                      scannedCount: hasMore ? scannedCount : nil,
                      libraryTotal: hasMore ? libraryTotal : nil),
            name: Self.savedName,
            stamp: scanStamp
        )
    }

    /// Start Over can be tapped before this model has loaded the previous
    /// scan. Check the on-disk payload, preserving a complete scan and its stamp.
    func discardSavedPartialScan() {
        Self.clearPartialScanOnDisk()
    }

    private static func clearPartialScanOnDisk() {
        // A full-library saved scan may be hidden only temporarily by limited
        // access. Starting a limited scan over must not erase that full scan.
        guard SavedScanStore.canTrustLibrary() else { return }
        SavedScanStore.updateSavedScan(SavedScan.self, name: Self.savedName) { saved in
            guard Self.isPartialScan(scanned: saved.scannedCount, total: saved.libraryTotal) else { return nil }
            return SavedScan(scannedAt: saved.scannedAt, photos: [], skippedAnalysisCount: 0, analyzedPhotoCount: 0)
        }
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do picks that are no longer listed.
    func restoreSavedScan(
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        guard scanState == .idle, categorizedPhotos.isEmpty else { return }
        // Only the phase decides, so the checkpoint's payload (every result of
        // the scan) is not read here. `scan` reads it when a run resumes. A
        // checkpoint whose payload turns out unreadable then starts a scan from
        // the newest photo, which replaces the checkpoint on its first write and
        // leaves the saved scan alone until it finishes.
        var interrupted = false
        if let checkpoint = await SavedScanStore.loadCheckpointHeader(
            name: Self.savedName, stamp: sensitivity.rawValue
        ) {
            guard scanState == .idle, categorizedPhotos.isEmpty else { return }
            // An interrupted run goes on by itself. A scan that stopped at a
            // window is a result: it is shown below, with Scan More.
            if Self.resumesOnOpen(checkpointPhase: checkpoint.phase) {
                if scanRunner.mayAutoResume {
                    startScan()
                    return
                }
                interrupted = true
            }
        }
        guard scanState == .idle, categorizedPhotos.isEmpty, SavedScanStore.canTrustLibrary() else { return }
        let stamp = sensitivity.rawValue
        guard let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName, stamp: stamp) else { return }
        let partial = Self.isPartialScan(scanned: saved.payload.scannedCount, total: saved.payload.libraryTotal)
        // The system ended runs of this scan, so it no longer resumes by itself.
        // Its saved scan is only the part found before the last window, and the
        // checkpoint holds what the window found since. Showing the saved scan
        // with a footer would let Scan More skip those photos with their results
        // lost, so the start screen stays, and Start Analysis resumes the
        // checkpoint. A finished scan of the whole library still shows.
        if interrupted, partial { return }
        let epoch = ScanResults.epoch
        let summaries = await loadSummaries(saved.payload.photos.map(\.id))
        let picks = await SavedScanStore.selection(name: Self.savedName)
        // The user left, or started a scan meanwhile: that wins.
        guard !Task.isCancelled, scanState == .idle, categorizedPhotos.isEmpty else { return }
        let restored = saved.payload.photos.compactMap { photo -> CategorizedPhoto? in
            guard let asset = summaries[photo.id], SavedScanStore.sameModification(photo.modified, asset.modificationDate) else { return nil }
            return CategorizedPhoto(id: photo.id, asset: asset, categories: photo.categories,
                                    contentLabels: photo.contentLabels, wasAnalyzed: photo.wasAnalyzed)
        }
        guard !restored.isEmpty || partial else { return }
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        scanStamp = stamp
        skippedAnalysisCount = saved.payload.skippedAnalysisCount
        analyzedPhotoCount = saved.payload.analyzedPhotoCount
        // Set before the results: assigning them records the badge and saves
        // the scan, and a partial scan does neither as a whole one.
        hasMore = partial
        scannedCount = partial ? saved.payload.scannedCount ?? 0 : 0
        libraryTotal = partial ? saved.payload.libraryTotal ?? 0 : 0
        hasWindowInMemory = false
        scanState = .completed
        categorizedPhotos = restored
        if !nonEmptyCategories.contains(activeCategory), let first = nonEmptyCategories.first {
            activeCategory = first
        }
        selectedIds = picks.intersection(restored.map(\.id))
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    /// D-06: the "Saved from Apps" bucket is recall-heavy by design (filename
    /// heuristics). When it dominates the library, explain that detection is
    /// heuristic so users don't mistake it for ground truth.
    var categoryExplanation: String? {
        guard activeCategory == .savedFromApps else { return nil }
        let savedCount = count(for: .savedFromApps)
        // "Large relative to the library": at least 20% of analyzed photos.
        if savedCount > 0, savedCount * 5 >= max(analyzedPhotoCount, 1) {
            return L10n.string("Detected by file name heuristics — may include some camera photos")
        }
        return nil
    }

    /// Drops results deleted elsewhere (Swipe Review, the Photos app).
    /// An in-flight scan rejects changed epochs before publishing instead.
    func pruneDeleted(
        unchangedAssetIDs: (@MainActor ([AssetSummary]) async -> Set<String>)? = nil
    ) async {
        guard scanState == .completed, !categorizedPhotos.isEmpty, !isDeleting else { return }
        cancelSearch()
        let token = indexRevision
        let epoch = ScanResults.epoch
        let lookup = unchangedAssetIDs ?? { await PhotoLibraryService.shared.unchangedAssetIDs($0) }
        let unchanged = await lookup(categorizedPhotos.map(\.asset))
        guard !Task.isCancelled, scanState == .completed, !isDeleting,
              token == indexRevision, epoch == ScanResults.epoch else { return }
        retainUnchangedPhotos(unchanged)
    }

    func retainUnchangedPhotos(_ unchanged: Set<String>) {
        let remaining = categorizedPhotos.filter { unchanged.contains($0.id) }
        guard remaining.count != categorizedPhotos.count else { return }
        categorizedPhotos = remaining
        selectedIds.formIntersection(categorizedPhotos.map(\.id))
        searchMessage = L10n.string("Removed changed or unavailable photos. Scan again to include new or edited photos.")
    }

    func toggleSelection(_ id: String) {
        selectedIds.toggle(id)
    }

    /// Select All / Deselect All act on the visible category only.
    func selectAll() {
        selectedIds.formUnion(filteredPhotos.map(\.id))
    }

    func deselectAll() {
        selectedIds.subtract(filteredPhotos.map(\.id))
    }

    private func removeIds(_ ids: Set<String>) {
        categorizedPhotos.removeAll { ids.contains($0.id) }
        selectedIds.subtract(ids)
    }

    func deleteSelected() async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        // C11: delete across ALL categories' selections.
        let allSelected = selectedIds
        guard !allSelected.isEmpty, !isDeleting else { return }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Sizes captured before the await (the assets are gone afterwards).
        let sizeById = categorizedPhotos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: allSelected,
            kind: .smartCategories,
            sizeById: sizeById,
            apply: { removeIds($0) },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }

    func delete(assetId: String) async -> Bool {
        guard !isDeleting else { return !categorizedPhotos.contains(where: { $0.id == assetId }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        let sizeById = categorizedPhotos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: [assetId],
            kind: .smartCategories,
            sizeById: sizeById,
            apply: { removeIds($0) },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
        return !categorizedPhotos.contains(where: { $0.id == assetId })
    }
}
