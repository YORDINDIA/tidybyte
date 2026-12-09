import SwiftUI

/// How old a text photo must be to show. Notes, tickets, receipts and boards
/// go out of date within weeks, so the results start a month back by default.
enum TextPhotoAge: String, CaseIterable, Sendable, Codable {
    case twoWeeks, oneMonth, threeMonths, oneYear

    var displayName: String {
        switch self {
        case .twoWeeks: L10n.string("Older than 2 weeks")
        case .oneMonth: L10n.string("Older than 1 month")
        case .threeMonths: L10n.string("Older than 3 months")
        case .oneYear: L10n.string("Older than 1 year")
        }
    }

    /// Photos taken on or before this date are old enough.
    func cutoff(from now: Date, calendar: Calendar = .current) -> Date {
        let (component, value): (Calendar.Component, Int) = switch self {
        case .twoWeeks: (.day, -14)
        case .oneMonth: (.month, -1)
        case .threeMonths: (.month, -3)
        case .oneYear: (.year, -1)
        }
        return calendar.date(byAdding: component, value: value, to: now) ?? now
    }
}

/// What counts as a text photo, kept pure so it can be tested.
enum TextPhotoPolicy {
    /// The scan reads only photos at least this old: the youngest age choice.
    static let scanAge = TextPhotoAge.twoWeeks

    /// "A lot of text": a page, a board, a ticket or a receipt, not a sign or a
    /// label. Either many characters, or several lines of a fair amount.
    nonisolated static func isTextHeavy(_ amount: TextAmount) -> Bool {
        amount.succeeded
            && (amount.characterCount >= 80 || (amount.lineCount >= 4 && amount.characterCount >= 40))
    }

    /// Screenshots have their own tool, and a favorite is a photo the user
    /// chose to keep. A photo with no date cannot be shown to be old.
    nonisolated static func isCandidate(_ asset: AssetSummary, cutoff: Date) -> Bool {
        guard !asset.isScreenshot, !asset.isFavorite, let date = asset.creationDate else { return false }
        return date <= cutoff
    }
}

/// What one Text Photos run does: where it stops, and whether it leaves
/// candidates for Scan More.
struct TextScanWindow: Equatable, Sendable {
    /// Candidates the run still has to analyze, after the ones an earlier run finished.
    let remaining: Int
    /// The index in the scan order at which the run stops: the whole list for a
    /// run that scans everything that is left.
    let stopIndex: Int
    /// True when the run ends as a partial scan and more candidates wait.
    let isPartial: Bool
}

/// The order and the windows of a Text Photos scan, kept pure so they can be
/// tested.
///
/// Candidates are scanned newest first, so a window is the part of the library
/// the user is most likely to care about. A checkpoint is tolerant of the order:
/// `ScanResume` reads the finished photos as a set (the first `cursor` ids of
/// the list the checkpoint saved), so a checkpoint saved in id order, or in a
/// list that has since gained and lost photos, still skips exactly the photos
/// it finished. Every run saves the list it scans with a cursor over that same
/// list, so "every id before the cursor is finished" holds for the order that
/// run used.
enum TextPhotoScan {
    nonisolated static let analyzePhase = "analyze"
    /// A finished window of a scan with more to scan. Restore shows it and
    /// Scan More continues it, where it resumes an `analyzePhase` checkpoint.
    nonisolated static let partialPhase = "partial"
    /// The age menu only filters the results. The scan always reads every photo
    /// at least `TextPhotoPolicy.scanAge` old, so its checkpoint does not depend
    /// on the age chosen: a stamp that did would be missed after the menu moved.
    nonisolated static let checkpointStamp = "scan"

    /// Newest first. The id settles equal dates, so every run scans the same list
    /// in the same order.
    nonisolated static func scanOrder(_ assets: [AssetSummary]) -> [AssetSummary] {
        assets.sorted { lhs, rhs in
            let left = lhs.creationDate ?? .distantPast
            let right = rhs.creationDate ?? .distantPast
            return left == right ? lhs.id < rhs.id : left > right
        }
    }

    /// Where a run over `candidateIds` stops, given the ids earlier runs finished.
    nonisolated static func window(candidateIds: [String], processed: Set<String>) -> TextScanWindow {
        let remaining = candidateIds.reduce(0) { processed.contains($1) ? $0 : $0 + 1 }
        let budget = ScanWindow.budget(remaining: remaining)
        return TextScanWindow(
            remaining: remaining,
            stopIndex: ScanWindow.cutIndex(in: candidateIds, skipping: processed, budget: budget),
            isPartial: budget != nil
        )
    }

    /// The ids a run analyzes, in order: every unfinished id before `stopIndex`.
    nonisolated static func windowIds(in candidateIds: [String], processed: Set<String>, stopIndex: Int) -> [String] {
        candidateIds.prefix(stopIndex).filter { !processed.contains($0) }
    }

