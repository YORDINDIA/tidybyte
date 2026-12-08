import SwiftUI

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
                ScanResults.record(.smartCategories, count: categorizedPhotos.count)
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
        suppressCheckpointSaves = false
        scanRunner.start { [weak self] token in
            guard let self else { return }
            await self.scan(token: token)
        }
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
        if scanRunner.cancel(), case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    func scan(token: Int) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch, and this run's result must then be dropped rather than
        // published as a pre-change count.
        let scanStart = ScanResults.captureStart(for: .smartCategories)
        let scanEpoch = scanStart.epoch
        searchText = ""
        scanState = .scanning(0)
        clearLiveResults(refresh: false)
        categorizedPhotos = []
        selectedIds.removeAll()
        deletedCount = 0
        analyzedPhotoCount = 0

        let assets = await photoService.fetchAllPhotos().sorted { $0.id < $1.id }
        // C9: counted live so the "N sorted" indicator ticks during the scan.
        let photoCount = assets.filter { $0.mediaType == .photo }.count
        scanRunner.update(token) { self.analyzedPhotoCount = photoCount }
        let checkpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
        )
        // Start Over may cancel while PhotoKit or checkpoint storage is
        // suspended. Do not create a new run after cancellation, because its
        // timestamp could be newer than the checkpoint tombstone.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let assetIds = assets.filter { $0.mediaType == .photo }.map(\.id)
        // A checkpoint stays usable after photos were added or removed: it
        // finished the first `cursor` ids of its own list, and only the rest
        // is scanned again.
        let resume = checkpoint.flatMap { saved in
            saved.scope == SavedScanStore.currentScanScope()
                && ScanResume.isUsable(cursor: saved.payload.cursor, listCount: saved.payload.assetIds.count)
                ? saved.payload : nil
        }
        let processedIds = resume.map { ScanResume.processedIds(in: $0.assetIds, cursor: $0.cursor) } ?? []
        checkpointAssetIds = assetIds
        checkpointCursor = ScanResume.leadingProcessedCount(in: assetIds, processed: processedIds)
        checkpointPartial = []
        checkpointThrottle.reset()
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = SavedScanStore.currentScanScope()
        if let resume {
            skippedAnalysisCount = resume.skippedAnalysisCount
            analyzedPhotoCount = resume.analyzedPhotoCount
            let summaries = await SavedScanStore.summaries(for: resume.photos.map(\.id))
            categorizedPhotos = resume.photos.compactMap { photo in
                guard let asset = summaries[photo.id], SavedScanStore.sameModification(photo.modified, asset.modificationDate) else { return nil }
                return CategorizedPhoto(id: photo.id, asset: asset, categories: photo.categories,
                                        contentLabels: photo.contentLabels, wasAnalyzed: photo.wasAnalyzed)
            }
            selectedIds = Set(resume.selectedIds).intersection(categorizedPhotos.map(\.id))
            // What the earlier run found is on screen before this one adds to it.
            publishLiveResults(partial: [], force: true)
        }
        saveCheckpoint(token: token, progress: Float(checkpointCursor) / Float(max(assetIds.count, 1)))
        let results = await categorizationService.categorize(
            assets: assets,
            sensitivity: sensitivity,
            startIndex: checkpointCursor,
            skipping: processedIds,
            pace: { [runner = self.scanRunner] in await runner.pace() },
            progress: { [weak self] progress in
                Task { @MainActor in
                    self?.scanRunner.update(token, progress: progress) { self?.scanState = .scanning(progress) }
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
        skippedAnalysisCount = max(0, photoCount - merged.filter(\.wasAnalyzed).count)
        // The final list replaces the snapshot with no suspension in between.
        clearLiveResults(refresh: false)
        categorizedPhotos = Self.orderedCategorizedPhotos(
            merged,
            assetIds: checkpointAssetIds
        )
        // Land on the first category that actually has results.
        if let first = nonEmptyCategories.first {
            activeCategory = first
        }
        scanState = .completed
        scannedAt = .now
        scanStamp = sensitivity.rawValue
        savedScanDate = nil
        saveScan()
        ScanResults.record(count: categorizedPhotos.count, from: scanStart)
        checkpointPartial = []
        if checkpointScope == .limited {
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
    }

    private struct CheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let cursor: Int
        let photos: [SavedPhoto]
        let skippedAnalysisCount: Int
        let analyzedPhotoCount: Int
        let selectedIds: [String]
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    private var checkpointAssetIds: [String] = []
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
            selectedIds: selectedIds.sorted()
        )
    }

    private func saveCheckpoint(token: Int, progress: Float? = nil) {
        guard !suppressCheckpointSaves, !Task.isCancelled, scanRunner.isCurrent(token), SavedScanStore.canPersistScan(), let runID = checkpointRunID,
              let startedAt = checkpointStartedAt, let scope = checkpointScope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(with: checkpointPartial), name: Self.savedName, stamp: sensitivity.rawValue,
            phase: "categorize", cursor: checkpointCursor,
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
                      analyzedPhotoCount: analyzedPhotoCount),
            name: Self.savedName,
            stamp: scanStamp
        )
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do picks that are no longer listed.
    func restoreSavedScan(
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        guard scanState == .idle, categorizedPhotos.isEmpty else { return }
        if scanRunner.mayAutoResume, await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
        ) != nil {
            guard scanState == .idle, categorizedPhotos.isEmpty else { return }
            startScan()
            return
        }
        guard scanState == .idle, categorizedPhotos.isEmpty, SavedScanStore.canTrustLibrary() else { return }
        let stamp = sensitivity.rawValue
        guard let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName, stamp: stamp) else { return }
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
        guard !restored.isEmpty else { return }
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        scanStamp = stamp
        skippedAnalysisCount = saved.payload.skippedAnalysisCount
        analyzedPhotoCount = saved.payload.analyzedPhotoCount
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
