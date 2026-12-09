import CryptoKit
import Photos
import SwiftUI
import Vision

/// Per-photo quality signals computed once during the scan (reusing the CGImage
/// already decoded for the Vision feature print) and carried on the group so the
/// keeper recommendation, the "why" badge, and the per-thumbnail chips can all be
/// derived without re-analyzing images.
struct AssetQuality: Sendable, Hashable, Codable {
    let assetId: String
    let sharpness: Float        // 1 - blurScore; higher = sharper
    let luminance: Float        // 0...1 mean luminance
    let isTooDark: Bool
    let isOverexposed: Bool
    let isBlurry: Bool
    /// True when the quality was scored from the degraded fast-format fallback
    /// (full resolution lives only in iCloud) — such scores are unreliable and
    /// the UI surfaces a warning pill (C10).
    let usedFallback: Bool
}

/// The single dominant reason a photo was recommended as the keeper, surfaced to
/// the user so the auto-pick isn't a black box.
enum BestReason: String, Sendable, Codable {
    case sharpest = "Sharpest"
    case bestExposed = "Best exposed"
    case favorite = "Favorite"
    case highestRes = "Highest res"
    case mostRecent = "Most recent"
    case bestOverall = "Best overall"
    case userChosen = "Your choice"

    /// The label the user reads.
    ///
    /// The raw value stays English because it is the stable identifier the
    /// quality-weighted scoring compares; this is the display form, resolved
    /// through `L10n` because callers render it as a plain `String` (a pill
    /// label and an accessibility label, neither of which localizes a `String`).
    var displayName: String {
        switch self {
        case .sharpest: L10n.string("Sharpest")
        case .bestExposed: L10n.string("Best exposed")
        case .favorite: L10n.string("Favorite")
        case .highestRes: L10n.string("Highest res")
        case .mostRecent: L10n.string("Most recent")
        case .bestOverall: L10n.string("Best overall")
        case .userChosen: L10n.string("Your choice")
        }
    }
}

struct SimilarGroup: Identifiable, Hashable, Sendable {
    let id: String
    let assets: [AssetSummary]
    var bestAssetId: String
    var qualityScores: [String: AssetQuality] = [:]
    var bestReason: BestReason = .bestOverall
}

@Observable
@MainActor
final class SimilarPhotosViewModel {
    var groups: [SimilarGroup] = [] {
        didSet {
            updateSuggestedIds()
            refreshSortedGroups()
            if scanState == .completed { saveScan() }
        }
    }
    /// When the results on screen were scanned, if they came from a saved scan.
    private(set) var savedScanDate: Date?
    /// When the results were scanned. A re-save after a delete keeps it.
    private var scannedAt = Date.now
    /// The time window of the scan on screen: the stamp of its saved copy.
    private var scanTimeWindow: Double = 0
    static let savedName = "similar"
    /// Display order. Oldest matches the scan's order; the sort is stable.
    var groupSortOrder: GroupSortOrder = .oldest {
        didSet { refreshSortedGroups() }
    }
    /// Cached: the list reads it on every render, and only a change to the
    /// groups or the order can change it.
    private(set) var sortedGroups: [SimilarGroup] = []

    private func refreshSortedGroups() {
        sortedGroups = groupSortOrder.sorted(groups) { $0.assets }
    }
    var scanState: ScanState = .idle {
        // The live groups belong to a running scan only. Every way out of
        // scanning (finished, stale-epoch drop, cancel, "New Scan") passes
        // through here, so none of them can leave the partial list behind.
        didSet { if !isScanning { clearLiveResults() } }
    }
    /// The groups found so far, for the scan screen to show read-only. Display
    /// only: it is never published as `groups`, never saved, and is dropped when
    /// the scan stops. Refreshed at most once a second, so a hit does not
    /// re-render the list.
    private(set) var liveGroups: [SimilarGroup] = []
    @ObservationIgnored private var livePublishThrottle = CheckpointThrottle(minInterval: .seconds(1))

    /// True while a scan runs, so the view can show results beside its status.
    var isScanning: Bool {
        if case .scanning = scanState { return true }
        return false
    }

    /// Shows `found` on the scan screen. Throttled unless `force`; ignored once
    /// the scan is cancelled or superseded, so a run that is unwinding cannot
    /// repopulate a list the user already left.
    private func publishLiveResults(_ found: [SimilarGroup], token: Int, force: Bool = false) {
        guard scanRunner.isCurrent(token), !Task.isCancelled, isScanning,
              found.count != liveGroups.count else { return }
        let due = livePublishThrottle.shouldWrite()
        guard due || force else { return }
        liveGroups = found
    }

    private func clearLiveResults() {
        livePublishThrottle.reset()
        if !liveGroups.isEmpty { liveGroups = [] }
    }

    var selectedForDeletion: Set<String> = [] {
        didSet { SavedScanStore.saveSelection(selectedForDeletion, name: Self.savedName) }
    }
    var errorMessage: String?
    var isDeleting = false
    /// DUP-04/DUP-09: how many items the last delete actually removed, so the
    /// view can gate the success haptic on a non-zero result.
    var deletedCount = 0

    /// Vision feature-print distance threshold used to confirm that photos in the
    /// same time cluster actually look alike. Lower = stricter.
    private static let visualSimilarityThreshold: Float = 0.7

    /// DUP-11: a single time cluster is split into index chunks of at most this
    /// many photos before the O(n²) Vision subgrouping. nil-creationDate photos
    /// all sort to `.distantPast` and would otherwise collapse into one giant
    /// cluster; chunking keeps chronological order and bounds the pairing work.
    private nonisolated static let maxClusterSize = 60

    private let photoService = PhotoLibraryService.shared
    private let visionService = VisionAnalysisService()
    /// C1/C2: owns the cancellable scan task + generation token.
    private let scanRunner: ScanRunner
    private var suppressCheckpointSaves = false
    /// The Photos access scope of the moment. Tests replace it: the real one
    /// reads the authorization status of the process.
    @ObservationIgnored var currentScope: @MainActor () -> SavedScanStore.ScanScope? = {
        SavedScanStore.currentScanScope()
    }
    @ObservationIgnored var performDelete: @MainActor ([String]) async throws -> PhotoDeletionOutcome = {
        try await PhotoLibraryService.shared.deleteAssets(identifiers: $0)
    }

    /// The library's current summaries for the given ids. An id the library no
    /// longer has is missing from the result. Tests pass their own, as for
    /// `BlurryPhotosViewModel`.
    private let loadSavedAssets: @MainActor ([String]) async -> [String: AssetSummary]