    /// Progress through a windowed run, 0 to 1. A window of a large library
    /// would otherwise creep from 0 to a few percent of the whole.
    nonisolated static func windowProgress(cursor: Int, from start: Int, to stop: Int) -> Float {
        guard stop > start else { return 1 }
        return min(max(Float(cursor - start) / Float(stop - start), 0), 1)
    }

    /// A saved checkpoint that restore shows as a finished, partial scan and Scan
    /// More continues, not the run a killed app left behind. `scopeMatches`: it
    /// was saved under the full access its saved scan needs.
    nonisolated static func isContinuableWindow(phase: String, cursor: Int, listCount: Int, scopeMatches: Bool) -> Bool {
        phase == partialPhase && scopeMatches
            && ScanResume.isUsable(cursor: cursor, listCount: listCount) && cursor < listCount
    }

    /// Scan More starts only from a finished partial scan, with nothing running
    /// and nothing being deleted. The footer calls it every time it appears, so
    /// every other state ignores it.
    nonisolated static func canScanMore(
        hasMore: Bool, state: ScanState, isDeleting: Bool, isRunning: Bool, hasWindow: Bool
    ) -> Bool {
        hasMore && state == .completed && !isDeleting && !isRunning && hasWindow
    }
}

struct TextPhoto: Identifiable, Sendable {
    let id: String
    let asset: AssetSummary
    let characterCount: Int
}

@Observable
@MainActor
final class TextPhotosViewModel {
    /// Every text photo the scan found, at least `TextPhotoPolicy.scanAge` old.
    var photos: [TextPhoto] = [] {
        didSet { refreshVisible() }
    }
    var scanState: ScanState = .idle
    /// True when the scan on screen stopped at a window, with more of the library
    /// left to scan (`scanMore()`). The results are real, but partial. Only ever
    /// true while the scan is `.completed`.
    private(set) var hasMore = false
    /// Candidates the scan has covered, of `libraryTotal`. Meaningful while `hasMore`.
    private(set) var scannedCount = 0
    /// Every photo the scan reads: old enough, not a screenshot, not a favorite.
    private(set) var libraryTotal = 0
    /// Narrows the results without a new scan.
    var age: TextPhotoAge = .oneMonth {
        didSet { refreshVisible() }
    }
    /// Oldest first: the most out-of-date photos lead.
    var sortOrder: MediaSortOrder = .oldest {
        didSet { refreshVisible() }
    }
    static let sortOptions: [MediaSortOrder] = [.oldest, .newest, .largest]
    var errorMessage: String?
    var isDeleting = false
    var selectedIds: Set<String> = [] {
        didSet { SavedScanStore.saveSelection(selectedIds, name: Self.savedName) }
    }
    private(set) var deletedCount = 0
    private(set) var skippedAnalysisCount = 0
    /// Photos whose text recognition failed, so they could not be judged.
    private(set) var failedAnalysisCount = 0
    var missingImageNote: String? {
        guard skippedAnalysisCount > 0 else { return nil }
        return L10n.format("%lld photo had no local analysis image.", fallback: "%lld photos had no local analysis image.", skippedAnalysisCount)
    }

    var failedRecognitionNote: String? {
        guard failedAnalysisCount > 0 else { return nil }
        return L10n.format("%lld photo could not be analyzed.", fallback: "%lld photos could not be analyzed.", failedAnalysisCount)
    }

    /// The results for the chosen age, in the chosen order.
    private(set) var visiblePhotos: [TextPhoto] = []

    private let scanRunner = ScanRunner(name: "textPhotos")
    private var suppressCheckpointSaves = false
    private let photoService = PhotoLibraryService.shared
    private let visionService = VisionAnalysisService()
    /// Fixed for a scan's results, so the age choice compares against one moment.
    private var scanDate = Date()
    /// When the results on screen were scanned, if they came from a saved scan.
    private(set) var savedScanDate: Date?
    /// When the results were scanned. A re-save after a delete keeps it.
    private var scannedAt = Date.now
    static let savedName = "textPhotos"
    private static let progressUpdateInterval = 10
    private static let checkpointBatchSize = 100

    var swipeReviewRoute: SwipeSessionRoute {
        SwipeSessionRoute(filter: .customAssetIds(visiblePhotos.map(\.id)), deckKey: "textPhotos.\(age.rawValue)")
    }

    var selectedSize: Int64 {
        visiblePhotos.totalFileSize(selectedIds: selectedIds, idOf: \.id, sizeOf: { $0.asset.fileSize })
    }

    var allVisibleSelected: Bool {
        !visiblePhotos.isEmpty && visiblePhotos.allSatisfy { selectedIds.contains($0.id) }
    }

