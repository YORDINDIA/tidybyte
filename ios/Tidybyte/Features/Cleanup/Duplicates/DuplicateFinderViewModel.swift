import Photos
import SwiftUI

@Observable
@MainActor
final class DuplicateFinderViewModel {
    var exactGroups: [DuplicateGroup] = [] {
        didSet {
            refreshSortedGroups()
            if scanState == .completed { saveScan() }
        }
    }
    var visualGroups: [DuplicateGroup] = [] {
        didSet {
            refreshSortedGroups()
            if scanState == .completed { saveScan() }
        }
    }
    var scanState: ScanState = .idle
    var selectedForDeletion: Set<String> = [] {
        didSet { SavedScanStore.saveSelection(selectedForDeletion, name: Self.savedName) }
    }
    /// When the results on screen were scanned, if they came from a saved scan.
    private(set) var savedScanDate: Date?
    /// When the results were scanned. A re-save after a delete keeps it.
    private var scannedAt = Date.now
    static let savedName = "duplicates"
    var scanType: DuplicateScanType = .exact {
        didSet { refreshSortedGroups() }
    }
    var errorMessage: String?
    var isDeleting = false
    /// DUP-03: exact scans skip iCloud-only assets (hashing would download
    /// them); the count is surfaced so the UI can explain why they're absent.
    var skippedICloudCount = 0
    /// DUP-04: how many items the last delete actually removed, so the view can
    /// gate the success haptic on a non-zero result (no more "Delete 0 Items").
    var deletedCount = 0

    private let photoService = PhotoLibraryService.shared
    private let visionService = VisionAnalysisService()
    private let duplicateService: DuplicateDetectionService
    /// C1/C2: owns the cancellable scan task + generation token.
    private let scanRunner = ScanRunner(name: "duplicates")
    private var suppressCheckpointSaves = false

    init() {
        duplicateService = DuplicateDetectionService(
            photoService: photoService,
            visionService: visionService,
            // Saved hashes are a cache, so they follow the saved-scan switch
            // that keeps unit tests from writing files.
            hashStoreURL: SavedScanStore.isEnabled
                ? URL.cachesDirectory.appending(path: "PerceptualHashCache.json", directoryHint: .notDirectory)
                : nil
        )
    }

    var allGroups: [DuplicateGroup] {
        switch scanType {
        case .exact: return exactGroups
        case .visual: return visualGroups
        case .all: return exactGroups + visualGroups
        }
    }

    /// Display order inside each type. In the All view exact groups stay
    /// first, as the scan lists them: they are the safer ones to delete.
    var groupSortOrder: GroupSortOrder = .mostItems {
        didSet { refreshSortedGroups() }
    }
    /// Cached: the list reads it on every render, and only the groups, the
    /// scan type or the order can change it.
    private(set) var sortedGroups: [DuplicateGroup] = []

    private func refreshSortedGroups() {
        let exact = scanType == .visual ? [] : groupSortOrder.sorted(exactGroups) { $0.assets }
        let visual = scanType == .exact ? [] : groupSortOrder.sorted(visualGroups) { $0.assets }
        sortedGroups = exact + visual
    }

    // MARK: - Live results (display only)

    /// The groups found so far, for the list shown beside the scan's status.
    /// Never the result: `exactGroups` and `visualGroups` stay empty until each
    /// pass ends, `finishScan(epoch:)` still decides whether the scan counts,
    /// and nothing here is saved. Sorted and merged as the finished list is
    /// (`liveList`), and replaced at most once a second by the service's
    /// `groupsFound` callback, never once per group.
    private(set) var liveGroups: [DuplicateGroup] = []
    /// What the service last reported for the pass that is running. A late
    /// report from a pass that has ended is dropped (`livePass`).
    @ObservationIgnored private var liveExact: [DuplicateGroup] = []
    @ObservationIgnored private var liveVisual: [DuplicateGroup] = []

    private enum LivePass {
        case idle, exact, visual
    }

    @ObservationIgnored private var livePass: LivePass = .idle

    /// True while a scan runs, so the view can show results beside its status.
    var isScanning: Bool {
        if case .scanning = scanState { return true }
        return false
    }