    /// `scanRunner` is for tests that need a scan in flight without running one.
    init(
        loadSavedAssets: @escaping @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:),
        scanRunner: ScanRunner? = nil
    ) {
        self.loadSavedAssets = loadSavedAssets
        self.scanRunner = scanRunner ?? ScanRunner(name: "similar")
    }

    var totalDuplicateCount: Int {
        groups.reduce(0) { $0 + $1.assets.count - 1 }
    }

    var selectedSavingsBytes: Int64 {
        groups.reduce(Int64(0)) { total, group in
            total + group.assets.filter { selectedForDeletion.contains($0.id) }
                .reduce(0) { subtotal, asset in subtotal + asset.fileSize }
        }
    }

    /// Restores explicit deletion marks from a resumed checkpoint while
    /// keeping every group's recommended keeper protected. A fresh scan passes
    /// nil and therefore starts with no deletion marks.
    static func selectionAfterScan(
        resumeSelection: Set<String>?,
        groups: [SimilarGroup]
    ) -> Set<String> {
        let visibleIds = Set(groups.flatMap { $0.assets.map(\.id) })
        let keepers = Set(groups.map(\.bestAssetId))
        return (resumeSelection ?? [])
            .intersection(visibleIds)
            .subtracting(keepers)
    }

    /// `timeWindow` (seconds) is owned by the view as shared `@AppStorage` on
    /// `AppPreferences.Key.similarPhotoTimeWindow`, so the Similar Photos slider
    /// and the Settings mirror are a single source of truth. It's passed in (by
    /// value) at scan start so changing the slider mid-scan can't produce
    /// inconsistent grouping.
    func scan(timeWindow: Double, token: Int) async {
        // A run whose token is already stale (cancelled before this body got a
        // turn on the main actor) must not touch shared state: `cancelScan()`
        // already moved the UI to `.idle`.
        guard scanRunner.isCurrent(token) else { return }
        // Captured before any await: a library change during the scan bumps the
        // epoch. The scan then reconciles its groups with the library before it
        // publishes them, and records no count (a pre-change count is not the
        // library's count).
        let scanStart = ScanResults.captureStart(for: .similar)
        let scanEpoch = scanStart.epoch
        let savedCheckpoint = await loadCheckpoint(timeWindow: timeWindow)
        // No epoch check here: nothing has been scanned yet, and a change that
        // lands while the checkpoint is read must not stop the scan from starting.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        // Used whatever the library did since it was written: a cluster is
        // reused only when it holds the same photos, with the same dates, as one
        // the checkpoint finished (`resumePlan`).
        let resumePayload = savedCheckpoint?.payload
        // A fresh scan starts with nothing marked. A resume keeps what its
        // checkpoint had marked: every checkpoint this run writes carries the
        // marks (`checkpointPayload`), and the end of the scan narrows them to
        // the groups that exist (`finishScan`).
        let resumePicks = Self.resumeSelection(from: resumePayload)
        scanState = .scanning(0)
        clearLiveResults()
        selectedForDeletion = resumePicks ?? []
        errorMessage = nil
        deletedCount = 0

        let capturedTimeWindow = timeWindow
        scanTimeWindow = capturedTimeWindow
        let threshold = Self.visualSimilarityThreshold

        let photos = await photoService.fetchAllPhotos()
            .sorted { ($0.creationDate ?? .distantPast) < ($1.creationDate ?? .distantPast) }

        // Start Over may cancel while PhotoKit is fetching. Do not create a
        // new run after cancellation, because its timestamp would be newer
        // than the checkpoint tombstone and could recreate the cleared file.
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        let runID = UUID()
        let startedAt = Date.now
        let scope = currentScope()

        // Phase 1: cluster photos taken close together in time (cheap, in-memory).
        // DUP-11: oversized clusters (e.g. many nil-creationDate photos sorting
        // to .distantPast) are index-chunked so the visual phase stays bounded.
        let clusters = Self.timeClusters(of: photos, window: capturedTimeWindow)
        // A cancelled scan leaves the state alone: `cancelScan()` already moved
        // the UI to `.idle`, and writing it here would stomp a scan the user
        // restarted while this one was unwinding (C1/C2).
        if Task.isCancelled { return }

        // Phase 2: within each time cluster, keep only subgroups that are actually
        // visually similar (via Vision feature prints), so shots of different
        // subjects taken close together aren't lumped together.
        let clusterKeys = clusters.map { Self.clusterKey($0, threshold: threshold) }
        let resume = Self.resumePlan(from: resumePayload, clusterKeys: clusterKeys, photos: photos)
        let reusableClusters = Set(resume.doneKeys)
        var foundGroups: [SimilarGroup] = resume.restored.map { $0.group }
        let totalPhotosInClusters = clusters.reduce(0) { $0 + $1.count }
        let reusedPhotos = zip(clusters, clusterKeys).reduce(0) { total, entry in
            reusableClusters.contains(entry.1) ? total + entry.0.count : total
        }
        beginCheckpoint(
            runID: runID,
            startedAt: startedAt,
            scope: scope,
            timeWindow: capturedTimeWindow,
            totalPhotos: totalPhotosInClusters,
            processedPhotos: reusedPhotos,
            doneKeys: resume.doneKeys,
            found: resume.restored.map { $0.saved }
        )
        // A resumed scan starts with the groups its checkpoint restored.
        publishLiveResults(foundGroups, token: token, force: true)
        for (clusterIndex, cluster) in clusters.enumerated() {
            let key = clusterKeys[clusterIndex]
            // The checkpoint finished this very cluster: its groups are in
            // `foundGroups` already, and no photo of it is read again.
            if reusableClusters.contains(key) { continue }
            // Waits while the user has paused the scan, and slows or waits as the
            // device's heat, battery and memory require.
            await scanRunner.pace()
            // Same as above: a cancelled scan must not touch the shared state.
            // Nothing is written here: `cancelScan()` wrote the checkpoint while
            // its token was still current, and a write from this unwinding run
            // would find the token stale.
            if Task.isCancelled { return }
            let (subgroups, quality) = await visuallyCoherentSubgroups(from: cluster, threshold: threshold)
            // A cancelled cluster unwinds with whatever subgroups it had built.
            // Those cover only part of the cluster: counting them would mark
            // photos as compared that never were, and a checkpoint saved after
            // the cancel would resume behind them. The checkpoint `cancelScan()`
            // wrote has the last whole cluster, which is the one to keep. A scan
            // that was replaced owns the checkpoint state now, so this run must
            // not touch it either.
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
            let foundBefore = foundGroups.count
            for subgroup in subgroups {
                // First-wins so a duplicated id can't trap the scan.
                let subgroupQuality = subgroup.reduce(into: [String: AssetQuality]()) { result, asset in
                    if let score = quality[asset.id], result[asset.id] == nil {
                        result[asset.id] = score
                    }
                }
                let pick = Self.selectBest(from: subgroup, quality: subgroupQuality)
                foundGroups.append(SimilarGroup(
                    id: UUID().uuidString,
                    assets: subgroup,
                    bestAssetId: pick.asset.id,
                    qualityScores: subgroupQuality,
                    bestReason: pick.reason
                ))
            }
            // Kept as the scan goes, so a checkpoint written on cancel carries
            // every group found so far with the clusters that cover them.
            recordFinishedCluster(
                key: key,
                photoCount: cluster.count,
                groups: checkpointGroups(from: Array(foundGroups[foundBefore...]), cluster: key)
            )
            let progress = totalPhotosInClusters > 0 ? Float(checkpointProcessedPhotos) / Float(totalPhotosInClusters) : 1.0
            // Compared with what is shown, not with this cluster's hits: a
            // group the throttle held back is shown by the next cluster, even
            // one that finds nothing.
            publishLiveResults(foundGroups, token: token)
            if checkpointThrottle.shouldWrite() {
                writePeriodicCheckpoint(token: token)
            }
            // C2: dropped when the scan is no longer current.
            scanRunner.update(token, progress: progress) { self.scanState = .scanning(progress) }
        }

        // A cancelled or superseded run must never publish results (its token is
        // stale, so `groups` would be paired with a newer scan's state).
        guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }

        // The library changed while this scan ran, which on an iCloud library is
        // nearly always. Each group describes photos, so keep the groups and
        // drop the photos that were deleted or edited since, instead of
        // throwing the whole scan away (Blurry Photos does the same).
        var verifiedGroups = foundGroups
        var verifiedEpoch = scanEpoch
        if scanEpoch != ScanResults.epoch {
            // Read before the lookup: a change that lands while PhotoKit
            // answers is not in the answer.
            verifiedEpoch = ScanResults.epoch
            verifiedGroups = await reconcileAfterLibraryChange(foundGroups)
            guard !Task.isCancelled, scanRunner.isCurrent(token) else { return }
        }
        let verified = finishScan(groups: verifiedGroups, epoch: verifiedEpoch, restoringSelection: resumePicks)
        scannedAt = .now
        scanTimeWindow = timeWindow
        savedScanDate = nil
        saveScan()
        finishCheckpoint()
        // The library changed again while the groups were being checked. A
        // change that lands during a scan cannot prune (the results are not
        // published yet), so it is applied now that they are.
        if !verified { await pruneDeleted() }
        // A scan that started before a library change records nothing: its
        // count is not the library's count, and `record` ignores it.
        ScanResults.record(count: totalDuplicateCount, from: scanStart)
    }

    /// Publishes the groups a scan found and completes it. The groups are
    /// always published: a library change no longer discards them, because the
    /// caller reconciles them first (`reconcileAfterLibraryChange`).
    ///
    /// `epoch` is the library epoch the groups are known to match: the scan's
    /// start when nothing changed, else the epoch read just before the groups
    /// were reconciled. Returns whether it is still the current epoch, that is
    /// whether the library changed again after the groups were checked. Does
    /// not touch the badge count: `ScanResults.record(count:from:)` does that
    /// for the caller, and ignores a scan that started before a change.
    @discardableResult
    func finishScan(groups foundGroups: [SimilarGroup], epoch scanEpoch: Int, restoringSelection: Set<String>?) -> Bool {
        groups = foundGroups
        selectedForDeletion = Self.selectionAfterScan(
            resumeSelection: restoringSelection,
            groups: foundGroups
        )
        scanState = .completed
        return scanEpoch == ScanResults.epoch
    }

    /// The groups a scan found, checked against the library now: a photo that
    /// was deleted, or edited since it was analyzed, leaves its group. The scan
    /// scored the old pixels (sharpness, exposure, feature print), so an edited
    /// photo is no longer the one that was compared. A group left with fewer
    /// than two photos goes. A group whose keeper left gets a new one from the
    /// photos that remain (`selectBest`, over their own quality scores), and
    /// its scores are cut to the survivors.
    ///
    /// Returns `found` unchanged when the library cannot be read (access
    /// limited, denied, or lost while the lookup ran): the lookup then lists
    /// nothing, which would read as every photo deleted. Also returns it
    /// unchanged when the task is cancelled; the caller drops it then.
    func reconcileAfterLibraryChange(
        _ found: [SimilarGroup],
        readAuthorization: () -> PHAuthorizationStatus = { PHPhotoLibrary.authorizationStatus(for: .readWrite) }
    ) async -> [SimilarGroup] {
        let ids = Set(found.flatMap { $0.assets.map(\.id) }).sorted()
        guard !ids.isEmpty, CompressionJournal.canReadLibrary(readAuthorization()) else { return found }
        let current = await loadSavedAssets(ids)
        guard !Task.isCancelled, CompressionJournal.canReadLibrary(readAuthorization()) else { return found }
        return found.compactMap { reconciled($0, against: current) }
    }

    private func reconciled(_ group: SimilarGroup, against current: [String: AssetSummary]) -> SimilarGroup? {
        // The library's own summary stands in for the analyzed one, so the
        // keeper pick below reads the current favorite flag.
        let survivors = group.assets.compactMap { analyzed -> AssetSummary? in
            guard let now = current[analyzed.id],
                  SavedScanStore.sameModification(analyzed.modificationDate, now.modificationDate) else { return nil }
            return now
        }
        guard survivors.count > 1 else { return nil }
        return Self.rebuiltGroup(
            id: group.id,
            assets: survivors,
            bestAssetId: group.bestAssetId,
            bestReason: group.bestReason,
            qualityScores: group.qualityScores
        )
    }

    /// A group of `assets` (at least two) that keeps the saved keeper when it is
    /// still among them. A keeper that left is replaced by the best of the
    /// photos that remain (`selectBest`, over their own quality scores), with
    /// the reason that pick earned. The scores are cut to the photos that
    /// remain. Every place that rebuilds a group from a saved or changed one
    /// goes through here, so a keeper is chosen by one rule.
    static func rebuiltGroup(
        id: String,
        assets: [AssetSummary],
        bestAssetId: String,
        bestReason: BestReason,
        qualityScores: [String: AssetQuality]
    ) -> SimilarGroup {
        let present = Set(assets.map(\.id))
        let scores = qualityScores.filter { present.contains($0.key) }
        if present.contains(bestAssetId) {
            return SimilarGroup(
                id: id,
                assets: assets,
                bestAssetId: bestAssetId,
                qualityScores: scores,
                bestReason: bestReason
            )
        }
        let pick = selectBest(from: assets, quality: scores)
        return SimilarGroup(
            id: id,
            assets: assets,
            bestAssetId: pick.asset.id,
            qualityScores: scores,
            bestReason: pick.reason
        )
    }

    private func loadCheckpoint(timeWindow: Double) async -> SavedScanStore.ScanCheckpoint<CheckpointPayload>? {
        guard SavedScanStore.canPersistScan(), let scope = currentScope(), scanState == .idle else { return nil }
        let checkpoint = await SavedScanStore.loadCheckpoint(
            CheckpointPayload.self,
            name: Self.savedName,
            stamp: Self.stamp(timeWindow)
        )
        // The scan checks each finished cluster against the library (`clusterKey`);
        // a library change counter restarts at zero each launch, so it is no
        // evidence about this checkpoint.
        guard let checkpoint, checkpoint.scope == scope else { return nil }
        return checkpoint
    }

    private func checkpointGroups(from groups: [SimilarGroup], cluster: String) -> [CheckpointGroup] {
        groups.map {
            CheckpointGroup(
                id: $0.id,
                assetIds: $0.assets.map(\.id),
                bestAssetId: $0.bestAssetId,
                qualityScores: $0.qualityScores,
                bestReason: $0.bestReason,
                cluster: cluster
            )
        }
    }

    /// Splits `photos`, sorted by creation date, into the time clusters whose
    /// photos are compared with each other: a gap of more than `window` seconds
    /// starts a new cluster, a cluster of one photo is dropped, and one over
    /// `maxClusterSize` is cut into chunks of that size.
    nonisolated static func timeClusters(of photos: [AssetSummary], window: Double) -> [[AssetSummary]] {
        var clusters: [[AssetSummary]] = []
        var currentCluster: [AssetSummary] = []
        for photo in photos {
            if let last = currentCluster.last {
                let interval = (photo.creationDate ?? .distantPast)
                    .timeIntervalSince(last.creationDate ?? .distantPast)
                if interval <= window {
                    currentCluster.append(photo)
                } else {
                    if currentCluster.count >= 2 { clusters.append(contentsOf: cappedClusters(currentCluster)) }
                    currentCluster = [photo]
                }
            } else {
                currentCluster = [photo]
            }
        }
        if currentCluster.count >= 2 { clusters.append(contentsOf: cappedClusters(currentCluster)) }
        return clusters
    }

    /// Names what the analysis of one cluster read: its photos in order, each
    /// with the creation and modification dates the scan saw, and the
    /// similarity threshold. A cluster that gets the same key as one a
    /// checkpoint finished holds the same photos, unedited, so its groups still
    /// hold. A photo that was added, removed or edited changes the key of its
    /// own cluster and of no other.
    nonisolated static func clusterKey(_ cluster: [AssetSummary], threshold: Float) -> String {
        var digest = SHA256()
        func append(_ number: UInt64) {
            withUnsafeBytes(of: number.bigEndian) { digest.update(bufferPointer: $0) }
        }
        append(UInt64(threshold.bitPattern))
        for asset in cluster {
            let id = Data(asset.id.utf8)
            append(UInt64(id.count))
            digest.update(data: id)
            append(asset.creationDate?.timeIntervalSinceReferenceDate.bitPattern ?? .max)
            append(asset.modificationDate?.timeIntervalSinceReferenceDate.bitPattern ?? .max)
        }
        return digest.finalize().prefix(12).map { String(format: "%02x", $0) }.joined()
    }

    /// What a checkpoint contributes to a scan whose clusters have `clusterKeys`:
    /// the keys it finished that this scan has too, and the groups it found in
    /// them, rebuilt from the library's current summaries. A cluster the library
    /// changed has another key, so it is analyzed again and its old groups are
    /// dropped. A checkpoint without finished clusters, one written before they
    /// were recorded, contributes nothing.
    static func resumePlan(
        from payload: CheckpointPayload?,
        clusterKeys: [String],
        photos: [AssetSummary]
    ) -> (doneKeys: [String], restored: [(group: SimilarGroup, saved: CheckpointGroup)]) {
        guard let payload, let finished = payload.doneClusters else { return ([], []) }
        let finishedKeys = Set(finished)
        let doneKeys = clusterKeys.filter { finishedKeys.contains($0) }
        let reusable = Set(doneKeys)
        let byId = Dictionary(photos.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var restored: [(group: SimilarGroup, saved: CheckpointGroup)] = []
        var seen = Set<String>()
        for saved in payload.groups {
            guard let key = saved.cluster, reusable.contains(key), seen.insert(saved.id).inserted else { continue }
            let assets = saved.assetIds.compactMap { byId[$0] }
            // The cluster is unchanged, so every photo is there; a group that is
            // not complete is not the group the checkpoint found.
            guard assets.count == saved.assetIds.count, assets.count > 1 else { continue }
            restored.append((
                rebuiltGroup(
                    id: saved.id,
                    assets: assets,
                    bestAssetId: saved.bestAssetId,
                    bestReason: saved.bestReason,
                    qualityScores: saved.qualityScores
                ),
                saved
            ))
        }
        return (doneKeys, restored)
    }

    /// The picks a resumed scan starts with: the ones its checkpoint holds, or
    /// nil for a fresh scan. A checkpoint written before clusters were recorded
    /// resumes as a fresh scan (`resumePlan`), so its picks are not used either.
    static func resumeSelection(from payload: CheckpointPayload?) -> Set<String>? {
        guard let payload, payload.doneClusters != nil else { return nil }
        return Set(payload.selectedForDeletion)
    }

    // MARK: - Saved scan

    /// One saved group. The summaries are read again from the library on restore.
    struct SavedGroup: Codable, Sendable {
        let id: String
        let assetIds: [String]
        let bestAssetId: String
        let qualityScores: [String: AssetQuality]
        let bestReason: BestReason
        /// Versions of the assets at analysis time, in assetIds order.
        /// Nil on older saved scans, which only have the scan completion date.
        var modificationDates: [Date?]? = nil

        func currentAssets(in summaries: [String: AssetSummary], scannedAt: Date) -> [AssetSummary] {
            if let modificationDates, modificationDates.count != assetIds.count { return [] }
            return assetIds.enumerated().compactMap { index, id in
                guard let asset = summaries[id] else { return nil }
                if let modificationDates {
                    return SavedScanStore.sameModification(modificationDates[index], asset.modificationDate)
                        ? asset : nil
                }
                // Legacy files cannot prove the version analyzed. At least reject
                // known edits after the saved scan, as Duplicates does.
                return (asset.modificationDate ?? .distantPast) <= scannedAt ? asset : nil
            }
        }
    }

    struct SavedScan: Codable, Sendable {
        let scannedAt: Date
        let groups: [SavedGroup]
    }

    struct CheckpointGroup: Codable, Sendable {
        let id: String
        let assetIds: [String]
        let bestAssetId: String
        let qualityScores: [String: AssetQuality]
        let bestReason: BestReason
        /// The key of the time cluster the group was found in (`clusterKey`).
        /// Nil in a checkpoint written before clusters were recorded.
        var cluster: String? = nil
    }

    struct CheckpointPayload: Codable, Sendable {
        let clusterCursor: Int
        let groups: [CheckpointGroup]
        let selectedForDeletion: [String]
        /// The key of every time cluster whose analysis finished (`clusterKey`).
        /// A later run skips a cluster with a key in this list, whatever else in
        /// the library changed. Nil in a checkpoint written before clusters were
        /// recorded: that checkpoint finished clusters of a list nobody can
        /// recover, so none of its work is reused.
        let doneClusters: [String]?

        // Older checkpoints also have an `assetIds` list: every photo id of the
        // library, sorted. Nothing reads it (a cluster is reused by its key),
        // and on a library of 25,000 photos it was about a megabyte, so it is
        // neither stored nor written any more. Decoding ignores the key in an
        // old file.

        init(
            clusterCursor: Int,
            groups: [CheckpointGroup],
            selectedForDeletion: [String] = [],
            doneClusters: [String]? = nil
        ) {
            self.clusterCursor = clusterCursor
            self.groups = groups
            self.selectedForDeletion = selectedForDeletion
            self.doneClusters = doneClusters
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            clusterCursor = try container.decode(Int.self, forKey: .clusterCursor)
            groups = try container.decode([CheckpointGroup].self, forKey: .groups)
            selectedForDeletion = try container.decodeIfPresent([String].self, forKey: .selectedForDeletion) ?? []
            doneClusters = try container.decodeIfPresent([String].self, forKey: .doneClusters)
        }
    }

    private var checkpointRunID: UUID?
    private var checkpointStartedAt: Date?
    private var checkpointScope: SavedScanStore.ScanScope?
    /// Photos in the clusters this run compares, and how many of them are done.
    private var checkpointTotalPhotos = 0
    private var checkpointProcessedPhotos = 0
    /// The key of every cluster this scan has finished or reused, for the checkpoint.
    private var checkpointDoneKeys: [String] = []
    /// Every group found so far, in checkpoint form. Groups are published only
    /// when the scan ends, so a checkpoint cannot read them from `groups`.
    private var checkpointFound: [CheckpointGroup] = []
    @ObservationIgnored private var checkpointThrottle = CheckpointThrottle()

    /// Starts the checkpoint bookkeeping of a run that compares `totalPhotos`
    /// photos in its clusters, `processedPhotos` of them done already, with the
    /// clusters and groups a resumed checkpoint contributed.
    func beginCheckpoint(
        runID: UUID,
        startedAt: Date,
        scope: SavedScanStore.ScanScope?,
        timeWindow: Double,
        totalPhotos: Int,
        processedPhotos: Int,
        doneKeys: [String],
        found: [CheckpointGroup]
    ) {
        checkpointRunID = runID
        checkpointStartedAt = startedAt
        checkpointScope = scope
        scanTimeWindow = timeWindow
        checkpointTotalPhotos = totalPhotos
        checkpointProcessedPhotos = processedPhotos
        checkpointDoneKeys = doneKeys
        checkpointFound = found
        checkpointThrottle.reset()
    }

    /// Notes that the analysis of one cluster finished, with the groups it found.
    func recordFinishedCluster(key: String, photoCount: Int, groups: [CheckpointGroup]) {
        checkpointProcessedPhotos += photoCount
        checkpointDoneKeys.append(key)
        checkpointFound.append(contentsOf: groups)
    }

    /// Forgets the run's checkpoint bookkeeping, so nothing of it can be written
    /// again: not by a cancel after the scan ended, and not by one that lands
    /// while the next scan is still reading the library.
    private func clearCheckpointState() {
        checkpointRunID = nil
        checkpointStartedAt = nil
        checkpointScope = nil
        checkpointTotalPhotos = 0
        checkpointProcessedPhotos = 0
        checkpointDoneKeys = []
        checkpointFound = []
    }

    /// What the checkpoint holds: the clusters and groups the run has finished,
    /// and the picks it carries (a fresh scan has none, a resumed one keeps its
    /// checkpoint's, and a finished one has the user's).
    private func checkpointPayload() -> CheckpointPayload {
        CheckpointPayload(
            clusterCursor: checkpointDoneKeys.count,
            groups: checkpointFound,
            selectedForDeletion: selectedForDeletion.sorted(),
            doneClusters: checkpointDoneKeys
        )
    }

    /// Writes the run's newest state. It reads the model's own bookkeeping, not
    /// a scan's local state, so `cancelScan()` can write while the scan is
    /// still unwinding. A library change does not stop a write: a cluster is
    /// reused only when its photos and their dates are the ones it was
    /// analyzed with (`clusterKey`), so a checkpoint written after a change
    /// loses nothing it should keep.
    private func saveCheckpoint() {
        guard !suppressCheckpointSaves, checkpointTotalPhotos > 0, let runID = checkpointRunID,
              let startedAt = checkpointStartedAt, let scope = checkpointScope,
              SavedScanStore.canPersistScan(), currentScope() == scope else { return }
        SavedScanStore.saveCheckpoint(
            checkpointPayload(), name: Self.savedName, stamp: Self.stamp(scanTimeWindow), phase: "clusters",
            cursor: checkpointDoneKeys.count, processedCount: checkpointProcessedPhotos,
            totalCount: checkpointTotalPhotos,
            progress: Float(checkpointProcessedPhotos) / Float(max(checkpointTotalPhotos, 1)),
            libraryEpoch: ScanResults.epoch, scope: scope, runID: runID, startedAt: startedAt
        )
    }

    /// The periodic write of a running scan: a run that was cancelled or
    /// replaced writes nothing.
    func writePeriodicCheckpoint(token: Int) {
        guard scanRunner.isCurrent(token), !Task.isCancelled else { return }
        saveCheckpoint()
    }

    /// What a scan that ended leaves of its checkpoint. A scan under limited
    /// access cannot be saved as a result (`saveScan` needs the whole library),
    /// so its complete checkpoint stands in for it: opening the tool again
    /// resumes it, every cluster is reused, and the result comes back with the
    /// picks the checkpoint carries (`resumeSelection`). Full access has the
    /// saved scan, so the checkpoint goes.
    func finishCheckpoint() {
        if checkpointScope == .limited {
            saveCheckpoint()
        } else {
            SavedScanStore.removeCheckpoint(name: Self.savedName)
        }
        clearCheckpointState()
    }

    /// The stamp: a scan made with another time window groups photos differently.
    private static func stamp(_ timeWindow: Double) -> String { String(timeWindow) }

    private func saveScan() {
        // A scan made with limited access covers part of the library only.
        guard SavedScanStore.canTrustLibrary() else { return }
        let saved = groups.map {
            SavedGroup(id: $0.id, assetIds: $0.assets.map(\.id), bestAssetId: $0.bestAssetId,
                       qualityScores: $0.qualityScores, bestReason: $0.bestReason,
                       modificationDates: $0.assets.map(\.modificationDate))
        }
        SavedScanStore.save(SavedScan(scannedAt: scannedAt, groups: saved), name: Self.savedName, stamp: Self.stamp(scanTimeWindow))
    }

    /// Shows the last saved scan when nothing is on screen. Deleted or edited photos
    /// drop out, a group left with one photo goes, and picks that are no longer
    /// listed are dropped. The saved picks are used as they are (no suggestion
    /// runs over them), except that a keeper is never checked. A group whose
    /// saved keeper is gone gets the best of its remaining photos.
    func restoreSavedScan(
        timeWindow: Double,
        loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = SavedScanStore.summaries(for:)
    ) async {
        let resumed = await scanRunner.resumeCheckpointIfAvailable(
            while: { scanState == .idle && groups.isEmpty },
            load: { await loadCheckpoint(timeWindow: timeWindow) != nil },
            resume: { startScan(timeWindow: timeWindow) }
        )
        guard !resumed, !Task.isCancelled, !scanRunner.isRunning,
              scanState == .idle, groups.isEmpty, SavedScanStore.canTrustLibrary(),
              let saved = await SavedScanStore.load(SavedScan.self, name: Self.savedName, stamp: Self.stamp(timeWindow)) else { return }
        let epoch = ScanResults.epoch
        let summaries = await loadSummaries(saved.payload.groups.flatMap(\.assetIds))
        let picks = await SavedScanStore.selection(name: Self.savedName)
        // The user left, or started a scan meanwhile: that wins.
        guard !Task.isCancelled, !scanRunner.isRunning, scanState == .idle, groups.isEmpty else { return }
        let restored: [SimilarGroup] = saved.payload.groups.compactMap { group in
            let assets = group.currentAssets(in: summaries, scannedAt: saved.payload.scannedAt)
            guard assets.count >= 2 else { return nil }
            // The saved keeper stays. One that is gone is replaced by the best
            // of the photos left, as after a library change (`rebuiltGroup`).
            return Self.rebuiltGroup(
                id: group.id,
                assets: assets,
                bestAssetId: group.bestAssetId,
                bestReason: group.bestReason,
                qualityScores: group.qualityScores
            )
        }
        guard !restored.isEmpty else { return }
        scannedAt = saved.payload.scannedAt
        savedScanDate = saved.payload.scannedAt
        scanTimeWindow = timeWindow
        scanState = .completed
        groups = restored
        selectedForDeletion = picks
            .intersection(restored.flatMap { $0.assets.map(\.id) })
            .subtracting(restored.map(\.bestAssetId))
        // The library changed while the summaries loaded: drop what it removed.
        if epoch != ScanResults.epoch { await pruneDeleted() }
    }

    // MARK: - Scan lifecycle (DUP-02/C1)

    func startScan(timeWindow: Double) {
        suppressCheckpointSaves = false
        // The new run reads the library and the checkpoint before it has state
        // of its own. A cancel in that time must not write the last run's.
        if !scanRunner.isRunning { clearCheckpointState() }
        scanRunner.start { [weak self] token in
            guard let self else { return }
            await self.scan(timeWindow: timeWindow, token: token)
        }
    }

    /// Pause and resume, for the scan screen's button.
    var isScanPaused: Bool { scanRunner.isPaused }

    func toggleScanPause() {
        scanRunner.togglePause()
    }

    /// Cancel keeps what the scan has done: the clusters it finished are written
    /// to the checkpoint, from the model's own bookkeeping, before the cancel
    /// (the scan's own writes need its token, which the cancel clears). Start
    /// Over passes `persistCheckpoint: false` and writes nothing.
    func cancelScan(persistCheckpoint: Bool = true) {
        suppressCheckpointSaves = !persistCheckpoint
        if persistCheckpoint, scanRunner.isRunning { saveCheckpoint() }
        if scanRunner.cancel(), case .scanning = scanState {
            scanState = .idle
        }
    }

    /// DUP-11: split an oversized time cluster into index chunks of at most
    /// `maxClusterSize` photos. Chronological order is preserved; the heuristic
    /// is purely a work bound for the Vision pairing, not a similarity signal.
    private nonisolated static func cappedClusters(_ cluster: [AssetSummary]) -> [[AssetSummary]] {
        guard cluster.count > Self.maxClusterSize else { return [cluster] }
        return stride(from: 0, to: cluster.count, by: Self.maxClusterSize).map {
            Array(cluster[$0..<min($0 + Self.maxClusterSize, cluster.count)])
        }
    }

    /// One asset's Vision work, computed in the bounded analysis group and
    /// reassembled in cluster order (all members are Sendable).
    private struct ClusterAnalysis: Sendable {
        let asset: AssetSummary
        let print: FeaturePrint
        let quality: AssetQuality
    }

    /// Parallelism bound for per-asset Vision analysis: feature-print
    /// generation is CPU-heavy, so it scales with cores, but each in-flight
    /// asset also pins a decoded 512px image — hence the ceiling.
    private static let maxConcurrentAnalyses = min(max(ProcessInfo.processInfo.activeProcessorCount, 2), 6)

    /// One asset's analysis for the bounded group: sharp analysis image with
    /// thumbnail fallback, then the feature print reused for blur/exposure
    /// scoring (same loads + scoring as the old serial loop). Nil when the
    /// asset can't be analyzed (deleted mid-scan, iCloud-only, cancelled).
    private func analyzeClusterAsset(
        _ asset: AssetSummary,
        phAsset: PHAsset?,
        index: Int
    ) async -> (Int, ClusterAnalysis?) {
        guard !Task.isCancelled, let phAsset else { return (index, nil) }
        guard let loaded = await loadCGImage(for: phAsset),
              !Task.isCancelled,
              let featurePrint = await visionService.generateFeaturePrint(image: loaded.cgImage) else {
            return (index, nil)
        }
        if Task.isCancelled { return (index, nil) }
        // Reuse the SAME CGImage already decoded for the feature print — no
        // second image load — to also score blur and exposure for the keeper
        // recommendation and the UI quality chips.
        let blur = await visionService.analyzeBlurriness(image: loaded.cgImage, assetId: asset.id)
        let exposure = await visionService.analyzeExposure(image: loaded.cgImage)
        let record = AssetQuality(
            assetId: asset.id,
            sharpness: 1 - blur.blurScore,
            luminance: exposure.meanLuminance,
            isTooDark: exposure.isTooDark,
            isOverexposed: exposure.isOverexposed,
            isBlurry: blur.isBlurry,
            usedFallback: loaded.usedFallback
        )
        return (index, ClusterAnalysis(asset: asset, print: featurePrint, quality: record))
    }

    /// Splits a time-based cluster into subgroups whose members are visually
    /// similar according to Vision feature-print distance. Returns only subgroups
    /// with two or more members.
    private func visuallyCoherentSubgroups(
        from cluster: [AssetSummary],
        threshold: Float
    ) async -> (subgroups: [[AssetSummary]], quality: [String: AssetQuality]) {
        // A pair is the common case for a time cluster; only generate feature prints
        // when there's something to compare.
        guard cluster.count >= 2 else { return ([], [:]) }

        var prints: [(asset: AssetSummary, print: FeaturePrint)] = []
        var quality: [String: AssetQuality] = [:]
        // One batched PhotoKit resolve for the cluster — the per-image loader
        // below would otherwise do one identifier lookup per frame.
        let phById = photoService.phAssetsById(cluster.map(\.id))
        // Bounded parallel analysis: serial per-asset awaits made a 60-photo
        // cluster take tens of seconds of Vision work. Each task analyzes one
        // asset; results carry their cluster index and are reassembled in
        // order, so greedy grouping below sees the exact sequence the serial
        // loop produced. Cancellation stops new submissions and abandons the
        // groups (partial quality signals are still returned, as before).
        var ordered = Array<ClusterAnalysis?>(repeating: nil, count: cluster.count)
        await withTaskGroup(of: (Int, ClusterAnalysis?).self) { group in
            var next = 0
            while next < min(Self.maxConcurrentAnalyses, cluster.count), !Task.isCancelled {
                let index = next
                group.addTask {
                    await self.analyzeClusterAsset(
                        cluster[index],
                        phAsset: phById[cluster[index].id],
                        index: index
                    )
                }
                next += 1
            }
            while let (index, analysis) = await group.next() {
                ordered[index] = analysis
                if Task.isCancelled {
                    group.cancelAll()
                } else if next < cluster.count {
                    let fresh = next
                    group.addTask {
                        await self.analyzeClusterAsset(
                            cluster[fresh],
                            phAsset: phById[cluster[fresh].id],
                            index: fresh
                        )
                    }
                    next += 1
                }
            }
        }
        for analysis in ordered.compactMap({ $0 }) {
            quality[analysis.asset.id] = analysis.quality
            prints.append((analysis.asset, analysis.print))
        }
        if Task.isCancelled { return ([], quality) }

        var visited = Set<String>()
        var subgroups: [[AssetSummary]] = []
        for i in prints.indices {
            guard !visited.contains(prints[i].asset.id) else { continue }
            var group = [prints[i].asset]
            visited.insert(prints[i].asset.id)
            for j in (i + 1)..<prints.count {
                if Task.isCancelled { return (subgroups, quality) }
                guard !visited.contains(prints[j].asset.id) else { continue }
                let distance = await visionService.computeDistance(between: prints[i].print, and: prints[j].print)
                if distance < threshold {
                    group.append(prints[j].asset)
                    visited.insert(prints[j].asset.id)
                }
            }
            if group.count >= 2 { subgroups.append(group) }
        }
        return (subgroups, quality)
    }

    /// DUP-08/C10: score quality on a sharp, exactly-sized, network-off analysis
    /// image (nil for iCloud-only assets) and fall back to the fast 300px
    /// thumbnail only when the original isn't on this device — matches
    /// BlurryPhotosViewModel, so the keeper recommendation isn't computed from
    /// degraded thumbnails. The fallback is flagged on the quality record so
    /// the UI can warn that the score came from a low-res copy.
    private func loadCGImage(for asset: PHAsset) async -> (cgImage: CGImage, usedFallback: Bool)? {
        if let analysisImage = await photoService.loadAnalysisImage(for: asset, targetSize: CGSize(width: 512, height: 512)),
           let cgImage = analysisImage.cgImage {
            return (cgImage, false)
        }
        guard let thumbnail = await photoService.loadThumbnail(for: asset, size: CGSize(width: 300, height: 300)),
              let cgImage = thumbnail.cgImage else {
            return nil
        }
        return (cgImage, true)
    }

    func deleteSelected() async {
        await performDeletion(of: selectedForDeletion)
    }

    func delete(group: SimilarGroup) async {
        await performDeletion(of: checkedIds(in: group))
    }

    private func performDeletion(of requestedIds: Set<String>) async {
        // Reset first: an early return must not leave the last run's count
        // for the view to celebrate.
        deletedCount = 0
        guard !requestedIds.isEmpty, !isDeleting else { return }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // Sizes captured before the await: the deleted assets are gone from the
        // library once the delete returns.
        let sizeById = groups.reduce(into: [String: Int64]()) { result, group in
            for asset in group.assets { result[asset.id] = asset.fileSize }
        }
        let outcome = await CleanupDeletion.delete(
            requestedIds: requestedIds,
            kind: .similar,
            sizeById: sizeById,
            performDelete: performDelete,
            apply: { applyDeletion(of: $0) },
            recordDeleted: { self.deletedCount = $0 }
        )
        errorMessage = outcome.errorMessage
    }

    /// Removes deleted ids from the groups (collapsing groups below two
    /// members), then intersects the selection with survivors so explicit
    /// keep-deselections survive the round-trip (C6).
    private func applyDeletion(of deletedIds: Set<String>) {
        groups = groups.compactMap { group in
            let remaining = group.assets.filter { !deletedIds.contains($0.id) }
            guard remaining.count > 1 else { return nil }
            return Self.rebuiltGroup(
                id: group.id,
                assets: remaining,
                bestAssetId: group.bestAssetId,
                bestReason: group.bestReason,
                qualityScores: group.qualityScores
            )
        }
        selectedForDeletion.formIntersection(Set(groups.flatMap { $0.assets.map(\.id) }))
        // A keeper is never marked. A re-picked keeper may have been selected as a
        // copy, and with no delete toggle the user could not clear it.
        selectedForDeletion.subtract(groups.map(\.bestAssetId))
        ScanResults.record(.similar, count: totalDuplicateCount)
    }

    /// Drops items deleted elsewhere (Swipe Review, the Photos app) from their
    /// groups, as Blurry Photos does. Runs on a library change, and only after a
    /// scan has published results.
    /// `authorization` defaults to the live status; tests pass one. Without library
    /// access `existingIds` is empty, which would read as every asset deleted.
    func pruneDeleted(authorization: PHAuthorizationStatus = PHPhotoLibrary.authorizationStatus(for: .readWrite)) async {
        guard scanState == .completed, !isDeleting else { return }
        let gone = await CleanupDeletion.vanishedIds(among: Set(groups.flatMap { $0.assets.map(\.id) }), authorization: authorization)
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

    func toggleSelection(_ assetId: String) {
        var state = SelectionState(ids: selectedForDeletion)
        state.toggle(assetId)
        selectedForDeletion = state.ids
    }

    /// Every photo in the group except the keeper is marked.
    func isGroupSelected(_ group: SimilarGroup) -> Bool {
        SelectionState(ids: selectedForDeletion).isGroupMarked(group.assets.map(\.id), keeper: group.bestAssetId)
    }

    /// The group's Select control: marks every photo but the keeper, favorites
    /// included, unlike Select All's suggestion. All marked already: clears them.
    func toggleGroupSelection(_ group: SimilarGroup) {
        // A tap delivered after the delete started still refers to the old row.
        // The current group also accounts for a changed keeper or a collapsed group.
        guard !isDeleting, let group = groups.first(where: { $0.id == group.id }) else { return }
        var state = SelectionState(ids: selectedForDeletion)
        state.toggleGroup(group.assets.map(\.id), keeper: group.bestAssetId)
        selectedForDeletion = state.ids
    }

    func checkedIds(in group: SimilarGroup) -> Set<String> {
        let nonBest = Set(group.assets.map(\.id).filter { $0 != group.bestAssetId })
        return nonBest.intersection(selectedForDeletion)
    }

    func setBest(assetId: String, in groupId: String) {
        guard let index = groups.firstIndex(where: { $0.id == groupId }) else { return }
        let oldBest = groups[index].bestAssetId
        groups[index].bestAssetId = assetId
        groups[index].bestReason = .userChosen
        var state = SelectionState(ids: selectedForDeletion)
        state.setBest(newBest: assetId, oldBest: oldBest)
        selectedForDeletion = state.ids
    }

    /// The suggested set: every non-keeper that is not a favorite. Stored,
    /// because the toolbar reads it on every render.
    private var suggestedIds: Set<String> = []

    private func updateSuggestedIds() {
        var state = SelectionState()
        for group in groups {
            state.selectNonBest(assets: group.assets, bestAssetId: group.bestAssetId)
        }
        suggestedIds = state.ids
    }

    /// False when every extra is a favorite: "Select All" would do nothing.
    var hasSuggestions: Bool { !suggestedIds.isEmpty }

    var allSuggestedSelected: Bool {
        let suggested = suggestedIds
        return !suggested.isEmpty && suggested.isSubset(of: selectedForDeletion)
    }

    func selectSuggested() {
        selectedForDeletion.formUnion(suggestedIds)
    }

    func deselectAll() {
        selectedForDeletion.removeAll()
    }

    /// Quality-first keeper selection. Combines sharpness, exposure, resolution,
    /// favorite, and recency into a 0...1 composite (each signal normalized
    /// *within the group*) and reports the dominant reason for the pick so the UI
    /// can explain it. Photos within `epsilon` of the top score fall back to the
    /// deterministic metadata ladder so the winner is stable.
    private static func selectBest(
        from assets: [AssetSummary],
        quality: [String: AssetQuality]
    ) -> (asset: AssetSummary, reason: BestReason) {
        guard assets.count > 1 else { return (assets[0], .bestOverall) }

        let maxPixels = max(1, assets.map { $0.pixelWidth * $0.pixelHeight }.max() ?? 1)
        // Rank each asset by recency (oldest = 0 … newest = count-1), tie-broken by
        // id so photos that share a creationDate (bursts/imports) get distinct,
        // stable ranks instead of all collapsing to the same firstIndex. Precomputed
        // once into a dictionary rather than an O(n) firstIndex lookup per asset.
        let recencyRank: [String: Int] = {
            let ordered = assets.sorted {
                let l = $0.creationDate ?? .distantPast
                let r = $1.creationDate ?? .distantPast
                return l == r ? $0.id < $1.id : l < r
            }
            // First-wins so a duplicated id can't trap the scan; earliest
            // rank is the one the sort produced.
            return ordered.enumerated().reduce(into: [String: Int]()) { result, entry in
                if result[entry.element.id] == nil {
                    result[entry.element.id] = entry.offset
                }
            }
        }()

        func sharpness(_ asset: AssetSummary) -> Float { quality[asset.id]?.sharpness ?? 0.5 }
        func exposureScore(_ asset: AssetSummary) -> Float {
            guard let q = quality[asset.id] else { return 0.5 }
            var score = max(0, 1 - 2 * abs(q.luminance - 0.5))
            if q.isTooDark || q.isOverexposed { score *= 0.4 }
            return score
        }
        func resolutionScore(_ asset: AssetSummary) -> Float {
            Float(asset.pixelWidth * asset.pixelHeight) / Float(maxPixels)
        }
        func recencyScore(_ asset: AssetSummary) -> Float {
            guard assets.count > 1 else { return 1 }
            let rank = recencyRank[asset.id] ?? 0
            return Float(rank) / Float(assets.count - 1)
        }
        func composite(_ asset: AssetSummary) -> Float {
            0.35 * sharpness(asset)
            + 0.25 * exposureScore(asset)
            + 0.20 * resolutionScore(asset)
            + 0.10 * (asset.isFavorite ? 1 : 0)
            + 0.10 * recencyScore(asset)
        }

        let scored = assets.map { (asset: $0, score: composite($0)) }
        let bestScore = scored.map(\.score).max() ?? 0
        let epsilon: Float = 0.02
        let contenders = scored.filter { bestScore - $0.score <= epsilon }.map(\.asset)
        let winner = BestAssetSelector.bestByMetadata(from: contenders) ?? assets[0]

        // Attribute the win to the signal where the winner most out-scored the
        // rest, so the displayed badge matches the math.
        let others = assets.filter { $0.id != winner.id }
        let reason: BestReason
        if winner.isFavorite && !others.contains(where: { $0.isFavorite }) {
            reason = .favorite
        } else if others.isEmpty {
            reason = .bestOverall
        } else {
            func margin(_ value: (AssetSummary) -> Float) -> Float {
                value(winner) - (others.map(value).max() ?? 0)
            }
            let weighted: [(reason: BestReason, value: Float)] = [
                (.sharpest, 0.35 * margin(sharpness)),
                (.bestExposed, 0.25 * margin(exposureScore)),
                (.highestRes, 0.20 * margin(resolutionScore)),
                (.mostRecent, 0.10 * margin(recencyScore))
            ]
            reason = weighted.max { $0.value < $1.value }
                .flatMap { $0.value > 0.01 ? $0.reason : nil } ?? .bestOverall
        }
        return (winner, reason)
    }
}