    /// The photos shown for `age`, in `sortOrder`. Pure, for tests.
    nonisolated static func visible(_ photos: [TextPhoto], age: TextPhotoAge, now: Date, order: MediaSortOrder) -> [TextPhoto] {
        let cutoff = age.cutoff(from: now)
        return order.sorted(photos.filter { ($0.asset.creationDate ?? .distantFuture) <= cutoff }, asset: \.asset)
    }

    private func refreshVisible() {
        visiblePhotos = Self.visible(photos, age: age, now: scanDate, order: sortOrder)
        // A pick the age filter hides must not be deleted unseen.
        selectedIds.formIntersection(visiblePhotos.map(\.id))
        if scanState == .completed {
            // A partial scan has not seen the whole library: its count would read
            // as a complete one. The scan that finishes the library records it.
            if !hasMore { ScanResults.record(.textPhotos, count: visiblePhotos.count) }
            saveScan()
        }
    }

    // MARK: - Live results

    /// What the results grid shows while the scan runs: a snapshot of `photos`,
    /// refreshed at most once a second. Binding the grid to `photos` or
    /// `visiblePhotos` would re-filter and re-sort the whole list every time
    /// a batch of matches lands.
    private(set) var livePhotos: [TextPhoto] = []
    @ObservationIgnored private var livePublishThrottle = CheckpointThrottle(minInterval: .seconds(1))
    @ObservationIgnored private var liveVersion = 0
    @ObservationIgnored private var liveCache: (version: Int, age: TextPhotoAge, order: MediaSortOrder, photos: [TextPhoto])?

    /// True while a scan runs, so the view can show results beside its status.
    var isScanning: Bool {
        if case .scanning = scanState { return true }
        return false
    }

    /// The running scan's progress, or nil when none runs.
    var scanProgress: Float? {
        if case .scanning(let progress) = scanState { return progress }
        return nil
    }

    /// Publishes the results found so far. Throttled unless `force`, and
    /// skipped when nothing was added since the last snapshot.
    private func publishLiveResults(force: Bool = false) {
        guard force || livePhotos.count != photos.count else { return }
        guard force || livePublishThrottle.shouldWrite() else { return }
        if force { livePublishThrottle.reset() }
        liveVersion += 1
        livePhotos = photos
    }

    private func clearLiveResults() {
        livePublishThrottle.reset()
        liveVersion += 1
        liveCache = nil
        if !livePhotos.isEmpty { livePhotos = [] }
    }

    /// The scan-time counterpart of `visiblePhotos`: the snapshot for `age`, in
    /// `sortOrder`. Reads `livePhotos` only, so matches found between two
    /// snapshots do not re-render, and the filter and sort run once per
    /// snapshot, not once per render.
    func liveVisiblePhotos() -> [TextPhoto] {
        if let cache = liveCache, cache.version == liveVersion,
           cache.age == age, cache.order == sortOrder {
            return cache.photos
        }
        let visible = Self.visible(livePhotos, age: age, now: scanDate, order: sortOrder)
        liveCache = (liveVersion, age, sortOrder, visible)
        return visible
    }

    // MARK: - Saved scan

    /// One saved result. The summary is read again from the library on restore.
    struct SavedPhoto: Codable, Sendable {
        let characterCount: Int
        /// A photo edited since the scan is not restored: its text may differ.
        let modified: Date?
    }

    struct SavedScan: Codable, Sendable {
        let scannedAt: Date
        let age: TextPhotoAge
        let photos: [String: SavedPhoto]
        /// True when the scan stopped at a window with more of the library left.
        /// Only its checkpoint says where to go on, so a restore that finds no
        /// such checkpoint must not show these results as the whole library. A
        /// scan of the whole library, and a file saved before windows existed,
        /// leave it nil.
        var isPartial: Bool? = nil
    }

    struct CheckpointPayload: Codable, Sendable {
        let candidateIds: [String]
        let cursor: Int
        let scanDate: Date
        let photos: [String: SavedPhoto]
        let skippedAnalysisCount: Int
        let failedAnalysisCount: Int
        let selectedIds: [String]
        var modificationDates: [Date?]? = nil
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    /// The list the last run scanned, in its order, and how many of its leading
    /// ids are finished. They stay after the run ends: while `hasMore`, they are
    /// what Scan More continues from, so it needs no disk.
    private var checkpointCandidateIds: [String] = []
    private var checkpointModificationDates: [Date?]?
    private var checkpointCursor = 0
    @ObservationIgnored private var checkpointThrottle = CheckpointThrottle()

    // At most one progress interval of matches. A cancel between updates must
    // persist these along with its cursor, even though they aren't visible yet.
    @ObservationIgnored private var unpublishedPhotos: [TextPhoto] = []

