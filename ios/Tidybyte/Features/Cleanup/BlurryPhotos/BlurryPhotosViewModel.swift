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

@Observable
@MainActor
final class BlurryPhotosViewModel {
    var analyzedPhotos: [AnalyzedPhoto] = [] {
        didSet {
            filterCache = nil
            if scanState == .completed {
                ScanResults.record(.blurry, count: analyzedPhotos.count)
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

    func scan(token: Int) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch, and this run's result must then be dropped rather than
        // published as a pre-change count.
        let scanStart = ScanResults.captureStart(for: .blurry)
        let scanEpoch = scanStart.epoch
        let savedCheckpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
        )
        scanState = .scanning(0)
        analyzedPhotos = []
        clearLiveResults()
        // D-02: stale selections from a previous scan must not persist across
        // rescans (all tabs — mirrors SmartCategoriesViewModel.scan()).
        selectedIds.removeAll()
        skippedScreenshotCount = 0
        skippedAnalysisCount = 0
        skippedSmudgeCount = 0
        supportsLensSmudge = await visionService.supportsLensSmudge()
        deletedCount = 0
        pendingPrune = false

        let allPhotos = await photoService.fetchAllPhotos().sorted { $0.id < $1.id }
        let total = allPhotos.count
        // One batched PhotoKit resolve for the whole scan — the per-image
        // loaders below would otherwise do one identifier lookup per photo
        // (plus a second for every iCloud fallback).
        let phById = photoService.phAssetsById(allPhotos.map(\.id))

        // Start Over may cancel while PhotoKit is fetching. Do not create a
        // new run after cancellation, because its timestamp would be newer
        // than the checkpoint tombstone and could recreate the cleared file.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let assetIds = allPhotos.map(\.id)
        // A checkpoint stays usable after photos were added, removed or the
        // library changed since it was written: what it finished is the first
        // `cursor` ids of its own list, and only the rest is scanned again.
        let resume = savedCheckpoint.flatMap { checkpoint in
            checkpoint.scope == SavedScanStore.currentScanScope()
                && checkpoint.payload.cursor <= checkpoint.payload.assetIds.count
                ? checkpoint.payload : nil
        }
        let processedIds: Set<String> = resume.map { Set($0.assetIds.prefix($0.cursor)) } ?? []
        // Every photo before the cursor is done, so the cursor starts after
        // the leading photos that were already scanned.
        var resumeIndex = 0
        while resumeIndex < allPhotos.count, processedIds.contains(allPhotos[resumeIndex].id) {
            resumeIndex += 1
        }
        checkpointAssetIds = assetIds
        checkpointCursor = resumeIndex
        lastCheckpointAt = nil
        checkpointRunID = UUID()
        checkpointStartedAt = .now
        checkpointScope = SavedScanStore.currentScanScope()
        if let resume {
            let summaries = await SavedScanStore.summaries(for: resume.photos.map(\.id))
            analyzedPhotos = resume.photos.compactMap { photo in
                guard let asset = summaries[photo.id],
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

        for (index, photo) in allPhotos.enumerated() where index >= checkpointCursor {
            // A cancelled scan leaves the state alone: `cancelScan()` already
            // moved the UI to `.idle`, and writing it here would stomp a scan
            // the user restarted while this one was unwinding (C1/C2).
            if Task.isCancelled { return }
            // Yield periodically to reduce memory pressure and allow UI updates
            if index % 20 == 0 {
                await Task.yield()
            }

            // Finished by the run this one resumes: its result, or its skip, is
            // already counted.
            if processedIds.contains(photo.id) {
                checkpointCursor = index + 1
                if (index + 1) % Self.progressUpdateInterval == 0 {
                    updateProgress(token: token, processedCount: index + 1, total: total)
                }
                continue
            }

            // D-04: screenshots are handled by the dedicated Screenshots tool;
            // Portrait-mode depth blur is intentional; Live Photos stay
            // eligible (see `shouldAnalyze`).
            guard Self.shouldAnalyze(photo) else {
                if photo.isScreenshot { skippedScreenshotCount += 1 }
                checkpointCursor = index + 1
                if (index + 1) % Self.progressUpdateInterval == 0 {
                    updateProgress(token: token, processedCount: index + 1, total: total)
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
                    updateProgress(token: token, processedCount: index + 1, total: total)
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
                updateProgress(token: token, processedCount: index + 1, total: total)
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
        scanState = .scanning(1.0)
        scanState = .completed
        clearLiveResults()
        scannedAt = .now
        scanStamp = sensitivity.rawValue
        savedScanDate = nil
        saveScan()
        if checkpointScope == .limited {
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
        ScanResults.record(count: analyzedPhotos.count, from: scanStart)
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
    }

    private struct CheckpointPayload: Codable, Sendable {
        let assetIds: [String]
        let cursor: Int
        let photos: [SavedPhoto]
        let supportsLensSmudge: Bool
        let skippedScreenshotCount: Int
        let skippedAnalysisCount: Int
        let skippedSmudgeCount: Int
        let selectedIds: [String]
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    private var checkpointAssetIds: [String] = []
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
            selectedIds: selectedIds.sorted()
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
            phase: "analyze", cursor: checkpointCursor,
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
        let scan = SavedScan(scannedAt: scannedAt, photos: photos, supportsLensSmudge: supportsLensSmudge,
                             skippedScreenshotCount: skippedScreenshotCount,
                             skippedAnalysisCount: skippedAnalysisCount, skippedSmudgeCount: skippedSmudgeCount)
        // The sensitivity of the scan on screen, not today's setting.
        SavedScanStore.save(scan, name: Self.savedName, stamp: scanStamp)
    }

    /// Shows the last saved scan when nothing is on screen. Photos deleted or
    /// edited since drop out, and so do picks that are no longer listed.
    func restoreSavedScan() async {
        guard scanState == .idle, analyzedPhotos.isEmpty else { return }
        if scanRunner.mayAutoResume, await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self, name: Self.savedName, stamp: sensitivity.rawValue
        ) != nil {
            guard scanState == .idle, analyzedPhotos.isEmpty else { return }
            startScan()
            return
        }
        guard scanState == .idle, analyzedPhotos.isEmpty, SavedScanStore.canTrustLibrary() else { return }
        let stamp = sensitivity.rawValue
        guard let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName, stamp: stamp) else { return }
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