    /// The list the finished screen would show for these groups: exact groups
    /// first, then visual groups with the photos an exact group already claims
    /// removed (DUP-07), each part in `order`.
    static func liveList(
        exact: [DuplicateGroup],
        visual: [DuplicateGroup],
        order: GroupSortOrder
    ) -> [DuplicateGroup] {
        let remaining = deduplicateVisualGroups(exactGroups: exact, visualGroups: visual)
        let exactPart = order.sorted(exact) { $0.assets }
        let visualPart = order.sorted(remaining) { $0.assets }
        return exactPart + visualPart
    }

    private func publishLiveGroups() {
        liveGroups = Self.liveList(exact: liveExact, visual: liveVisual, order: groupSortOrder)
    }

    /// A report from the service. Dropped unless this run is current and the
    /// pass it came from is the pass that is running.
    private func receiveLiveGroups(_ groups: [DuplicateGroup], pass: LivePass, token: Int) {
        guard scanRunner.isCurrent(token), isScanning, livePass == pass else { return }
        switch pass {
        case .exact: liveExact = groups
        case .visual: liveVisual = groups
        case .idle: return
        }
        publishLiveGroups()
    }

    private func clearLiveResults() {
        livePass = .idle
        liveExact = []
        liveVisual = []
        if !liveGroups.isEmpty { liveGroups = [] }
    }

    var totalDuplicateCount: Int {
        allGroups.reduce(0) { $0 + $1.assets.count - 1 }
    }

    var selectedSavingsBytes: Int64 {
        allGroups.reduce(Int64(0)) { total, group in
            total + group.assets.filter { selectedForDeletion.contains($0.id) }
                .reduce(0) { subtotal, asset in subtotal + asset.fileSize }
        }
    }

    /// Every non-best asset across every group is selected (keepers excluded —
    /// one confirmation must never be able to delete every copy of a photo, C7).
    var allSelectedForDeletion: Bool {
        let allDeletableIds = Set(allGroups.flatMap { Self.nonBestAssetIds(in: $0) })
        return !allDeletableIds.isEmpty && selectedForDeletion == allDeletableIds
    }

