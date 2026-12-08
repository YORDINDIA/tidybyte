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
            ScanResults.record(.textPhotos, count: visiblePhotos.count)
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
    }

    struct CheckpointPayload: Codable, Sendable {
        let candidateIds: [String]
        let cursor: Int
        let scanDate: Date
        let photos: [String: SavedPhoto]
        let skippedAnalysisCount: Int
        let failedAnalysisCount: Int
        let selectedIds: [String]
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    /// The age the scan started with. The age menu works during a scan now, and
    /// a checkpoint is found again only under the stamp it was saved with.
    private var checkpointStamp = ""
    private var checkpointCandidateIds: [String] = []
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
            selectedIds: selectedIds.sorted()
        )
    }

    func restoreCheckpoint(_ saved: CheckpointPayload, summaries: [String: AssetSummary]) {
        scanDate = saved.scanDate
        skippedAnalysisCount = saved.skippedAnalysisCount
        failedAnalysisCount = saved.failedAnalysisCount
        photos = saved.photos.compactMap { id, match in
            guard let asset = summaries[id], SavedScanStore.sameModification(match.modified, asset.modificationDate) else { return nil }
            return TextPhoto(id: id, asset: asset, characterCount: match.characterCount)
        }
        selectedIds = Set(saved.selectedIds).intersection(photos.map(\.id))
    }

    func beginCheckpoint(candidateIds: [String], cursor: Int) {
        checkpointCandidateIds = candidateIds
        checkpointCursor = cursor
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = SavedScanStore.currentScanScope()
        checkpointStamp = age.rawValue
    }

    private func saveCheckpoint(token: Int, progress: Float? = nil) {
        guard !suppressCheckpointSaves, !Task.isCancelled, scanRunner.isCurrent(token), SavedScanStore.canPersistScan(), let runID = checkpointRunID,
              let startedAt = checkpointStartedAt, let scope = checkpointScope,
              SavedScanStore.currentScanScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(), name: Self.savedName, stamp: checkpointStamp,
            phase: "analyze", cursor: checkpointCursor,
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
        SavedScanStore.save(SavedScan(scannedAt: scannedAt, age: age, photos: saved), name: Self.savedName)
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do photos the tool now excludes (a new
    /// favorite) and picks that are no longer listed.
    func restoreSavedScan(
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        guard scanState == .idle, photos.isEmpty else { return }
        if scanRunner.mayAutoResume, await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: age.rawValue
        ) != nil {
            guard scanState == .idle, photos.isEmpty else { return }
            startScan()
            return
        }
        guard scanState == .idle, photos.isEmpty, SavedScanStore.canTrustLibrary(),
              let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName) else { return }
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
        guard !restored.isEmpty else { return }
        // Ages compare against today: the photos kept aging since the scan.
        scanDate = now
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        age = saved.payload.age
        scanState = .completed
        photos = restored
        selectedIds = picks.intersection(visiblePhotos.map(\.id))
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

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
        guard let token = scanRunner.currentToken else { return }
        suppressCheckpointSaves = !persistCheckpoint
        if persistCheckpoint { saveCheckpoint(token: token) }
        if scanRunner.cancel(), case .scanning = scanState {
            scanState = .idle
            clearLiveResults()
        }
    }

    func beginScan() {
        checkpointRunID = nil
        unpublishedPhotos.removeAll(keepingCapacity: true)
        scanDate = Date()
        errorMessage = nil
        scanState = .scanning(0)
        photos = []
        clearLiveResults()
        selectedIds.removeAll()
        skippedAnalysisCount = 0
        failedAnalysisCount = 0
        deletedCount = 0
        pendingPrune = false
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
        photos.append(contentsOf: unpublishedPhotos)
        unpublishedPhotos.removeAll(keepingCapacity: true)
    }

    func scan(token: Int) async {
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await, so a library change during the scan drops
        // this run's count instead of publishing a pre-change one.
        let scanStart = ScanResults.captureStart(for: .textPhotos)
        let scanEpoch = scanStart.epoch
        beginScan()

        let cutoff = TextPhotoPolicy.scanAge.cutoff(from: scanDate)
        // PhotoKit narrows the fetch; the policy check is the same rule, kept as a guard.
        let candidates = await photoService.fetchTextPhotoCandidates(takenOnOrBefore: cutoff)
            .filter { TextPhotoPolicy.isCandidate($0, cutoff: cutoff) }
            .sorted { $0.id < $1.id }
        let total = candidates.count
        let phById = photoService.phAssetsById(candidates.map(\.id))

        let checkpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: age.rawValue
        )
        // Start Over may cancel while PhotoKit or checkpoint storage is
        // suspended. Do not create a new run after cancellation, because its
        // timestamp could be newer than the checkpoint tombstone.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let candidateIds = candidates.map(\.id)
        // A checkpoint stays usable after photos were added or removed, or the
        // age cutoff moved: it finished the first `cursor` ids of its own
        // list, and only the rest is scanned again.
        let resume = checkpoint.flatMap { saved in
            saved.scope == SavedScanStore.currentScanScope()
                && ScanResume.isUsable(cursor: saved.payload.cursor, listCount: saved.payload.candidateIds.count)
                ? saved.payload : nil
        }
        let processedIds = resume.map { ScanResume.processedIds(in: $0.candidateIds, cursor: $0.cursor) } ?? []
        if let resume {
            let summaries = await SavedScanStore.summaries(for: Array(resume.photos.keys))
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            restoreCheckpoint(resume, summaries: summaries)
            // What the earlier run found shows at once, not a second later.
            publishLiveResults(force: true)
        }
        // A cancellation during the restore above keeps the old durable
        // checkpoint. A new writer starts only after its results are ready.
        beginCheckpoint(
            candidateIds: candidateIds,
            cursor: ScanResume.leadingProcessedCount(in: candidateIds, processed: processedIds)
        )
        checkpointThrottle.reset()
        saveCheckpoint(token: token, progress: Float(checkpointCursor) / Float(max(total, 1)))

        for (index, photo) in candidates.enumerated() where index >= checkpointCursor {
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
                scanRunner.update(token, progress: progress) { self.scanState = .scanning(progress) }
            } checkpoint: { progress in
                if checkpointThrottle.shouldWrite() { saveCheckpoint(token: token, progress: progress) }
            }
        }

        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        // The library changed while this scan ran, which on an iCloud library
        // is nearly always. Each result describes one photo, so keep the ones
        // whose photo still exists and was not edited.
        if scanEpoch != ScanResults.epoch {
            publishMatches()
            let summaries = await SavedScanStore.summaries(for: photos.map(\.id))
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            photos = ScanResume.keepingUnchanged(
                photos, id: \.id, modified: { $0.asset.modificationDate },
                current: { (summaries[$0] != nil, summaries[$0]?.modificationDate) }
            )
        }
        scanState = .scanning(1.0)
        scannedAt = .now
        savedScanDate = nil
        // Publishing this batch completes the scan; it is not a separate live-list edit.
        publishMatches()
        scanState = .completed
        clearLiveResults()
        saveScan()
        if pendingPrune {
            pendingPrune = false
            await pruneDeleted()
        }
        if checkpointScope == .limited {
            saveCheckpoint(token: token, progress: 1)
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        ScanResults.record(count: visiblePhotos.count, from: scanStart)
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