    func checkpointPayload() -> CheckpointPayload {
        var saved = Dictionary(
            photos.lazy.map { ($0.id, SavedPhoto(characterCount: $0.characterCount, modified: $0.asset.modificationDate)) },
            uniquingKeysWith: { first, _ in first }
        )
        for photo in unpublishedPhotos where saved[photo.id] == nil {
            saved[photo.id] = SavedPhoto(characterCount: photo.characterCount, modified: photo.asset.modificationDate)
        }
        return CheckpointPayload(
            candidateIds: checkpointCandidateIds,
            cursor: checkpointCursor,
            scanDate: scanDate,
            photos: saved,
            skippedAnalysisCount: skippedAnalysisCount,
            failedAnalysisCount: failedAnalysisCount,
            selectedIds: selectedIds.sorted(),
            modificationDates: checkpointModificationDates
        )
    }

    func restoreCheckpoint(_ saved: CheckpointPayload, summaries: [String: AssetSummary], reusableIds: Set<String>? = nil) {
        scanDate = saved.scanDate
        skippedAnalysisCount = saved.skippedAnalysisCount
        failedAnalysisCount = saved.failedAnalysisCount
        photos = saved.photos.compactMap { id, match in
            guard reusableIds?.contains(id) ?? true, let asset = summaries[id],
                  SavedScanStore.sameModification(match.modified, asset.modificationDate) else { return nil }
            return TextPhoto(id: id, asset: asset, characterCount: match.characterCount)
        }
        selectedIds = Set(saved.selectedIds).intersection(photos.map(\.id))
    }

    func beginCheckpoint(candidateIds: [String], cursor: Int, modificationDates: [Date?]? = nil) {
        checkpointCandidateIds = candidateIds
        checkpointModificationDates = modificationDates
        checkpointCursor = cursor
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = SavedScanStore.currentScanScope()
    }

