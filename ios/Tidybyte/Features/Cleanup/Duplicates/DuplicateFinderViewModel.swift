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
        didSet {
            if !keepsSavedPicks { SavedScanStore.saveSelection(selectedForDeletion, name: Self.savedName) }
        }
    }
    /// Set while a restore installs picks the saved file already holds, so they
    /// are not written back unchanged.
    private var keepsSavedPicks = false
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
    /// Deletes the given photos. Tests replace it, as for Similar Photos.
    @ObservationIgnored var performDelete: @MainActor ([String]) async throws -> PhotoDeletionOutcome = {
        try await PhotoLibraryService.shared.deleteAssets(identifiers: $0)
    }
    /// C1/C2: owns the cancellable scan task + generation token.
    private let scanRunner: ScanRunner
    private var suppressCheckpointSaves = false
    /// The run the user cancelled and wants kept. The service hands over its
    /// newest checkpoint while that run unwinds, after `cancelScan` returned
    /// and the runner no longer names it, so this run's token may still write.
    /// Nil after Start Over: a discarded run writes nothing.
    @ObservationIgnored private var checkpointCommitToken: Int?
    /// The library's access scope now. A checkpoint is written only while it is
    /// the scope the run started with. Tests replace it, as PhotoKit has none.
    @ObservationIgnored var currentScope: @MainActor () -> SavedScanStore.ScanScope? = {
        SavedScanStore.currentScanScope()
    }
    /// The current summaries of the given ids, as the library has them now. Ids
    /// the library no longer has are absent. A scan that ends after a library
    /// change reads them (`reconcileAfterLibraryChange`). Tests inject it.
    private let loadCurrentAssets: @MainActor ([String]) async -> [String: AssetSummary]
    /// A library change reached `pruneDeleted` while a scan was running. The
    /// prune runs when the scan has published its result.
    private var pendingPrune = false

    /// `scanRunner` is for tests that need a scan in flight without running one.
    init(
        loadCurrentAssets: @escaping @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:),
        scanRunner: ScanRunner? = nil
    ) {
        self.loadCurrentAssets = loadCurrentAssets
        self.scanRunner = scanRunner ?? ScanRunner(name: "duplicates")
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
    /// pass ends, `finishScan(epoch:)` still completes the scan, and nothing
    /// here is saved. Sorted and merged as the finished list is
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
        pendingPrune = false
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

    /// Stops the scan. A user cancel (`persistCheckpoint`) keeps what the scan
    /// had: the detection services publish their newest checkpoint as
    /// cancellation unwinds (up to a throttle interval of hashing that no
    /// periodic checkpoint holds), and that report arrives after this call
    /// returns, when `scanRunner.isCurrent` is already false. The cancelled
    /// run's token is kept in `checkpointCommitToken` so `receiveCheckpoint`
    /// still writes it. Start Over (`persistCheckpoint: false`) discards: the
    /// caller removes the file, and nothing from this run is written again.
    func cancelScan(persistCheckpoint: Bool = true) {
        suppressCheckpointSaves = !persistCheckpoint
        if !persistCheckpoint { checkpointCommitToken = nil }
        pendingPrune = false
        let token = scanRunner.currentToken
        guard scanRunner.cancel() else { return }
        if persistCheckpoint { checkpointCommitToken = token }
        if case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    /// Clears what the screen shows for a scan that is starting. Every scan
    /// starts with nothing marked: the live list is read-only, and the picks
    /// are made when the scan ends. A fresh scan also clears the saved picks,
    /// which belonged to the result it replaces. A resume leaves the file as it
    /// is: the checkpoint it continues holds no picks (`CheckpointPayload`), so
    /// there is nothing to restore into them, and writing an empty set would
    /// only destroy what the file holds if the resume is abandoned. The picks
    /// are written when the scan ends (`selectNonBestAssets`).
    /// Both lists go, not only the scanned type's: a result from an earlier
    /// scan of another type must not survive into this one.
    func resetForScan(resuming: Bool) {
        if resuming {
            keepsSavedPicks = true
            selectedForDeletion = []
            keepsSavedPicks = false
        } else {
            selectedForDeletion = []
        }
        exactGroups = []
        visualGroups = []
        errorMessage = nil
        skippedICloudCount = 0
        deletedCount = 0
    }

    private func scan(token: Int) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch. The result is then kept, but checked against the library
        // before it is published (`reconcileAfterLibraryChange`), and its count
        // is not recorded as the scan's.
        let scanStart = ScanResults.captureStart(for: .duplicates)
        let scanEpoch = scanStart.epoch
        let currentScanType = scanType
        // The scan stops here while paused and slows when the device needs it to.
        await duplicateService.setPacing { [runner = self.scanRunner] in await runner.pace() }
        let savedCheckpoint = await loadCheckpoint(for: currentScanType)
        // No epoch check: a library change here only makes the scan reconcile its
        // result at the end. Returning would leave a tap on Scan doing nothing.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        scanState = .scanning(0)
        clearLiveResults()
        resetForScan(resuming: savedCheckpoint != nil)

        // Capture the scan type once so progress math stays consistent even if the
        // view model is deallocated mid-scan (the @Sendable closures would otherwise
        // read self?.scanType and silently default to the wrong multiplier).
        let assets = await photoService.fetchAssets(filter: .allMedia)

        // A cancelled scan leaves the state alone: `cancelScan()` already moved
        // the UI to `.idle`, and writing it here would stomp a scan the user
        // restarted while this one was still unwinding (C1/C2).
        if Task.isCancelled { return }

        let assetCount = assets.count
        // The checkpoint is used whatever the library did since it was written.
        // Each pass reuses only what still describes the library: the exact pass
        // a hash of a photo that was not modified since (`reusableHashes`), the
        // visual pass its saved comparison when the photos it compared, their
        // hashes and their order are the same (`candidateSignature`), and the
        // saved perceptual hashes the photos that were not modified.
        let resumePayload = savedCheckpoint?.payload
        let runID = UUID()
        let startedAt = Date.now
        let scope = currentScope()
        beginCheckpointRun(runID, startedAt: startedAt, scope: scope)
        var exactCheckpointForVisual: ExactDuplicateCheckpoint?
        // Every hash the exact pass holds when it ends, for a checkpoint that
        // follows it: the visual pass's, and the one kept for a limited scope.
        var completedExactCheckpoint: ExactDuplicateCheckpoint?

        if currentScanType == .exact || currentScanType == .all {
            let scale: Float = currentScanType == .all ? 0.5 : 1.0
            // The exact cursor indexes the photos the pass hashes, not every
            // asset, so the checkpoint's total counts the same list.
            let exactTotal = await Task.detached(priority: .userInitiated) {
                DuplicateDetectionService.exactScanCount(of: assets)
            }.value
            guard !Task.isCancelled else { return }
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
                        self?.receiveCheckpoint(CheckpointWrite(
                            token: token,
                            phase: "exact",
                            cursor: state.cursor,
                            processedCount: state.cursor,
                            totalCount: exactTotal,
                            progress: progress * scale,
                            stamp: currentScanType.rawValue,
                            // The saved comparison rides along: this pass writes the file
                            // until the visual pass starts, and the visual pass checks
                            // the comparison against its own photos (`candidateSignature`).
                            payload: CheckpointPayload(exact: state, visual: resumePayload?.visual),
                            epoch: scanEpoch,
                            runID: runID,
                            startedAt: startedAt,
                            scope: scope
                        ))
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
            completedExactCheckpoint = result.checkpoint
            if currentScanType == .all {
                liveExact = result.groups
                publishLiveGroups()
                // The photos that formed no group stay in it: a resumed scan
                // would otherwise hash all of them again, and a photo added
                // since could not be matched with them.
                exactCheckpointForVisual = result.checkpoint ?? ExactDuplicateCheckpoint(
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
            // The visual pass reads the photos only, and both of its cursors
            // (thumbnail, then comparison anchor) stay inside that list.
            let photoCount = assets.reduce(0) { $1.mediaType == .photo ? $0 + 1 : $0 }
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
                        self?.receiveCheckpoint(CheckpointWrite(
                            token: token,
                            phase: "visual",
                            cursor: cursor,
                            processedCount: min(cursor, photoCount),
                            totalCount: photoCount,
                            progress: startProgress + progress * scale,
                            stamp: currentScanType.rawValue,
                            payload: CheckpointPayload(exact: savedExactCheckpoint, visual: state),
                            epoch: scanEpoch,
                            runID: runID,
                            startedAt: startedAt,
                            scope: scope
                        ))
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

        // The library changed while the scan ran, which on an iCloud library is
        // nearly always. Keep the groups whose photos still exist and were not
        // edited instead of throwing the whole scan away. The live list stays
        // up meanwhile.
        let libraryChanged = scanEpoch != ScanResults.epoch
        if libraryChanged {
            await reconcileAfterLibraryChange()
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        }
        // The live list is done: the result below replaces it.
        clearLiveResults()
        finishScan(epoch: scanEpoch)
        scannedAt = .now
        savedScanDate = nil
        saveScan()
        selectNonBestAssets()
        if checkpointScope == .limited {
            // Keep a complete limited-scope result as a resumable partial scan.
            // The next entry restores it without treating hidden assets as gone.
            // It holds the comparisons only. The picks are not kept: they are
            // the automatic ones, which the scan that resumes it chooses again
            // from the groups it ends with (see `CheckpointPayload`).
            if let scope = checkpointScope {
                SavedScanStore.saveCheckpoint(
                    CheckpointPayload(exact: completedExactCheckpoint, visual: completedVisualCheckpoint),
                    name: Self.savedName, stamp: currentScanType.rawValue, phase: "complete",
                    cursor: assetCount, processedCount: assetCount, totalCount: assetCount,
                    progress: 1, libraryEpoch: scanEpoch, scope: scope, runID: runID, startedAt: startedAt
                )
            }
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        checkpointRunID = nil
        checkpointStartedAt = nil
        checkpointScope = nil
        if libraryChanged {
            // `record(count:from:)` refuses a scan that started before a library
            // change. These groups were checked against the library after it, so
            // their count is the list on screen, as after a prune.
            ScanResults.record(.duplicates, count: totalDuplicateCount)
        } else {
            ScanResults.record(count: totalDuplicateCount, from: scanStart)
        }
        // A library change that landed while the scan ran: prune now that
        // publishing can't be overwritten by a later tick.
        if pendingPrune {
            pendingPrune = false
            await pruneDeleted()
        }
    }

    /// Completes the scan. The groups are published as they are, whatever the
    /// library did meanwhile: `reconcileAfterLibraryChange()` has already
    /// dropped what a change invalidated, so this no longer discards a result.
    /// Returns whether the library was unchanged since `scanEpoch`, that is,
    /// whether the groups are exactly what the scan found.
    @discardableResult
    func finishScan(epoch scanEpoch: Int) -> Bool {
        scanState = .completed
        return scanEpoch == ScanResults.epoch
    }

    /// Keeps the groups of a scan that ran across a library change that are
    /// still true, and drops the rest, before the scan publishes. A photo that
    /// was deleted, or edited since it was hashed or compared (its modification
    /// date differs from the analyzed one), is no longer an exact or visual copy
    /// of what the scan matched it with. A group left with fewer than two photos
    /// goes, and the selection follows the groups.
    ///
    /// Without full library access a photo missing from the lookup may still
    /// exist, so only a photo that is present and edited is dropped then. With
    /// access denied the lookup is empty and the scan is kept whole.
    func reconcileAfterLibraryChange() async {
        let ids = Set((exactGroups + visualGroups).flatMap { $0.assets.map(\.id) })
        guard !ids.isEmpty else { return }
        let current = await loadCurrentAssets(Array(ids))
        // Cancelled, or no longer the scan that owns the groups.
        guard !Task.isCancelled, isScanning else { return }
        // Read after the lookup: access can be limited or revoked while it runs.
        let absentIsGone = SavedScanStore.canTrustLibrary()
        let exact = Self.keepingUnchanged(exactGroups, current: current, absentIsGone: absentIsGone)
        let visual = Self.keepingUnchanged(visualGroups, current: current, absentIsGone: absentIsGone)
        // Assign only what changed: each assignment refreshes the sorted list.
        if Self.assetCount(exact) != Self.assetCount(exactGroups) { exactGroups = exact }
        if Self.assetCount(visual) != Self.assetCount(visualGroups) { visualGroups = visual }
        // DUP-07 needs no second run. The visual groups were already stripped of
        // every photo an exact group claimed, and the claims only shrank.
        let kept = exactGroups + visualGroups
        let picks = selectedForDeletion
            .intersection(kept.flatMap { $0.assets.map(\.id) })
            .subtracting(kept.map(\.bestAssetId))
        if picks != selectedForDeletion { selectedForDeletion = picks }
    }

    private func loadCheckpoint(for type: DuplicateScanType) async -> SavedScanStore.ScanCheckpoint<CheckpointPayload>? {
        guard SavedScanStore.canPersistScan(), let scope = currentScope(), scanState == .idle else { return nil }
        let checkpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self,
            name: Self.savedName,
            stamp: type.rawValue
        )
        // A library change counter restarts at zero each launch, so it says nothing
        // about this checkpoint. Each pass checks what it reuses against the library.
        guard let checkpoint, checkpoint.scope == scope else { return nil }
        return checkpoint
    }

    /// One checkpoint as the service reported it, with the run it belongs to.
    struct CheckpointWrite {
        let token: Int
        let phase: String
        let cursor: Int
        let processedCount: Int
        let totalCount: Int
        let progress: Float
        let stamp: String
        let payload: CheckpointPayload
        let epoch: Int
        let runID: UUID
        let startedAt: Date
        let scope: SavedScanStore.ScanScope?
    }

    /// Names the run whose checkpoints may be written. `scan` calls it once the
    /// library is read; a report from any other run is dropped (`persist`).
    func beginCheckpointRun(_ runID: UUID, startedAt: Date, scope: SavedScanStore.ScanScope?) {
        checkpointRunID = runID
        checkpointStartedAt = startedAt
        checkpointScope = scope
    }

    /// A checkpoint from the service. Written while its run is the live scan, and
    /// also when the user cancelled that run and wants it kept
    /// (`cancelScan(persistCheckpoint: true)`): the report the service makes as
    /// it unwinds, and any report already on its way, arrive after the cancel.
    /// A run discarded by Start Over, or replaced by a newer one, writes nothing.
    /// The service throttles its periodic reports (5 s), so this is cheap: it
    /// keeps no copy of its own, the file is the newest state.
    func receiveCheckpoint(_ write: CheckpointWrite) {
        guard !suppressCheckpointSaves,
              scanRunner.isCurrent(write.token) || write.token == checkpointCommitToken else { return }
        persist(write)
    }

    private func persist(_ write: CheckpointWrite) {
        // The epoch invalidates published results, not versioned work. Exact
        // hashes and visual comparisons validate their inputs against the live
        // library on resume; still require this run and the same access scope.
        guard !Task.isCancelled, SavedScanStore.canPersistScan(),
              checkpointRunID == write.runID, let scope = write.scope,
              currentScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            write.payload,
            name: Self.savedName,
            stamp: write.stamp,
            phase: write.phase,
            cursor: write.cursor,
            processedCount: write.processedCount,
            totalCount: write.totalCount,
            progress: write.progress,
            libraryEpoch: write.epoch,
            scope: scope,
            runID: write.runID,
            startedAt: write.startedAt
        )
    }

    // MARK: - Saved scan

    /// One saved group. The summaries are read again from the library on restore.
    struct SavedGroup: Codable, Sendable, Equatable {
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

    /// What a checkpoint file holds: the exact pass's hashes and the visual
    /// pass's comparison. Nothing else.
    ///
    /// Older files also held `assetIds`, the sorted id list of the library
    /// (about 1 MB of JSON at 25,000 photos), and `selectedForDeletion`. Both are
    /// gone. A resume works per photo (`reusableHashes`, `candidateSignature`),
    /// so it never needed the list, and nothing read it. The picks were written
    /// only by a limited-access scan when it completed, and were always the
    /// automatic ones (`selectNonBestAssets`): the user's own changes are never
    /// written to a checkpoint. A resumed scan chooses them again from the
    /// groups it ends with, which also covers exact groups that appeared
    /// since, so reading the old ones back would be worse than ignoring them.
    /// Decoding ignores both keys when an old file has them.
    struct CheckpointPayload: Codable, Sendable {
        let exact: ExactDuplicateCheckpoint?
        let visual: VisualDuplicateCheckpoint?
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        SavedScanStore.save(
            SavedScan(scannedAt: scannedAt, scanType: scanType, exactGroups: Self.savedGroups(exactGroups),
                      visualGroups: Self.savedGroups(visualGroups), skippedICloudCount: skippedICloudCount),
            name: Self.savedName
        )
    }

    private static func savedGroups(_ groups: [DuplicateGroup]) -> [SavedGroup] {
        groups.map { SavedGroup(id: $0.id, assetIds: $0.assets.map(\.id), bestAssetId: $0.bestAssetId) }
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted since,
    /// or modified since the scan finished, drop out, a group left with one photo
    /// goes, and picks that are no longer listed are dropped. The saved picks are used as they are (the automatic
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
        let scanDate = saved.payload.scannedAt
        let rebuild = { (groups: [SavedGroup], type: DuplicateType) -> [DuplicateGroup] in
            groups.compactMap { group in
                // A photo listed twice counts once: a file written by an earlier
                // version could hold one, and it would inflate the group. A photo
                // modified after the scan is no longer the copy it matched.
                let assets = Self.uniqueById(group.assetIds.compactMap { summaries[$0] })
                    .filter { !Self.wasModified($0, after: scanDate) }
                // The saved keeper stays while it is there. Otherwise the best of
                // the rest, as when a photo leaves a group on screen (`shrunk`).
                guard assets.count >= 2,
                      let best = DuplicateGroup.keeperId(preferring: group.bestAssetId, in: assets) else { return nil }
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
        // Both lists are set while the state is still `.idle`: a group list saves
        // the scan as soon as the state is `.completed`, so setting the first
        // one then would write it next to an empty second list.
        exactGroups = exact
        visualGroups = visual
        scanState = .completed
        // The file is rewritten once, and only when it lost a photo or a group.
        if Self.savedGroups(exact) != saved.payload.exactGroups || Self.savedGroups(visual) != saved.payload.visualGroups {
            saveScan()
        }
        let restoredPicks = picks
            .intersection((exact + visual).flatMap { $0.assets.map(\.id) })
            .subtracting((exact + visual).map(\.bestAssetId))
        // Setting the picks saves them. A file that already holds these is left alone.
        let fileAgrees = restoredPicks == picks
        if restoredPicks != selectedForDeletion || !fileAgrees {
            keepsSavedPicks = fileAgrees
            selectedForDeletion = restoredPicks
            keepsSavedPicks = false
        }
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    /// Drops items deleted or edited elsewhere (Swipe Review, the Photos app)
    /// from their groups. Runs on a library change, and only after a scan has
    /// published results. The scan itself drops both when it ends after a change
    /// (`reconcileAfterLibraryChange`); this is the same rule for a change that
    /// lands after the result is on screen. An edited photo is no longer an
    /// exact or visual copy of what it was matched with, and it must not stay
    /// marked for deletion under a group that no longer describes it.
    ///
    /// The lookup reads identifiers and modification dates only, never the
    /// resources, so it is cheap on every library change.
    ///
    /// `authorization` defaults to the live status; tests pass one, and
    /// `readAuthorization` for the check after the lookup. With full access a
    /// photo the library no longer lists is gone. With limited access a photo
    /// missing from the lookup may only be hidden, so only a listed photo that
    /// was edited is dropped. With no access the lookup is empty, which would
    /// read as every photo deleted, so nothing is dropped.
    func pruneDeleted(
        authorization: PHAuthorizationStatus = PHPhotoLibrary.authorizationStatus(for: .readWrite),
        readAuthorization: () -> PHAuthorizationStatus = { PHPhotoLibrary.authorizationStatus(for: .readWrite) },
        unchangedAssetIDs: (@MainActor ([AssetSummary]) async -> Set<String>)? = nil,
        existingIds: (@MainActor ([String]) async -> Set<String>)? = nil
    ) async {
        // A change that lands mid-scan can't prune yet (the groups are still
        // being published), so it is remembered and applied when the scan ends.
        if isScanning {
            pendingPrune = true
            return
        }
        guard scanState == .completed, !isDeleting else { return }
        // Both lists, not the scan type's view of them: `allGroups` follows the
        // picker, and a hidden list still holds photos.
        let scanned = Self.uniqueById((exactGroups + visualGroups).flatMap(\.assets))
        guard !scanned.isEmpty, let scope = SavedScanStore.scanScope(for: authorization) else { return }
        let known = Set(scanned.map(\.id))
        let findUnchanged = unchangedAssetIDs ?? { await PhotoLibraryService.shared.unchangedAssetIDs($0) }
        let unchanged = await findUnchanged(scanned)
        var listed: Set<String> = []
        if scope == .limited {
            let findListed = existingIds ?? { await PhotoLibraryService.shared.existingIds($0) }
            listed = await findListed(Array(known))
        }
        // The user can limit or revoke access while PhotoKit answers.
        guard scanState == .completed, !isDeleting, !Task.isCancelled,
              SavedScanStore.scanScope(for: readAuthorization()) == scope else { return }
        let changed = scope == .full
            ? known.subtracting(unchanged)
            : known.intersection(listed).subtracting(unchanged)
        pruneGone(changed)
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
        await performDeletion(of: selectedForDeletion)
    }

    /// DUP-04a: delete just one group's checked copies through the shared delete
    /// flow. Only what the user has checked in this group: an unchecked copy
    /// was a deliberate "keep".
    ///
    /// The selection is never narrowed to this group, so the picks in every
    /// other group, on screen and in the saved file, are as the user left them
    /// while the system prompt is up and whatever the prompt's outcome is:
    /// declined, cancelled, failed or partly done. `applyDeletion` removes the
    /// ids that were really deleted from the groups and the selection, and
    /// nothing else changes. A copy that failed to delete stays in its group
    /// and stays checked.
    func delete(group: DuplicateGroup) async {
        await performDeletion(of: checkedIds(in: group))
    }

    private func performDeletion(of requested: Set<String>) async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        guard !requested.isEmpty, !isDeleting else { return }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Freed bytes must be attributed from the pre-delete metadata — the
        // assets are gone from the library once the delete returns.
        let sizeById = allGroups.reduce(into: [String: Int64]()) { result, group in
            for asset in group.assets { result[asset.id] = asset.fileSize }
        }
        let outcome = await CleanupDeletion.delete(
            requestedIds: requested,
            kind: .duplicates,
            sizeById: sizeById,
            performDelete: performDelete,
            apply: { applyDeletion(of: $0) },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }

    /// Removes deleted ids from both group lists (collapsing groups below two
    /// members), then restores the selection to the surviving non-best assets —
    /// WITHOUT re-arming assets the user explicitly deselected (C6).
    private func applyDeletion(of deletedIds: Set<String>) {
        // A declined or cancelled delete removes nothing: no group changes, so
        // none is reassigned, and none writes the saved scan again.
        guard !deletedIds.isEmpty else { return }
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
    ///
    /// The strip is final, and that is deliberate. When an exact group later
    /// collapses (deletions, a library change), its last photo is in neither
    /// list: it is not offered to a visual group again.
    /// - The photo is the only copy left of its file, so the exact group's job
    ///   is done, and nothing is lost: the library still has the photo, and the
    ///   result never offered a delete that it now withholds.
    /// - The visual groups it was stripped from are unchanged and still shown
    ///   as long as two photos remain; only the relation to this photo stays
    ///   hidden, as it was from the start of the scan.
    /// - Offering it again needs the visual groups as they were before the
    ///   strip. The saved scan does not hold them (it saves what is on screen),
    ///   so a restored result could not do it, and the same scan would then
    ///   differ between a session and its restore. A new scan finds it.
    /// `testACollapsedExactGroupsSurvivorStaysOutOfBothLists` pins this.
    static func deduplicateVisualGroups(
        exactGroups: [DuplicateGroup],
        visualGroups: [DuplicateGroup]
    ) -> [DuplicateGroup] {
        let claimed = Set(exactGroups.flatMap { $0.assets.map(\.id) })
        guard !claimed.isEmpty else { return visualGroups }
        return shrunk(visualGroups) { !claimed.contains($0.id) }
    }

    /// The groups of a scan that ran across a library change, minus the photos
    /// that were deleted or edited since the scan read them. `current` is the
    /// library's answer for the scan's ids. A photo is kept when its modification
    /// date is the analyzed one. A photo `current` lacks is kept only when
    /// `absentIsGone` is false (limited or no access: absence proves nothing).
    static func keepingUnchanged(
        _ groups: [DuplicateGroup],
        current: [String: AssetSummary],
        absentIsGone: Bool
    ) -> [DuplicateGroup] {
        shrunk(groups) { asset in
            guard let now = current[asset.id] else { return !absentIsGone }
            return SavedScanStore.sameModification(asset.modificationDate, now.modificationDate)
        }
    }

    /// Photos across the groups. Filtering only removes photos, so an equal
    /// count means nothing was removed.
    private static func assetCount(_ groups: [DuplicateGroup]) -> Int {
        groups.reduce(0) { $0 + $1.assets.count }
    }

    /// The photos with each id once, in order. A photo listed twice in a group
    /// would count twice in the duplicate count and in the bytes a delete frees.
    static func uniqueById(_ assets: [AssetSummary]) -> [AssetSummary] {
        var seen = Set<String>()
        return assets.filter { seen.insert($0.id).inserted }
    }

    /// Keeps the photos `isKept` accepts. A group left with fewer than two goes.
    /// The keeper stays when it survived: it was the best of a larger group, so
    /// it is still the best of the survivors. When it did not, the best of the
    /// survivors by `BestAssetSelector` (DUP-10) takes over. That is the rule a
    /// fresh scan applies to a new group (`exactResult`, `selectBestAsset`) and
    /// a restore applies to a saved one (`DuplicateGroup.keeperId`), and it is
    /// deterministic: it ends on the photo id.
    private static func shrunk(
        _ groups: [DuplicateGroup],
        keeping isKept: (AssetSummary) -> Bool
    ) -> [DuplicateGroup] {
        groups.compactMap { group in
            let remaining = uniqueById(group.assets.filter(isKept))
            guard remaining.count > 1,
                  let bestAssetId = DuplicateGroup.keeperId(preferring: group.bestAssetId, in: remaining) else { return nil }
            return DuplicateGroup(
                id: group.id,
                assets: remaining,
                bestAssetId: bestAssetId,
                type: group.type
            )
        }
    }

    /// True when the photo was modified after `date`, so it is no longer what a
    /// scan that finished at `date` analyzed. A photo with no date is not.
    static func wasModified(_ asset: AssetSummary, after date: Date) -> Bool {
        guard let modified = asset.modificationDate else { return false }
        return modified > date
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
        Self.shrunk(groups) { !deleted.contains($0.id) }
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