    // MARK: - Scan lifecycle (DUP-02/C1)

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
    }

    func cancelScan(persistCheckpoint: Bool = true) {
        suppressCheckpointSaves = !persistCheckpoint
        // The detection services publish a checkpoint as cancellation unwinds.
        // Keep the runner alive long enough for that callback to commit.
        if scanRunner.cancel(), case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    private func scan(token: Int) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch, and this run's result must then be dropped rather than
        // published as a pre-change count.
        let scanStart = ScanResults.captureStart(for: .duplicates)
        let scanEpoch = scanStart.epoch
        let currentScanType = scanType
        // The scan stops here while paused and slows when the device needs it to.
        await duplicateService.setPacing { [runner = self.scanRunner] in await runner.pace() }
        let savedCheckpoint = await loadCheckpoint(for: currentScanType)
        guard !Task.isCancelled, scanRunner.isCurrent(token), scanEpoch == ScanResults.epoch else { return }
        scanState = .scanning(0)
        clearLiveResults()
        selectedForDeletion.removeAll()
        // Both lists go, not only the scanned type's: a result from an earlier
        // scan of another type must not survive into this one.
        exactGroups = []
        visualGroups = []
        errorMessage = nil
        skippedICloudCount = 0
        deletedCount = 0

        // Capture the scan type once so progress math stays consistent even if the
        // view model is deallocated mid-scan (the @Sendable closures would otherwise
        // read self?.scanType and silently default to the wrong multiplier).
        let assets = await photoService.fetchAssets(filter: .allMedia)

        // A cancelled scan leaves the state alone: `cancelScan()` already moved
        // the UI to `.idle`, and writing it here would stomp a scan the user
        // restarted while this one was still unwinding (C1/C2).
        if Task.isCancelled { return }

        let assetIds = assets.map(\.id).sorted()
        let resumePayload = savedCheckpoint.flatMap { $0.payload.assetIds == assetIds ? $0.payload : nil }
        let runID = UUID()
        let startedAt = Date.now
        let scope = SavedScanStore.currentScanScope()
        checkpointRunID = runID
        checkpointStartedAt = startedAt
        checkpointScope = scope
        var exactCheckpointForVisual: ExactDuplicateCheckpoint?

        if currentScanType == .exact || currentScanType == .all {
            let scale: Float = currentScanType == .all ? 0.5 : 1.0
            livePass = .exact
            let result = await duplicateService.findExactDuplicates(
                assets: assets,
                resume: resumePayload?.exact,
                progress: { [weak self] progress in
                    Task { @MainActor in
                        // C2: dropped when the scan is no longer current.
                        self?.scanRunner.update(token, progress: progress * scale) { self?.scanState = .scanning(progress * scale) }
                    }
                },
                checkpoint: { [weak self] state, progress in
                    Task { @MainActor in
                        self?.persistCheckpoint(
                            token: token,
                            phase: "exact",
                            cursor: state.cursor,
                            processedCount: state.cursor,
                            totalCount: assets.count,
                            progress: progress * scale,
                            stamp: currentScanType.rawValue,
                            payload: CheckpointPayload(assetIds: assetIds, exact: state, visual: nil),
                            epoch: scanEpoch,
                            runID: runID,
                            startedAt: startedAt,
                            scope: scope
                        )
                    }
                },
                groupsFound: { [weak self] groups in
                    Task { @MainActor in
                        self?.receiveLiveGroups(groups, pass: .exact, token: token)
                    }
                }
            )
            guard !Task.isCancelled else { return }
            exactGroups = result.groups
            skippedICloudCount = result.skippedCount
            // The pass is over: its last report may still be in flight, and
            // the list is its final groups from here on.
            livePass = .idle
            if currentScanType == .all {
                liveExact = result.groups
                publishLiveGroups()
                exactCheckpointForVisual = ExactDuplicateCheckpoint(
                    cursor: assets.count,
                    hashGroups: Dictionary(uniqueKeysWithValues: result.groups.map { ($0.id, $0.assets.map(\.id)) }),
                    skippedCount: result.skippedCount
                )
            }
        }

        var completedVisualCheckpoint: VisualDuplicateCheckpoint?
        let savedExactCheckpoint = exactCheckpointForVisual

        if currentScanType == .visual || currentScanType == .all {
            let startProgress: Float = currentScanType == .all ? 0.5 : 0
            let scale: Float = currentScanType == .all ? 0.5 : 1.0
            livePass = .visual
            let visual = await duplicateService.findVisualDuplicates(
                assets: assets,
                resume: resumePayload?.visual,
                progress: { [weak self] progress in
                    Task { @MainActor in
                        let value = startProgress + progress * scale
                        self?.scanRunner.update(token, progress: value) { self?.scanState = .scanning(value) }
                    }
                },
                checkpoint: { [weak self] state, progress in
                    Task { @MainActor in
                        let cursor = max(state.generationCursor, state.anchorCursor)
                        self?.persistCheckpoint(
                            token: token,
                            phase: "visual",
                            cursor: cursor,
                            processedCount: cursor,
                            totalCount: assets.count,
                            progress: startProgress + progress * scale,
                            stamp: currentScanType.rawValue,
                            payload: CheckpointPayload(assetIds: assetIds, exact: savedExactCheckpoint, visual: state),
                            epoch: scanEpoch,
                            runID: runID,
                            startedAt: startedAt,
                            scope: scope
                        )
                    }
                },
                groupsFound: { [weak self] groups in
                    Task { @MainActor in
                        self?.receiveLiveGroups(groups, pass: .visual, token: token)
                    }
                }
            )
            guard !Task.isCancelled else { return }
            livePass = .idle
            visualGroups = visual.groups
            completedVisualCheckpoint = visual.checkpoint
        }

        // DUP-07: exact groups are authoritative — an asset already claimed by an
        // exact group is dropped from visual groups so `.all` totals don't
        // double-count the same photo.
        if currentScanType == .all {
            visualGroups = Self.deduplicateVisualGroups(
                exactGroups: exactGroups,
                visualGroups: visualGroups
            )
        }

        // A cancelled or superseded run must never publish results: the user may
        // have restarted the scan (and switched scan type) while this one was
        // still unwinding, and publishing would pair these groups with the new
        // type's empty list.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }

        // The live list is done: the result below replaces it, or is dropped.
        clearLiveResults()
        guard finishScan(epoch: scanEpoch) else { return }
        scannedAt = .now
        savedScanDate = nil
        saveScan()
        selectNonBestAssets()
        if checkpointScope == .limited {
            // Keep a complete limited-scope result as a resumable partial scan.
            // The next entry restores it without treating hidden assets as gone.
            if let scope = checkpointScope {
                let exactCheckpoint = ExactDuplicateCheckpoint(
                    cursor: Int.max,
                    hashGroups: Dictionary(uniqueKeysWithValues: exactGroups.map { ($0.id, $0.assets.map(\.id)) }),
                    skippedCount: skippedICloudCount
                )
                SavedScanStore.saveCheckpoint(
                    CheckpointPayload(assetIds: assetIds, exact: exactCheckpoint, visual: completedVisualCheckpoint,
                                     selectedForDeletion: selectedForDeletion.sorted()),
                    name: Self.savedName, stamp: currentScanType.rawValue, phase: "complete",
                    cursor: assetIds.count, processedCount: assetIds.count, totalCount: assetIds.count,
                    progress: 1, libraryEpoch: scanEpoch, scope: scope, runID: runID, startedAt: startedAt
                )
            }
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        checkpointRunID = nil
        checkpointStartedAt = nil
        checkpointScope = nil
        ScanResults.record(count: totalDuplicateCount, from: scanStart)

    }

    func finishScan(epoch scanEpoch: Int) -> Bool {
        // The library changed mid-scan: this run's count is dropped, so its
        // groups would disagree with the badge it used to feed. Drop them too
        // instead of listing duplicates that may no longer exist.
        guard scanEpoch == ScanResults.epoch else {
            exactGroups = []
            visualGroups = []
            scanState = .idle
            return false
        }

        scanState = .completed
        return true
    }

    private func loadCheckpoint(for type: DuplicateScanType) async -> SavedScanStore.ScanCheckpoint<CheckpointPayload>? {
        guard SavedScanStore.canPersistScan(), let scope = SavedScanStore.currentScanScope(), scanState == .idle else { return nil }
        let checkpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self,
            name: Self.savedName,
            stamp: type.rawValue
        )
        // A library change counter restarts at zero each launch, so it says nothing
        // about this checkpoint. The caller compares the saved photo list.
        guard let checkpoint, checkpoint.scope == scope else { return nil }
        return checkpoint
    }

    private func persistCheckpoint(
        token: Int,
        phase: String,
        cursor: Int,
        processedCount: Int,
        totalCount: Int,
        progress: Float,
        stamp: String,
        payload: CheckpointPayload,
        epoch: Int,
        runID: UUID,
        startedAt: Date,
        scope: SavedScanStore.ScanScope?
    ) {
        guard !suppressCheckpointSaves, scanRunner.isCurrent(token), !Task.isCancelled,
              epoch == ScanResults.epoch, SavedScanStore.canPersistScan(),
              checkpointRunID == runID, let scope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            payload,
            name: Self.savedName,
            stamp: stamp,
            phase: phase,
            cursor: cursor,
            processedCount: processedCount,
            totalCount: totalCount,
            progress: progress,
            libraryEpoch: epoch,
            scope: scope,
            runID: runID,
            startedAt: startedAt
        )
    }

    // MARK: - Saved scan

    /// One saved group. The summaries are read again from the library on restore.
    struct SavedGroup: Codable, Sendable {
        let id: String
        let assetIds: [String]
        let bestAssetId: String
    }

    struct SavedScan: Codable, Sendable {
        let scannedAt: Date
        let scanType: DuplicateScanType
        let exactGroups: [SavedGroup]
        let visualGroups: [SavedGroup]
        let skippedICloudCount: Int
    }

    private struct CheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let exact: ExactDuplicateCheckpoint?
        let visual: VisualDuplicateCheckpoint?
        let selectedForDeletion: [String]

        init(
            assetIds: [String],
            exact: ExactDuplicateCheckpoint?,
            visual: VisualDuplicateCheckpoint?,
            selectedForDeletion: [String] = []
        ) {
            self.assetIds = assetIds
            self.exact = exact
            self.visual = visual
            self.selectedForDeletion = selectedForDeletion
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            assetIds = try container.decode([String].self, forKey: .assetIds)
            exact = try container.decodeIfPresent(ExactDuplicateCheckpoint.self, forKey: .exact)
            visual = try container.decodeIfPresent(VisualDuplicateCheckpoint.self, forKey: .visual)
            selectedForDeletion = try container.decodeIfPresent([String].self, forKey: .selectedForDeletion) ?? []
        }
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        let save = { (groups: [DuplicateGroup]) in
            groups.map { SavedGroup(id: $0.id, assetIds: $0.assets.map(\.id), bestAssetId: $0.bestAssetId) }
        }
        SavedScanStore.save(
            SavedScan(scannedAt: scannedAt, scanType: scanType, exactGroups: save(exactGroups),
                      visualGroups: save(visualGroups), skippedICloudCount: skippedICloudCount),
            name: Self.savedName
        )
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted since
    /// drop out, a group left with one photo goes, and picks that are no longer
    /// listed are dropped. The saved picks are used as they are (the automatic
    /// selection does not run over them), except that a keeper is never checked.
    func restoreSavedScan(
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        let resumed = await scanRunner.resumeCheckpointIfAvailable(
            while: { scanState == .idle && exactGroups.isEmpty && visualGroups.isEmpty },
            load: { await loadCheckpoint(for: scanType) != nil },
            resume: { startScan() }
        )
        guard !resumed, !Task.isCancelled, !scanRunner.isRunning,
              scanState == .idle, exactGroups.isEmpty, visualGroups.isEmpty, SavedScanStore.canTrustLibrary(),
              let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName) else { return }
        let epoch = ScanResults.epoch
        let ids = (saved.payload.exactGroups + saved.payload.visualGroups).flatMap(\.assetIds)
        let summaries = await loadSummaries(ids)
        let picks = await SavedScanStore.selection(name: Self.savedName)
        // The user left, or started a scan meanwhile: that wins.
        guard !Task.isCancelled, !scanRunner.isRunning, scanState == .idle, exactGroups.isEmpty, visualGroups.isEmpty else { return }
        let rebuild = { (groups: [SavedGroup], type: DuplicateType) -> [DuplicateGroup] in
            groups.compactMap { group in
                let assets = group.assetIds.compactMap { summaries[$0] }
                guard assets.count >= 2 else { return nil }
                let best = assets.contains { $0.id == group.bestAssetId } ? group.bestAssetId : assets[0].id
                return DuplicateGroup(id: group.id, assets: assets, bestAssetId: best, type: type)
            }
        }
        let exact = rebuild(saved.payload.exactGroups, .exact)
        let visual = rebuild(saved.payload.visualGroups, .visual)
        guard !exact.isEmpty || !visual.isEmpty else { return }
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        scanType = saved.payload.scanType
        skippedICloudCount = saved.payload.skippedICloudCount
        scanState = .completed
        exactGroups = exact
        visualGroups = visual
        selectedForDeletion = picks
            .intersection((exact + visual).flatMap { $0.assets.map(\.id) })
            .subtracting((exact + visual).map(\.bestAssetId))
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    /// Drops items deleted elsewhere (Swipe Review, the Photos app) from their
    /// groups, as Blurry Photos does. Runs on a library change, and only after a
    /// scan has published results.
    /// `authorization` defaults to the live status; tests pass one. Without library
    /// access `existingIds` is empty, which would read as every asset deleted.
    func pruneDeleted(authorization: PHAuthorizationStatus = PHPhotoLibrary.authorizationStatus(for: .readWrite)) async {
        guard scanState == .completed, !isDeleting else { return }
        let gone = await CleanupDeletion.vanishedIds(among: Set(allGroups.flatMap { $0.assets.map(\.id) }), authorization: authorization)
        guard scanState == .completed, !isDeleting else { return }
        pruneGone(gone)
    }

    /// Removes `gone` from every group. A group left with one item disappears,
    /// the keeper is re-picked when it was removed, and the selection keeps only
    /// ids that still exist.
    func pruneGone(_ gone: Set<String>) {
        guard !gone.isEmpty else { return }
        applyDeletion(of: gone)
    }

    // MARK: - Deletion

    func deleteSelected() async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        guard !selectedForDeletion.isEmpty, !isDeleting else { return }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Freed bytes must be attributed from the pre-delete metadata — the
        // assets are gone from the library once the delete returns.
        let sizeById = allGroups.reduce(into: [String: Int64]()) { result, group in
            for asset in group.assets { result[asset.id] = asset.fileSize }
        }
        let outcome = await CleanupDeletion.delete(
            requestedIds: selectedForDeletion,
            kind: .duplicates,
            sizeById: sizeById,
            apply: { applyDeletion(of: $0) },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }

    /// DUP-04a: delete just one group's non-best assets through the shared
    /// delete flow. `applyDeletion` collapses the selection to this group's
    /// survivors, so the user's other selections are layered back on here —
    /// restricted to assets that still exist, because a partial failure means
    /// the rest of this group's ids really were deleted (re-arming them would
    /// leave ghosts that inflate counts and report as deleted a second time).
    func delete(group: DuplicateGroup) async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        // Only what the user has checked in this group: an unchecked copy was
        // a deliberate "keep".
        let ids = checkedIds(in: group)
        guard !ids.isEmpty, !isDeleting else { return }
        let previousSelection = selectedForDeletion
        selectedForDeletion = ids
        await deleteSelected()
        let survivors = Set(allGroups.flatMap { $0.assets.map(\.id) })
        if ids.isSubset(of: survivors) {
            // Total failure: `apply` never ran, so the selection is still this
            // group's full non-best set — restore exactly what the user had
            // instead of re-arming assets they explicitly deselected.
            selectedForDeletion = previousSelection
        } else {
            selectedForDeletion.formUnion(previousSelection.intersection(survivors))
        }
    }

    /// Removes deleted ids from both group lists (collapsing groups below two
    /// members), then restores the selection to the surviving non-best assets —
    /// WITHOUT re-arming assets the user explicitly deselected (C6).
    private func applyDeletion(of deletedIds: Set<String>) {
        exactGroups = normalizeGroups(exactGroups, removing: deletedIds)
        visualGroups = normalizeGroups(visualGroups, removing: deletedIds)
        // C6: intersect with survivors instead of recomputing select-all-non-best,
        // so explicit keep-deselections survive the delete round-trip.
        selectedForDeletion.formIntersection(Set(allGroups.flatMap { $0.assets.map(\.id) }))
        // A keeper is never marked. A re-picked keeper may have been selected as a
        // copy, and with no delete toggle the user could not clear it.
        selectedForDeletion.subtract(allGroups.map(\.bestAssetId))
        ScanResults.record(.duplicates, count: totalDuplicateCount)
    }

    // MARK: - Selection (DUP-04c)

    /// Select All targets only the non-best assets (C7): keepers are never
    /// selected, so a single confirmation can never wipe out every copy.
    func selectAllForDeletion() {
        selectedForDeletion = Set(allGroups.flatMap { Self.nonBestAssetIds(in: $0) })
    }

    func deselectAllForDeletion() {
        selectedForDeletion.removeAll()
    }

    func toggleSelection(_ assetId: String) {
        var state = SelectionState(ids: selectedForDeletion)
        state.toggle(assetId)
        selectedForDeletion = state.ids
    }

    /// Every copy in the group except the keeper is marked (C7: never the keeper).
    func isGroupSelected(_ group: DuplicateGroup) -> Bool {
        SelectionState(ids: selectedForDeletion).isGroupMarked(group.assets.map(\.id), keeper: group.bestAssetId)
    }

    /// The group's Select control: marks every copy but the keeper, or clears
    /// them when they are all marked already.
    func toggleGroupSelection(_ group: DuplicateGroup) {
        // The current copy: "Keep as Best" may have moved the keeper since the caller read it.
        let group = (exactGroups + visualGroups).first { $0.id == group.id } ?? group
        var state = SelectionState(ids: selectedForDeletion)
        state.toggleGroup(group.assets.map(\.id), keeper: group.bestAssetId)
        selectedForDeletion = state.ids
    }

    func setBest(assetId: String, in groupId: String) {
        if let exactIndex = exactGroups.firstIndex(where: { $0.id == groupId }) {
            let oldBest = exactGroups[exactIndex].bestAssetId
            exactGroups[exactIndex] = DuplicateGroup(
                id: exactGroups[exactIndex].id,
                assets: exactGroups[exactIndex].assets,
                bestAssetId: assetId,
                type: exactGroups[exactIndex].type
            )
            var state = SelectionState(ids: selectedForDeletion)
            state.setBest(newBest: assetId, oldBest: oldBest)
            selectedForDeletion = state.ids
            return
        }

        if let visualIndex = visualGroups.firstIndex(where: { $0.id == groupId }) {
            let oldBest = visualGroups[visualIndex].bestAssetId
            visualGroups[visualIndex] = DuplicateGroup(
                id: visualGroups[visualIndex].id,
                assets: visualGroups[visualIndex].assets,
                bestAssetId: assetId,
                type: visualGroups[visualIndex].type
            )
            var state = SelectionState(ids: selectedForDeletion)
            state.setBest(newBest: assetId, oldBest: oldBest)
            selectedForDeletion = state.ids
        }
    }

    // MARK: - Helpers

    /// The checked (marked for deletion) assets of one group.
    func checkedIds(in group: DuplicateGroup) -> Set<String> {
        Set(group.assets.map(\.id)).intersection(selectedForDeletion)
    }

    /// The asset ids a group-scoped delete targets (everything but the keeper).
    static func nonBestAssetIds(in group: DuplicateGroup) -> Set<String> {
        Set(group.assets.filter { $0.id != group.bestAssetId }.map(\.id))
    }

    /// DUP-07: exact groups are authoritative — assets already claimed by an
    /// exact group are dropped from visual groups so `.all` results don't
    /// double-count. Visual groups that shrink below two members collapse, and
    /// the keeper is re-picked via BestAssetSelector when the old one was
    /// claimed by an exact group.
    static func deduplicateVisualGroups(
        exactGroups: [DuplicateGroup],
        visualGroups: [DuplicateGroup]
    ) -> [DuplicateGroup] {
        let claimed = Set(exactGroups.flatMap { $0.assets.map(\.id) })
        guard !claimed.isEmpty else { return visualGroups }
        return visualGroups.compactMap { group in
            let remaining = group.assets.filter { !claimed.contains($0.id) }
            guard remaining.count > 1 else { return nil }
            let bestAssetId = remaining.contains(where: { $0.id == group.bestAssetId })
                ? group.bestAssetId
                : (BestAssetSelector.bestByMetadata(from: remaining) ?? remaining[0]).id
            return DuplicateGroup(
                id: group.id,
                assets: remaining,
                bestAssetId: bestAssetId,
                type: group.type
            )
        }
    }

    /// Default after a scan: exact copies are pre-selected (all but the keeper,
    /// never a favorite). Visual groups are different shots that look alike,
    /// so they start with nothing selected.
    private func selectNonBestAssets() {
        var state = SelectionState()
        for group in allGroups where group.type == .exact {
            state.selectNonBest(assets: group.assets, bestAssetId: group.bestAssetId)
        }
        selectedForDeletion = state.ids
    }

    private func normalizeGroups(_ groups: [DuplicateGroup], removing deleted: Set<String>) -> [DuplicateGroup] {
        groups.compactMap { group in
            let remaining = group.assets.filter { !deleted.contains($0.id) }
            guard remaining.count > 1 else { return nil }
            // DUP-10: re-pick the keeper through the shared BestAssetSelector
            // instead of the local duplicate ladder (removed).
            let bestAssetId = remaining.contains(where: { $0.id == group.bestAssetId })
                ? group.bestAssetId
                : (BestAssetSelector.bestByMetadata(from: remaining) ?? remaining[0]).id
            return DuplicateGroup(
                id: group.id,
                assets: remaining,
                bestAssetId: bestAssetId,
                type: group.type
            )
        }
    }
}

enum DuplicateScanType: String, CaseIterable, Codable, Sendable {
    case exact = "Exact"
    case visual = "Visual"
    case all = "All"

    /// Raw value stays English (it is the persisted/test identity); this is the
    /// segmented control's label. Literals, not `rawValue`, so the extractor
    /// can see them.
    var displayName: String {
        switch self {
        case .exact: L10n.string("Exact")
        case .visual: L10n.string("Visual")
        case .all: L10n.string("All")
        }
    }

    var description: LocalizedStringKey {
        switch self {
        case .exact: "Identical local files matched byte-for-byte."
        case .visual: "Similar-looking shots matched by appearance."
        case .all: "Runs both exact and visual matching."
        }
    }
}