    private func saveCheckpoint(token: Int, progress: Float? = nil, phase: String = TextPhotoScan.analyzePhase) {
        guard !suppressCheckpointSaves, !Task.isCancelled, scanRunner.isCurrent(token), SavedScanStore.canPersistScan(), let runID = checkpointRunID,
              let startedAt = checkpointStartedAt, let scope = checkpointScope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(), name: Self.savedName, stamp: TextPhotoScan.checkpointStamp,
            phase: phase, cursor: checkpointCursor,
            processedCount: checkpointCursor, totalCount: checkpointCandidateIds.count,
            progress: progress ?? Float(checkpointCursor) / Float(max(checkpointCandidateIds.count, 1)),
            libraryEpoch: ScanResults.epoch, scope: scope, runID: runID, startedAt: startedAt
        )
    }

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        let saved = Dictionary(
            photos.map { ($0.id, SavedPhoto(characterCount: $0.characterCount, modified: $0.asset.modificationDate)) },
            uniquingKeysWith: { first, _ in first }
        )
        SavedScanStore.save(
            SavedScan(scannedAt: scannedAt, age: age, photos: saved, isPartial: hasMore ? true : nil),
            name: Self.savedName
        )
        savedScanIsPartial = hasMore
    }

    /// True when the saved scan on disk is a partial one, whose checkpoint is
    /// what continues it. Discarding that checkpoint must empty the saved scan
    /// too: without the checkpoint, the next launch would show a partial scan as
    /// if it were the whole library.
    @ObservationIgnored private var savedScanIsPartial = false

    /// Also what Start Over on the Cleanup home runs for a scan still in flight
    /// (`PartialScanDiscard`), where no screen is left to do it.
    func discardSavedPartialScan() {
        guard savedScanIsPartial else { return }
        savedScanIsPartial = false
        guard SavedScanStore.canTrustLibrary() else { return }
        SavedScanStore.save(SavedScan(scannedAt: scannedAt, age: age, photos: [:]), name: Self.savedName)
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do photos the tool now excludes (a new
    /// favorite) and picks that are no longer listed.
    func restoreSavedScan(
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        guard scanState == .idle, photos.isEmpty else { return }
        // The window a finished partial scan stopped at, when that is the checkpoint.
        var window: CheckpointPayload?
        // The header says what kind of checkpoint this is without reading its
        // payload (every result of the scan, plus the whole candidate list).
        if let header = await SavedScanStore.loadCheckpointHeader(
            name: Self.savedName, stamp: TextPhotoScan.checkpointStamp
        ) {
            guard scanState == .idle, photos.isEmpty else { return }
            // A saved scan is trusted only with full access, so the window must have
            // been scanned with full access too. Only a checkpoint that can still
            // be such a window needs its payload: the list and cursor to go on from.
            if SavedScanStore.canTrustLibrary(), header.phase == TextPhotoScan.partialPhase, header.scope == .full {
                let checkpoint = await SavedScanStore.loadCheckpoint(
                    CheckpointPayload.self, name: Self.savedName, stamp: TextPhotoScan.checkpointStamp
                )
                guard scanState == .idle, photos.isEmpty else { return }
                if let checkpoint {
                    if TextPhotoScan.isContinuableWindow(
                        phase: checkpoint.phase, cursor: checkpoint.payload.cursor,
                        listCount: checkpoint.payload.candidateIds.count,
                        scopeMatches: checkpoint.scope == .full
                    ) {
                        // Not a run to resume: its results are saved, and Scan More goes on.
                        window = checkpoint.payload
                    } else if scanRunner.mayAutoResume {
                        startScan()
                        return
                    }
                }
            } else if scanRunner.mayAutoResume {
                startScan()
                return
            }
        }
        guard scanState == .idle, photos.isEmpty, SavedScanStore.canTrustLibrary(),
              let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName) else { return }
        // A partial scan whose window could not be restored: the system ended
        // the runs that went on from it (`ScanInterruptionGuard`), so its
        // checkpoint is an interrupted run now, which holds what the last window
        // found. Shown as it is, these results would look like the whole library
        // with no way to go on, and would record a badge count. The start screen
        // stays, and Start Analysis resumes the checkpoint. A finished scan of
        // the whole library still shows.
        if saved.payload.isPartial == true, window == nil { return }
        let epoch = ScanResults.epoch
        let summaries = await loadSummaries(Array(saved.payload.photos.keys))
        let picks = await SavedScanStore.selection(name: Self.savedName)
        // The user left, or started a scan meanwhile: that wins.
        guard !Task.isCancelled, scanState == .idle, photos.isEmpty else { return }
        let now = Date()
        let cutoff = TextPhotoPolicy.scanAge.cutoff(from: now)
        let restored = saved.payload.photos.compactMap { id, photo -> TextPhoto? in
            guard let asset = summaries[id], SavedScanStore.sameModification(photo.modified, asset.modificationDate),
                  TextPhotoPolicy.isCandidate(asset, cutoff: cutoff) else { return nil }
            return TextPhoto(id: id, asset: asset, characterCount: photo.characterCount)
        }
        // A partial scan with no match yet still shows, with its way to scan more.
        guard !restored.isEmpty || window != nil else { return }
        // Ages compare against today: the photos kept aging since the scan.
        scanDate = now
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        age = saved.payload.age
        // Before the results are set: a partial scan must not record a badge count.
        if let window { restoreWindow(window) }
        scanState = .completed
        photos = restored
        selectedIds = picks.intersection(visiblePhotos.map(\.id))
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    /// Where a partial scan stopped, from its checkpoint: what Scan More goes on
    /// from. The results come from the saved scan, which is fresher.
    func restoreWindow(_ saved: CheckpointPayload) {
        checkpointCandidateIds = saved.candidateIds
        checkpointModificationDates = saved.modificationDates
        checkpointScope = .full // Only a full-access saved window can be restored from disk.
        checkpointCursor = saved.cursor
        skippedAnalysisCount = saved.skippedAnalysisCount
        failedAnalysisCount = saved.failedAnalysisCount
        hasMore = true
        scannedCount = saved.cursor
        libraryTotal = saved.candidateIds.count
        verifiedEpoch = ScanResults.epoch
    }

    func startScan() {
        suppressCheckpointSaves = false
        scanRunner.start { [weak self] token in
            guard let self else { return }
            await self.scan(token: token)
        }
    }

    /// The list and cursor Scan More goes on from, while a partial scan is on screen.
    private var windowResume: (candidateIds: [String], cursor: Int)? {
        guard hasMore, !checkpointCandidateIds.isEmpty,
              ScanResume.isUsable(cursor: checkpointCursor, listCount: checkpointCandidateIds.count) else { return nil }
        return (checkpointCandidateIds, checkpointCursor)
    }

    /// Asked for while the run that produced the results was still ending.
    @ObservationIgnored private var scanMoreRequested = false
    /// The library change counter the results were last checked against.
    @ObservationIgnored private var verifiedEpoch = 0

    /// Whether the footer may start Scan More by itself when it appears. After
    /// runs the system ended, only the button starts one (`ScanInterruptionGuard`).
    var allowsAutomaticScanMore: Bool { scanRunner.mayAutoResume }

    /// Scans the next window of the partial scan on screen, keeping its results
    /// and picks. The footer calls it each time it appears, and a scroll can make
    /// it appear twice, so it does nothing unless it can start: not while a scan
    /// runs, not during a delete, and not once the scan is complete.
    func scanMore() {
        if scanRunner.isRunning, hasMore, scanState == .completed {
            // The window just ended and its run is still finishing. The footer
            // appears once; remember the request instead of dropping it.
            scanMoreRequested = true
            return
        }
        guard TextPhotoScan.canScanMore(
            hasMore: hasMore, state: scanState, isDeleting: isDeleting,
            isRunning: scanRunner.isRunning, hasWindow: windowResume != nil
        ) else { return }
        suppressCheckpointSaves = false
        scanRunner.start { [weak self] token in
            guard let self else { return }
            await self.scan(token: token, continuing: true)
        }
    }

    /// True while a run is in flight, until its task has fully ended.
    var isScanTaskActive: Bool { scanRunner.isRunning }

    /// Pause and resume, for the scan screen's button.
    var isScanPaused: Bool { scanRunner.isPaused }

    func toggleScanPause() {
        scanRunner.togglePause()
    }

    func cancelScan(persistCheckpoint: Bool = true) {
        guard let token = scanRunner.currentToken else { return }
        suppressCheckpointSaves = !persistCheckpoint
        if persistCheckpoint { saveCheckpoint(token: token) }
        let cancelled = scanRunner.cancel()
        // Start Over drops the checkpoint a partial scan continues from.
        if cancelled, !persistCheckpoint { discardSavedPartialScan() }
        if cancelled, case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    /// "New Scan" in the results menu: back to the start screen. A partial
    /// scan's checkpoint would make the next scan a continuation, so it goes.
    func discardForNewScan() {
        if hasMore {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
            discardSavedPartialScan()
        }
        hasMore = false
        scanState = .idle
    }

    func beginScan() {
        checkpointRunID = nil
        unpublishedPhotos.removeAll(keepingCapacity: true)
        scanDate = Date()
        errorMessage = nil
        hasMore = false
        scannedCount = 0
        libraryTotal = 0
        scanMoreRequested = false
        scanState = .scanning(0)
        photos = []
        clearLiveResults()
        selectedIds.removeAll()
        skippedAnalysisCount = 0
        failedAnalysisCount = 0
        deletedCount = 0
        pendingPrune = false
    }

    /// Starts the next window of the partial scan on screen. Unlike `beginScan`
    /// it keeps the results, the picks and the notes, and shows them at once: the
    /// same list goes on growing, and the screen does not blink to a progress
    /// view or lose its scroll position.
    func beginContinuation() {
        checkpointRunID = nil
        unpublishedPhotos.removeAll(keepingCapacity: true)
        errorMessage = nil
        hasMore = false
        scanMoreRequested = false
        scanState = .scanning(0)
        publishLiveResults(force: true)
    }

    /// Ends a run as a finished scan: its results published, and select, delete
    /// and swipe available. `partial` leaves candidates for Scan More.
    func finishRun(partial: Bool, scanned: Int, total: Int) {
        scanState = .scanning(1.0)
        scannedAt = .now
        savedScanDate = nil
        publishMatches()
        // Before `.completed`, so a list change from here on cannot publish a
        // badge count for a scan that did not cover the library.
        hasMore = partial
        scannedCount = partial ? scanned : total
        libraryTotal = total
        scanMoreRequested = false
        scanState = .completed
        clearLiveResults()
        saveScan()
    }

    /// Update the two independent result notes; only successfully recognized,
    /// text-heavy photos belong in the result list.
    func recordAnalysis(_ amount: TextAmount?, for asset: AssetSummary) -> TextPhoto? {
        guard let amount else {
            skippedAnalysisCount += 1
            return nil
        }
        guard amount.succeeded else {
            failedAnalysisCount += 1
            return nil
        }
        guard TextPhotoPolicy.isTextHeavy(amount) else { return nil }
        return TextPhoto(id: asset.id, asset: asset, characterCount: amount.characterCount)
    }

    func finishCandidate(_ amount: TextAmount?, for asset: AssetSummary, cursor: Int, total: Int,
                         publish: (Float) -> Void, checkpoint: (Float) -> Void) {
        if let match = recordAnalysis(amount, for: asset) { unpublishedPhotos.append(match) }
        checkpointCursor = cursor
        let progress = Float(cursor) / Float(max(total, 1))
        if cursor.isMultiple(of: Self.progressUpdateInterval) {
            publishMatches()
            publishLiveResults()
            publish(progress)
        }
        if cursor.isMultiple(of: Self.checkpointBatchSize) { checkpoint(progress) }
    }

    private func publishMatches() {
        // A run resumed from a checkpoint saved before it passed the photos an
        // earlier window had finished (new photos at the front of its list)
        // analyzes some of them again. Their results are already on screen.
        if unpublishedPhotos.isEmpty {
            photos.append(contentsOf: unpublishedPhotos)
        } else {
            let known = Set(photos.lazy.map(\.id))
            photos.append(contentsOf: unpublishedPhotos.filter { !known.contains($0.id) })
        }
        unpublishedPhotos.removeAll(keepingCapacity: true)
    }

    /// One run of the scan. A fresh run (`continuing` false) resumes the
    /// checkpoint on disk, if there is one. Scan More (`continuing`) goes on from
    /// the partial scan on screen, in memory, so it keeps the results and the
    /// picks and does not depend on the disk.
    ///
    /// A run analyzes every candidate no earlier run finished, newest first. When
    /// more than `ScanWindow.minimumRemaining` are left it analyzes only the
    /// first `ScanWindow.windowSize` of them, and ends as a partial scan.
    func scan(token: Int, continuing: Bool = false) async {
        guard scanRunner.isCurrent(token) else { return }
        PartialScanDiscard.register(.textPhotos) { [weak self] in self?.discardSavedPartialScan() }
        // Captured before any await, so a library change during the scan drops
        // this run's count instead of publishing a pre-change one.
        let scanStart = ScanResults.captureStart(for: .textPhotos)
        // Read before the run begins: it replaces the list and the cursor.
        let carried = continuing ? windowResume : nil
        // The results a continuation keeps were last checked when the window
        // before it ended, so a library change between the windows counts too.
        let scanEpoch = carried == nil ? scanStart.epoch : min(verifiedEpoch, scanStart.epoch)
        if carried != nil { beginContinuation() } else { beginScan() }

        let cutoff = TextPhotoPolicy.scanAge.cutoff(from: scanDate)
        // PhotoKit narrows the fetch; the policy check is the same rule, kept as a guard.
        let fetched = await photoService.fetchTextPhotoCandidates(takenOnOrBefore: cutoff)
        let candidates = TextPhotoScan.scanOrder(fetched.filter { TextPhotoPolicy.isCandidate($0, cutoff: cutoff) })
        let candidateIds = candidates.map(\.id)
        let total = candidates.count

        // Reuse a processed candidate only when the current asset still has
        // the saved version. Use the candidate summaries we already fetched.
        func currentSummaries() -> [String: AssetSummary] {
            Dictionary(candidates.lazy.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        }
        let processedIds: Set<String>
        if let carried {
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            let summaries = currentSummaries()
            let scope = SavedScanStore.currentScanScope()
            if checkpointScope == scope, scope != nil {
                processedIds = ScanResume.reusableIds(
                    in: carried.candidateIds, cursor: carried.cursor, modificationDates: checkpointModificationDates,
                    current: summaries
                ) {
                    Dictionary(photos.lazy.map { ($0.id, $0.asset.modificationDate) }, uniquingKeysWith: { first, _ in first })
                }
            } else {
                processedIds = []
            }
            let reusableResults = photos.filter { result in
                guard processedIds.contains(result.id), let asset = summaries[result.id] else { return false }
                return SavedScanStore.sameModification(result.asset.modificationDate, asset.modificationDate)
            }
            if reusableResults.count != photos.count {
                photos = reusableResults
                selectedIds.formIntersection(reusableResults.map(\.id))
                publishLiveResults(force: true)
            }
        } else {
            let checkpoint = await SavedScanStore.loadCheckpoint(
                CheckpointPayload.self, name: Self.savedName, stamp: TextPhotoScan.checkpointStamp
            )
            // Start Over may cancel while PhotoKit or checkpoint storage is
            // suspended. Do not create a new run after cancellation, because its
            // timestamp could be newer than the checkpoint tombstone.
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            if let saved = checkpoint, saved.scope == SavedScanStore.currentScanScope(),
               ScanResume.isUsable(cursor: saved.payload.cursor, listCount: saved.payload.candidateIds.count) {
                let resume = saved.payload
                let summaries = currentSummaries()
                processedIds = ScanResume.reusableIds(
                    in: resume.candidateIds, cursor: resume.cursor, modificationDates: resume.modificationDates,
                    current: summaries, legacyResultDates: { resume.photos.mapValues(\.modified) }
                )
                restoreCheckpoint(resume, summaries: summaries, reusableIds: processedIds)
                // What the earlier run found shows at once, not a second later.
                publishLiveResults(force: true)
            } else {
                processedIds = []
            }
        }

        let startCursor = ScanResume.leadingProcessedCount(in: candidateIds, processed: processedIds)
        let window = TextPhotoScan.window(candidateIds: candidateIds, processed: processedIds)
        // Only this window's photos are fetched, not the whole library's.
        let phById = photoService.phAssetsById(
            TextPhotoScan.windowIds(in: candidateIds, processed: processedIds, stopIndex: window.stopIndex)
        )

        // A cancellation during the restore above keeps the old durable
        // checkpoint. A new writer starts only after its results are ready.
        beginCheckpoint(candidateIds: candidateIds, cursor: startCursor, modificationDates: candidates.map(\.modificationDate))
        checkpointThrottle.reset()
        saveCheckpoint(token: token, progress: Float(checkpointCursor) / Float(max(total, 1)))

        for (index, photo) in candidates.enumerated() where index >= checkpointCursor && index < window.stopIndex {
            if Task.isCancelled { return }
            if index % 20 == 0 { await Task.yield() }

            // Finished by the run this one resumes: its result, or its skip,
            // is already counted.
            if processedIds.contains(photo.id) {
                checkpointCursor = index + 1
                continue
            }

            // Waits while the user has paused the scan, and slows or waits as the
            // device's heat, battery and memory require.
            await scanRunner.pace()
            if Task.isCancelled { return }

            // 1024 pt: small print on a page or a ticket is unreadable at 512.
            var amount: TextAmount?
            if let phAsset = phById[photo.id],
               let image = await photoService.loadAnalysisImage(for: phAsset, targetSize: CGSize(width: 1024, height: 1024))?.cgImage {
                amount = await visionService.analyzeText(image: image)
            }
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            finishCandidate(amount, for: photo, cursor: index + 1, total: total) { progress in
                // A window shows its own progress, not a sliver of the library's.
                let shown = window.isPartial
                    ? TextPhotoScan.windowProgress(cursor: index + 1, from: startCursor, to: window.stopIndex)
                    : progress
                scanRunner.update(token, progress: shown) { self.scanState = .scanning(shown) }
            } checkpoint: { progress in
                if checkpointThrottle.shouldWrite() { saveCheckpoint(token: token, progress: progress) }
            }
        }

        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        // The library changed while this scan ran, which on an iCloud library
        // is nearly always. Each result describes one photo, so keep the ones
        // whose photo still exists and was not edited.
        let checkedEpoch = ScanResults.epoch
        if scanEpoch != checkedEpoch {
            publishMatches()
            let summaries = await SavedScanStore.summaries(for: photos.map(\.id))
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            photos = ScanResume.keepingUnchanged(
                photos, id: \.id, modified: { $0.asset.modificationDate },
                current: { (summaries[$0] != nil, summaries[$0]?.modificationDate) }
            )
        }
        verifiedEpoch = checkedEpoch
        // Publishing this batch completes the scan; it is not a separate live-list edit.
        finishRun(partial: window.isPartial, scanned: checkpointCursor, total: total)
        if pendingPrune {
            pendingPrune = false
            await pruneDeleted()
        }
        if window.isPartial {
            // Kept, with the cursor over what this window covered, so a launch
            // that finds it shows these results and Scan More goes on from it.
            saveCheckpoint(
                token: token, progress: Float(checkpointCursor) / Float(max(total, 1)),
                phase: TextPhotoScan.partialPhase
            )
        } else if checkpointScope == .limited {
            saveCheckpoint(token: token, progress: 1)
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        // A partial scan records no badge count: it did not see the whole library.
        // The run that finishes the library records its count, as a full scan does.
        if !window.isPartial { ScanResults.record(count: visiblePhotos.count, from: scanStart) }
        // The footer appeared while this run was still ending. Its run is over
        // by the time this task runs.
        if window.isPartial, scanMoreRequested {
            scanMoreRequested = false
            Task { @MainActor [weak self] in self?.scanMore() }
        }
    }

    /// A library change that lands mid-scan is applied when the scan ends.
    private var pendingPrune = false

    /// Drops results deleted elsewhere (Swipe Review, the Photos app).
    func pruneDeleted(
        vanishedIds: @MainActor (Set<String>) async -> Set<String> = { await CleanupDeletion.vanishedIds(among: $0) }
    ) async {
        if case .scanning = scanState {
            pendingPrune = true
            return
        }
        guard scanState == .completed, !photos.isEmpty, !isDeleting else { return }
        // Empty when the library cannot be read, so results never vanish
        // because access changed.
        let goneIds = await vanishedIds(Set(photos.map(\.id)))
        guard !goneIds.isEmpty, scanState == .completed, !isDeleting else { return }
        photos.removeAll { goneIds.contains($0.id) }
    }

    func toggleSelection(_ id: String) {
        // The list is still growing: selecting waits for the end of the scan.
        guard !isScanning else { return }
        selectedIds.toggle(id)
    }

    func selectAll() {
        guard !isScanning else { return }
        selectedIds.formUnion(visiblePhotos.map(\.id))
    }

    func deselectAll() {
        selectedIds.removeAll()
    }

    func deleteSelected() async {
        guard !isScanning else { return }
        deletedCount = 0
        let requested = selectedIds
        guard !requested.isEmpty, !isDeleting else { return }
        await delete(requested)
    }

    func delete(assetId: String) async -> Bool {
        // No delete from a still-growing scan; the photo stays.
        guard !isScanning else { return false }
        guard !isDeleting else { return !photos.contains { $0.id == assetId } }
        await delete([assetId])
        return !photos.contains { $0.id == assetId }
    }

    private func delete(_ ids: Set<String>) async {
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Sizes captured before the await: the assets are gone afterwards.
        let sizeById = photos.reduce(into: [String: Int64]()) { $0[$1.id] = $1.asset.fileSize }
        let outcome = await CleanupDeletion.delete(
            requestedIds: ids,
            kind: .textPhotos,
            sizeById: sizeById,
            apply: { deletedIds in
                photos.removeAll { deletedIds.contains($0.id) }
                selectedIds.subtract(deletedIds)
            },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }
}
