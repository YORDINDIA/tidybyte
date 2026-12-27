import SwiftUI
import SwiftData
import Photos

struct SessionStats: Sendable {
    var deletedCount: Int = 0
    var keptCount: Int = 0
    var organizedCount: Int = 0
    var skippedCount: Int = 0
    var deletedBytes: Int64 = 0

    static let empty = SessionStats()
}

struct SwipeUndoEntry: Sendable {
    let asset: AssetSummary
    let decision: SwipeDecision
    let albumId: String?
}

@Observable
@MainActor
final class SwipeSessionViewModel {
    var assets: [AssetSummary] = []
    var currentIndex: Int = 0
    var isLoading: Bool = false
    private(set) var analysisProgress: Float = 0
    private(set) var skippedAnalysisCount = 0
    private var loadGeneration = 0
    /// Counts the decks put on screen. Unlike `loadGeneration`, a cancelled
    /// load does not change it.
    private var deckGeneration = 0
    private let visionService = VisionAnalysisService()
    private let intelligence = LocalPhotoIntelligence()
    private var cardReason: (asset: AssetSummary, text: String)?
    var reviewReason: String? {
        guard cardReason?.asset == currentAsset else { return nil }
        return cardReason?.text
    }

    func refreshReviewReason() async {
        cardReason = nil
        guard let asset = currentAsset, !showCompletion, await intelligence.isAvailable() else { return }
        let epoch = ScanResults.epoch
        do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
        guard !Task.isCancelled, currentAsset == asset else { return }
        // Not `fetchAssets`: that waits behind any library-wide scan in flight,
        // which on a large library holds the hint back for minutes.
        let current = await fetchDetails(for: [asset.id])[asset.id]
        guard !Task.isCancelled, current == asset else { return }
        let image = asset.mediaType == .photo && !asset.isScreenshot
            ? await photoService.loadAnalysisImage(for: asset.id, targetSize: CGSize(width: 512, height: 512))?.cgImage : nil
        let reason = await intelligence.reviewReason(asset: asset, image: image)
        guard !Task.isCancelled else { return }
        applyReviewReason(reason, for: asset, epoch: epoch)
    }

    func applyReviewReason(_ reason: String?, for asset: AssetSummary, epoch: Int) {
        guard currentAsset == asset, epoch == ScanResults.epoch, !showCompletion else { return }
        if let reason { cardReason = (asset, reason) }
    }
    private(set) var hasLoadedInitialAssets = false
    var sessionStats: SessionStats = .empty
    var showCompletion: Bool = false
    var showAlbumPicker: Bool = false
    var pendingKeepAsset: AssetSummary?
    var errorMessage: String?
    struct DeletionFailure {
        let error: Error
        var ids: Set<String>

        var message: String {
            SwipeSessionViewModel.deletionFailureMessage(count: ids.count, error: error)
        }
    }

    /// Separate from `errorMessage` so the completion screen's delete-confirmation
    /// alert doesn't collide with the still-mounted SwipeSessionView error alert
    /// (two `.alert(isPresented:)` bound to the same flag fight over presentation).
    var deletionFailure: DeletionFailure?
    var allPhotosAlreadySwiped: Bool = false
    var isPerformingMutation = false
    var pendingDeletionIds: [String] = []
    /// Per-id sizes for pending deletions, captured at swipe time. `assets`
    /// excludes pending ids after a reload (`deckAssets`), so commit-time sizes
    /// can't be rebuilt from `assets` alone — this map survives reloads and
    /// fills the gap. It holds exactly the ids in `pendingDeletionIds`.
    var pendingDeletionSizeById: [String: Int64] = [:]
    private var pendingDeletionAssetById: [String: AssetSummary] = [:]
    var pendingDeletionBytes: Int64 { pendingDeletionSizeById.values.reduce(0, +) }
    var isDeletingBatch = false
    var deletionCommitted = false
    /// Session-scoped exact accounting of what the photo library confirmed as
    /// deleted, across all commit attempts. `sessionStats` stays optimistic
    /// while a batch is pending; these replace it at commit/discard time so a
    /// partial failure can neither double-count nor wipe earlier successes.
    private(set) var committedDeletionCount = 0
    private(set) var committedDeletionBytes: Int64 = 0

    /// True when deletions are awaiting commit. Gates exits from the session and
    /// completion flow so pending deletions are never dropped silently (SWIPE-02).
    /// Keyed on the pending ids alone: `deletionCommitted` stays true after a
    /// batch commits, so swipes made after that commit must still count as pending.
    var hasPendingDeletions: Bool {
        !pendingDeletionIds.isEmpty
    }

    /// The user chose "Keep for Later": the marks stay saved with the deck, so
    /// leaving no longer needs a Delete or Keep All Items decision.
    private(set) var marksSavedForLater = false

    /// True when leaving would need the user to decide on the marked photos.
    /// A saved deck keeps its marks across quits, so "Keep for Later" ends the
    /// need; an unsaved deck (no `deckKey`) would lose them.
    var needsDeletionDecision: Bool {
        hasPendingDeletions && !(marksSavedForLater && deckKey != nil)
    }

    func keepMarksForLater() {
        marksSavedForLater = true
    }

    /// Every photo in this saved deck has a decision. Reopening shows the
    /// finished state with Start Over instead of the cards.
    private(set) var deckFinished = false

    /// A saved deck with nothing left to swipe, that Start Over can refill.
    /// Not Swiped Yet and Largest First hide photos by the app-wide swipe
    /// history, which only Settings resets.
    var canStartOver: Bool {
        guard deckKey != nil, filter != .notSwipedYet, filter != .largestFirst else { return false }
        return deckFinished || (!assets.isEmpty && !hasMoreCards)
    }
    /// Marks are read back from the store once per session; later loads keep
    /// the in-memory list, which the store mirrors.
    private var restoredSavedMarks = false

    /// Set when an external launch (deep link / widget / intent) asked for a new
    /// session while this one still held uncommitted deletions. SwipeSessionView
    /// observes it and pushes the completion review instead of tearing the
    /// session down (A1). Observable (not ignored) precisely so the view can
    /// watch it.
    private(set) var deletionReviewRequested = false

    /// Flags the completion review without discarding any pending state. The
    /// queued filter stays parked in `AppNavigation.pendingSwipeFilter` and is
    /// consumed by SwipeHomeView once this session is gone.
    func requestDeletionReview() {
        deletionReviewRequested = true
    }

    func clearDeletionReviewRequest() {
        deletionReviewRequested = false
    }

    /// True when the app may read the photo library (authorized or limited) —
    /// used to distinguish a permissions problem from an empty filter (SWIPE-09).
    var isPhotoLibraryAccessible: Bool {
        let status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        return status == .authorized || status == .limited
    }

    /// Why the deck is empty, when access — not the filter — is the cause.
    ///
    /// Set at the end of a load that produced no cards. `nil` means the empty
    /// deck is genuinely empty (every photo reviewed, filter has no matches),
    /// which keeps the existing "All Caught Up!" copy. Without this, a library
    /// the app cannot see and a library with nothing left to review rendered
    /// identically.
    ///
    /// Not `private(set)`: the load that sets it needs a library the simulator
    /// cannot produce (`.limited` with nothing shared), so the only way to test
    /// that `retryLoad()` clears it is to seed it. Same trade already accepted
    /// for `isLoading` and `allPhotosAlreadySwiped`.
    var emptyReason: PhotoLibraryEmptyReason?

    private(set) var undoStack: [SwipeUndoEntry] = []

    /// Every asset ID this session asked the image manager to cache. Tracked so
    /// the advance path can release images that fell out of the visible +
    /// prefetch window (SWIPE-01).
    private var cachedAssetIDs: Set<String> = []

    /// Pixel size of the deck's render area, published by `SwipeCardDeck` on
    /// every geometry change (deck size × display scale). Every image request
    /// this session makes — the first window, the on-advance prefetch, and the
    /// cache release — is sized from this, so the decode target follows the deck
    /// through a live resize (fold, unfold, Split View, Stage Manager) instead
    /// of the device screen. Stays `.zero` until the deck has laid out;
    /// prefetching waits for it rather than guessing a size.
    private(set) var renderTarget: CGSize = .zero

    /// `assets[..<detailedEnd]` hold complete summaries. The cards after it
    /// are deck listings (no file size, filename or iCloud state) until
    /// `detailUpcoming()` reaches them.
    private var detailedEnd = 0
    private var isDetailing = false
    private static let detailWindow = 40
    /// Complete summaries for deck ids. Reads PhotoKit; replaced in tests.
    var loadDetails: @Sendable ([String]) -> [String: AssetSummary]
    @ObservationIgnored var startImageCache: @MainActor ([String], CGSize) async -> Void
    @ObservationIgnored var stopImageCache: @MainActor ([String], CGSize) async -> Void
    /// Deletes a trimmed video's original and returns the ids PhotoKit
    /// confirmed deleted. Reads PhotoKit; replaced in tests.
    @ObservationIgnored var deleteTrimmedOriginal: @MainActor (String) async throws -> Set<String>
    /// Album changes for one asset id and album id. Write to PhotoKit; replaced in tests.
    @ObservationIgnored var addAssetToAlbum: @MainActor (String, String) async throws -> Void
    @ObservationIgnored var removeAssetFromAlbum: @MainActor (String, String) async throws -> Void
    let filter: SwipeFilter
    /// The saved deck this session reads and writes. Nil: memory only.
    let deckKey: String?
    let photoService: PhotoLibraryService
    let modelContext: ModelContext

    var currentAsset: AssetSummary? {
        guard currentIndex < assets.count else { return nil }
        return assets[currentIndex]
    }

    var hasMoreCards: Bool {
        currentIndex < assets.count
    }

    var visibleCards: [AssetSummary] {
        let start = currentIndex
        let end = min(currentIndex + 3, assets.count)
        guard start < end else { return [] }
        return Array(assets[start..<end])
    }

    init(filter: SwipeFilter, deckKey: String? = nil, photoService: PhotoLibraryService, modelContext: ModelContext) {
        self.filter = filter
        self.deckKey = deckKey
        self.photoService = photoService
        self.modelContext = modelContext
        self.loadDetails = { [photoService] ids in photoService.fetchSummaries(for: ids) }
        self.startImageCache = { ids, target in await photoService.startCaching(assetIds: ids, targetSize: target) }
        self.stopImageCache = { ids, target in await photoService.stopCaching(assetIds: ids, targetSize: target) }
        self.deleteTrimmedOriginal = { id in try await photoService.deleteAssets(identifiers: [id]).deletedIds }
        self.addAssetToAlbum = { id, album in
            try await photoService.addToAlbum(assetIdentifiers: [id], albumIdentifier: album)
        }
        self.removeAssetFromAlbum = { id, album in
            try await photoService.removeFromAlbum(assetIdentifiers: [id], albumIdentifier: album)
        }
    }

    func loadAssetsIfNeeded() async {
        guard !hasLoadedInitialAssets, !isLoading else { return }
        await loadAssets()
    }

    /// Clears the loaded state so the next `loadAssetsIfNeeded()` re-runs the
    /// fetch — the "Try Again" affordance for the empty state (SWIPE-09).
    func retryLoad() {
        hasLoadedInitialAssets = false
        allPhotosAlreadySwiped = false
        emptyReason = nil
        isLoading = false
    }

    private func loadAssets() async {
        isLoading = true
        loadGeneration += 1
        let token = loadGeneration
        let epoch = ScanResults.epoch
        defer { if token == loadGeneration { isLoading = false } }
        analysisProgress = 0
        skippedAnalysisCount = 0
        allPhotosAlreadySwiped = false

        let swipedIds = fetchSwipedIdentifiers()

        let fetched: [AssetSummary]
        switch filter {
        case .worstShots:
            let all = await photoService.fetchAllPhotos()
            guard !Task.isCancelled, token == loadGeneration else { return }
            let candidates = Self.collapsingBursts(all).filter(Self.isWorstShotCandidate)
            let candidateIds = candidates.map(\.id)
            // Synchronous and library-sized: keep it off the main actor.
            let phByID = await Task.detached(priority: .userInitiated) { [photoService] in
                UncheckedSendableBox(photoService.phAssetsById(candidateIds))
            }.value.value
            guard !Task.isCancelled, token == loadGeneration else { return }
            var scored: [(asset: AssetSummary, result: AestheticsResult)] = []
            for (index, asset) in candidates.enumerated() {
                guard !Task.isCancelled, token == loadGeneration else { return }
                if index % 20 == 0 { await Task.yield() }
                if let phAsset = phByID[asset.id],
                   let image = await photoService.loadAnalysisImage(for: phAsset, targetSize: CGSize(width: 512, height: 512))?.cgImage,
                   let result = await visionService.analyzeAesthetics(image: image) {
                    guard !Task.isCancelled, token == loadGeneration else { return }
                    if result.isLowQuality { scored.append((asset, result)) }
                } else if token == loadGeneration {
                    skippedAnalysisCount += 1
                }
                guard !Task.isCancelled, token == loadGeneration else { return }
                analysisProgress = Float(index + 1) / Float(max(1, candidates.count))
            }
            guard !Task.isCancelled, token == loadGeneration else { return }
            guard epoch == ScanResults.epoch else {
                // `errorMessage` is a String handed to a banner, so it has to be
                // looked up where it is built — nothing downstream can localize it.
                errorMessage = L10n.string("Your library changed during analysis. Try Worst Shots again.")
                hasLoadedInitialAssets = true
                return
            }
            fetched = scored.sorted(by: Self.worstShotOrder).map(\.asset)
        case .notSwipedYet:
            let allAssets = await photoService.fetchDeckListing(filter: .allMedia)
            let filtered = Self.unswipedDeck(allAssets, swipedIds: swipedIds)
            if filtered.isEmpty && !allAssets.isEmpty {
                allPhotosAlreadySwiped = true
            }
            fetched = filtered
        case .largestFirst:
            // Complete summaries (sizes included) through the resource cache.
            // The whole-library fetch keeps the change baseline broad.
            let allAssets = await photoService.fetchAssets(filter: .allMedia)
            guard !Task.isCancelled, token == loadGeneration else { return }
            fetched = Self.largestFirstDeck(allAssets, swipedIds: swipedIds)
            if fetched.isEmpty && !allAssets.isEmpty {
                allPhotosAlreadySwiped = true
            }
        default:
            fetched = await photoService.fetchDeckListing(filter: filter)
        }

        // One card per burst, like the Photos app: the frames are near copies
        // and belong to the Bursts tool. An explicit id list is left alone.
        let deck: [AssetSummary]
        switch filter {
        case .customAssetIds(let ids):
            // The tool's on-screen order, not PhotoKit's.
            deck = Self.ordered(fetched, by: ids)
        case .notSwipedYet, .largestFirst: // collapsed above
            deck = fetched
        default:
            deck = Self.collapsingBursts(fetched)
        }
        guard !Task.isCancelled, token == loadGeneration else { return }
        // A saved deck resumes: photos it already decided stay out, and its
        // delete marks come back as pending.
        var undecided = deck
        if let deckKey {
            let saved = SwipeDeckStore.savedDecisions(deckKey: deckKey, context: modelContext)
            if !restoredSavedMarks {
                await restoreSavedMarks(saved, generation: token)
                guard !Task.isCancelled, token == loadGeneration else { return }
            }
            undecided = Self.undecidedDeck(deck, decided: Set(saved.map(\.assetId)))
            deckFinished = !deck.isEmpty && undecided.isEmpty
        }
        var listed = Self.deckAssets(undecided, excludingPending: pendingDeletionIds)
        // Only ask PhotoKit for a census when the deck came out empty: on a deck
        // with cards the answer cannot change anything, and the count is a real
        // fetch. This is the one place that can tell "no photos left to review"
        // from "the library is invisible to us" (SWIPE-09).
        let reason: PhotoLibraryEmptyReason?
        if listed.isEmpty {
            reason = PhotoLibraryEmptyReason.resolve(
                status: PhotoPermissionState(
                    authorizationStatus: PHPhotoLibrary.authorizationStatus(for: .readWrite)
                ),
                totalAssetCount: await photoService.totalAssetCount()
            )
        } else {
            reason = nil
        }
        if filter == .worstShots || filter == .largestFirst {
            // Built from complete summaries already.
            detailedEnd = listed.count
        } else {
            // The listing has no file sizes or iCloud state; fill them in for
            // the first cards before showing any.
            let firstDetails = Self.detailRange(startingAt: 0, count: listed.count)
            let ids = listed[firstDetails].map(\.id)
            let details = await fetchDetails(for: ids)
            guard !Task.isCancelled, token == loadGeneration else { return }
            Self.apply(details, to: &listed, in: firstDetails)
            detailedEnd = firstDetails.upperBound
        }
        guard !Task.isCancelled, token == loadGeneration else { return }
        emptyReason = reason
        assets = listed
        currentIndex = 0
        // Undo entries point into the old deck; after a reload they would
        // rewind to cards that are no longer in it.
        undoStack.removeAll()
        deckGeneration += 1
        hasLoadedInitialAssets = true
        isLoading = false

        // Pre-cache the first window in the background (matches advance()).
        // Sized from the deck's own render target: if the deck has not measured
        // itself yet this is a no-op, and the deck's first geometry change runs
        // it rather than prefetching at a guessed size.
        prefetchUpcoming(includingCurrent: true)
    }

    func cancelLoading() {
        loadGeneration += 1
        isLoading = false
    }

    /// The deck without the photos this saved deck already decided.
    nonisolated static func undecidedDeck(_ deck: [AssetSummary], decided: Set<String>) -> [AssetSummary] {
        guard !decided.isEmpty else { return deck }
        return deck.filter { !decided.contains($0.id) }
    }

    /// Puts the deck's saved delete marks back on the pending list and rebuilds
    /// the tally. A marked photo that is gone from the library is dropped.
    private func restoreSavedMarks(_ saved: [SavedSwipeDecision], generation: Int) async {
        guard deckKey != nil else { return }
        let markedIds = saved.filter { $0.decision == .marked }.map(\.assetId)
        let hadFullAccess = SavedScanStore.canTrustLibrary()
        let summaries = markedIds.isEmpty ? [:] : await fetchDetails(for: markedIds)
        guard !Task.isCancelled, generation == loadGeneration else { return }
        restoredSavedMarks = true
        SwipeDeckStore.pruneMissingMarks(requested: Set(markedIds), found: Set(summaries.keys),
                                         hadFullAccess: hadFullAccess, context: modelContext)
        var pending = Set(pendingDeletionIds)
        for id in markedIds {
            guard let summary = summaries[id], pending.insert(id).inserted else { continue }
            pendingDeletionIds.append(id)
            pendingDeletionSizeById[id] = summary.fileSize
            pendingDeletionAssetById[id] = summary
        }
        let counts = saved.reduce(into: [SwipeDeckDecision: Int]()) { counts, entry in
            if let kind = entry.decision { counts[kind, default: 0] += 1 }
        }
        sessionStats.deletedCount = pendingDeletionIds.count
        sessionStats.deletedBytes = pendingDeletionBytes
        sessionStats.keptCount = counts[.keep] ?? 0
        sessionStats.organizedCount = counts[.album] ?? 0
        sessionStats.skippedCount = counts[.skip] ?? 0
    }

    /// Writes one decision to the saved deck. No-op for an unsaved deck.
    private func remember(_ decision: SwipeDeckDecision, _ assetId: String) {
        guard let deckKey else { return }
        if !SwipeDeckStore.record(decision, assetId: assetId, deckKey: deckKey, context: modelContext) {
            errorMessage = L10n.string("Couldn't save your changes. Please try again.")
        }
    }

    /// Drops decisions from the saved deck (undo, unmark).
    private func forget(_ assetIds: Set<String>, matching decision: SwipeDeckDecision? = nil) {
        guard let deckKey else { return }
        if !SwipeDeckStore.remove(assetIds: assetIds, deckKey: deckKey, context: modelContext, matching: decision) {
            errorMessage = L10n.string("Couldn't save your changes. Please try again.")
        }
    }

    /// "Start Over" on a finished deck: its keep, skip and album decisions go,
    /// so every photo shows again. Delete marks stay until the user decides.
    func startOver() async {
        guard let deckKey, !isPerformingMutation else { return }
        SwipeDeckStore.remove([.keep, .skip, .album], deckKey: deckKey, context: modelContext)
        sessionStats.keptCount = 0
        sessionStats.organizedCount = 0
        sessionStats.skippedCount = 0
        deckFinished = false
        retryLoad()
        await loadAssetsIfNeeded()
    }

    nonisolated static func isWorstShotCandidate(_ asset: AssetSummary) -> Bool {
        asset.mediaType == .photo && !asset.isFavorite && !asset.isScreenshot
    }

    nonisolated static func worstShotOrder(
        _ lhs: (asset: AssetSummary, result: AestheticsResult),
        _ rhs: (asset: AssetSummary, result: AestheticsResult)
    ) -> Bool {
        if lhs.result.score != rhs.result.score { return lhs.result.score < rhs.result.score }
        if lhs.asset.creationDate != rhs.asset.creationDate {
            return (lhs.asset.creationDate ?? .distantPast) < (rhs.asset.creationDate ?? .distantPast)
        }
        return lhs.asset.id < rhs.asset.id
    }

    /// A reload ("Try Again" after the deck ran out) must not show photos that
    /// are already marked for deletion. A marked photo shown again could be
    /// kept, yet stay on the delete list and be deleted at commit.
    nonisolated static func deckAssets(_ fetched: [AssetSummary], excludingPending pending: [String]) -> [AssetSummary] {
        guard !pending.isEmpty else { return fetched }
        let pendingSet = Set(pending)
        return fetched.filter { !pendingSet.contains($0.id) }
    }

    /// True while this photo is still waiting on the batch commit, which is the
    /// only state an undo can bring it back from. `undoStack` is not
    /// authoritative on its own: a committed or discarded batch leaves its
    /// `.deleted` entries on the stack, so a caller that trusts the stack alone
    /// can accept an undo that does nothing.
    func isPendingDeletion(_ assetId: String) -> Bool {
        pendingDeletionSizeById[assetId] != nil
    }

    /// Best-available summaries for pending deletion items in mark order.
    var pendingDeletionAssets: [AssetSummary] {
        let byId = Dictionary(assets.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return pendingDeletionIds.compactMap { pendingDeletionAssetById[$0] ?? byId[$0] }
    }

    /// Resolves any pending-deletion summaries missing from in-memory caches via PhotoKit.
    func fetchPendingDeletionAssets() async -> [AssetSummary] {
        let byId = Dictionary(assets.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let missing = pendingDeletionIds.filter { pendingDeletionAssetById[$0] == nil && byId[$0] == nil }
        if !missing.isEmpty {
            let fetched = await fetchDetails(for: missing)
            for (id, summary) in fetched {
                pendingDeletionAssetById[id] = summary
            }
        }
        return pendingDeletionAssets
    }

    /// The review sheet can have fewer summaries than pending marks when access changes.
    /// Only visible, still-marked items can be selected for this confirmation.
    func reviewedDeletionIDs(in summaries: [AssetSummary]) -> Set<String> {
        Set(pendingDeletionIds).intersection(summaries.map(\.id))
    }

    /// Removes the given IDs from the pending deletion batch without marking them as skipped.
    func applyDeletionReview(keeping keptIds: Set<String>) {
        guard !keptIds.isEmpty else { return }
        var removedIds = Set<String>()
        for id in keptIds {
            guard let removedSize = pendingDeletionSizeById.removeValue(forKey: id) else { continue }
            removedIds.insert(id)
            pendingDeletionAssetById.removeValue(forKey: id)
            sessionStats.deletedCount = max(0, sessionStats.deletedCount - 1)
            sessionStats.deletedBytes = max(0, sessionStats.deletedBytes - removedSize)
        }
        guard !removedIds.isEmpty else { return }
        forget(removedIds, matching: .marked)
        pendingDeletionIds.removeAll { removedIds.contains($0) }
        removeFromRetry(removedIds)
        undoStack.removeAll { $0.decision == .deleted && removedIds.contains($0.asset.id) }
    }

    private func removeFromRetry(_ ids: Set<String>) {
        guard var failure = deletionFailure, !failure.ids.isDisjoint(with: ids) else { return }
        failure.ids.subtract(ids)
        deletionFailure = failure.ids.isEmpty ? nil : failure
    }

    func unmarkPendingDeletion(id: String) {
        applyDeletionReview(keeping: [id])
    }

    /// A keep, file or skip always wins over an earlier delete mark for the
    /// same photo. Without this, a kept photo would still be deleted at commit.
    private func unmarkPendingDeletion(_ asset: AssetSummary) {
        guard let removedSize = pendingDeletionSizeById.removeValue(forKey: asset.id) else { return }
        pendingDeletionAssetById.removeValue(forKey: asset.id)
        pendingDeletionIds.removeAll { $0 == asset.id }
        removeFromRetry([asset.id])
        sessionStats.deletedCount = max(0, sessionStats.deletedCount - 1)
        sessionStats.deletedBytes = max(0, sessionStats.deletedBytes - removedSize)
    }

    /// One card per burst, without anything already swiped. Collapse before the
    /// swipe filter: filtering first lets a reviewed keeper's unreviewed
    /// siblings win the next session's collapse and return. Burst-level
    /// exclusion covers a keeper that changed since the review — any burst with
    /// a recorded frame is done.
    nonisolated static func unswipedDeck(_ allAssets: [AssetSummary], swipedIds: Set<String>) -> [AssetSummary] {
        let collapsed = collapsingBursts(allAssets)
        let swipedBurstIds = Set(allAssets.filter { swipedIds.contains($0.id) }.compactMap(\.burstIdentifier))
        return collapsed.filter {
            !swipedIds.contains($0.id) && ($0.burstIdentifier.map { !swipedBurstIds.contains($0) } ?? true)
        }
    }

    /// `assets` in the order of `ids`. Ids PhotoKit no longer has are skipped.
    nonisolated static func ordered(_ assets: [AssetSummary], by ids: [String]) -> [AssetSummary] {
        let rank = Dictionary(ids.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        return assets.sorted { (rank[$0.id] ?? .max) < (rank[$1.id] ?? .max) }
    }

    /// The Largest First deck: unswiped items, biggest file first. An unknown
    /// size (0) goes last.
    nonisolated static func largestFirstDeck(_ allAssets: [AssetSummary], swipedIds: Set<String>) -> [AssetSummary] {
        MediaSortOrder.largest.sorted(unswipedDeck(allAssets, swipedIds: swipedIds)) { $0 }
    }

    /// Keeps one frame per burst: the user's pick, then iPhone's pick, then
    /// the first frame. Order of the list is kept.
    nonisolated static func collapsingBursts(_ assets: [AssetSummary]) -> [AssetSummary] {
        var keeper: [String: AssetSummary] = [:]
        for asset in assets {
            guard let burst = asset.burstIdentifier else { continue }
            if let current = keeper[burst], current.burstPick >= asset.burstPick { continue }
            keeper[burst] = asset
        }
        return assets.filter { asset in
            guard let burst = asset.burstIdentifier else { return true }
            return keeper[burst]?.id == asset.id
        }
    }

    func swipeLeft() {
        guard let asset = currentAsset, !isPerformingMutation else { return }
        // Deletions are deferred and only committed when the user confirms. We
        // intentionally do NOT write a SwipeRecord here: if the user discards the
        // mark, the photo was never deleted and must reappear next session rather
        // than being silently hidden by the "Not Swiped Yet" filter. The saved
        // deck keeps the mark itself (`remember(.marked, ...)`).
        if !pendingDeletionIds.contains(asset.id) {
            pendingDeletionIds.append(asset.id)
            pendingDeletionSizeById[asset.id] = asset.fileSize
            pendingDeletionAssetById[asset.id] = asset
            sessionStats.deletedCount += 1
            sessionStats.deletedBytes += asset.fileSize
            undoStack.append(SwipeUndoEntry(asset: asset, decision: .deleted, albumId: nil))
            remember(.marked, asset.id)
            marksSavedForLater = false
        }
        advance()
    }

    /// Plain keep: no album picker, no interruption. Filing into an album is
    /// an explicit up-swipe or album-button action (`keepWithAlbum`).
    func swipeRight() {
        // Guard against a second keep overwriting one that is still awaiting
        // album selection behind the presented sheet.
        guard let asset = currentAsset, pendingKeepAsset == nil, !isPerformingMutation else { return }
        unmarkPendingDeletion(asset)
        sessionStats.keptCount += 1
        undoStack.append(SwipeUndoEntry(asset: asset, decision: .kept, albumId: nil))
        upsertSwipeRecord(asset: asset, decision: .kept)
        remember(.keep, asset.id)
        advance()
    }

    /// Opens the album picker for the top card. Invoked by the up-swipe gesture
    /// and the action-bar album button — filing a photo is an explicit intent,
    /// never a side effect of keeping it.
    func keepWithAlbum() {
        // Guard against a second filing request overwriting one that is still
        // awaiting album selection.
        guard let asset = currentAsset, pendingKeepAsset == nil, !isPerformingMutation else { return }
        pendingKeepAsset = asset
        showAlbumPicker = true
    }

    /// Adds the pending keep to the album. Returns nil on success, or a
    /// user-facing error message on failure — AlbumPickerSheet presents it in
    /// its own alert, because an error written to `errorMessage` here would
    /// render in an alert *behind* the presented sheet and never be seen (B4).
    func addToAlbum(albumId: String) async -> String? {
        // A nil pending asset or an in-flight add is a real failure, not a
        // success: returning nil would make the picker record recents and
        // dismiss as if the photo had been filed.
        guard let asset = pendingKeepAsset else { return L10n.string("No photo is waiting to be filed. Dismiss and try again.") }
        guard !isPerformingMutation else { return L10n.string("Still adding — please wait a moment and try again.") }
        isPerformingMutation = true
        defer { isPerformingMutation = false }

        do {
            try await addAssetToAlbum(asset.id, albumId)
            unmarkPendingDeletion(asset)
            sessionStats.organizedCount += 1
            undoStack.append(SwipeUndoEntry(asset: asset, decision: .addedToAlbum, albumId: albumId))
            upsertSwipeRecord(asset: asset, decision: .addedToAlbum, albumId: albumId)
            remember(.album, asset.id)
            pendingKeepAsset = nil
            showAlbumPicker = false
            advance()
            return nil
        } catch {
            return L10n.format("Failed to add to album: %@", error.localizedDescription)
        }
    }

    /// Aborts a keep that is still awaiting album selection. Invoked when the album
    /// picker is dismissed by any means. If the user swiped the sheet down (or tapped
    /// outside) instead of choosing an album or tapping Skip, the keep must be
    /// cancelled — otherwise `pendingKeepAsset` stays set and permanently blocks
    /// `swipeRight()`'s guard. The card stays on top (we never advanced) so the user
    /// can decide again. No-op if a clean exit (addToAlbum/skipKeep) already cleared it.
    func cancelPendingKeep() {
        guard pendingKeepAsset != nil else { return }
        pendingKeepAsset = nil
    }

    /// "Keep Without Album": the user swiped up to keep the photo, then chose
    /// no album. Recorded as a keep, not a skip.
    func skipKeep() {
        guard let asset = pendingKeepAsset, !isPerformingMutation else { return }
        unmarkPendingDeletion(asset)
        sessionStats.keptCount += 1
        undoStack.append(SwipeUndoEntry(asset: asset, decision: .kept, albumId: nil))
        upsertSwipeRecord(asset: asset, decision: .kept)
        remember(.keep, asset.id)
        pendingKeepAsset = nil
        showAlbumPicker = false
        advance()
    }

    func skip() {
        guard let asset = currentAsset, !isPerformingMutation else { return }
        unmarkPendingDeletion(asset)
        sessionStats.skippedCount += 1
        undoStack.append(SwipeUndoEntry(asset: asset, decision: .skipped, albumId: nil))
        upsertSwipeRecord(asset: asset, decision: .skipped)
        remember(.skip, asset.id)
        advance()
    }

    private func undoDeletion(_ asset: AssetSummary) -> Bool {
        undoStack.removeLast()
        // A partial commit may already have deleted this card.
        guard isPendingDeletion(asset.id) else { return false }
        unmarkPendingDeletion(asset)
        currentIndex = max(0, currentIndex - 1)
        forget([asset.id], matching: .marked)
        return true
    }

    /// Both the deck and the last-card button confirm only a completed undo.
    func undo(onSuccess: @MainActor () -> Void = { HapticHelper.impact(.light) }) async {
        // The album picker is presented on top of the deck — rewinding the deck
        // underneath the sheet would desync the card the user is choosing an
        // album for (SWIPE-06).
        //
        // Undo is also blocked while a commit is in flight — rewinding into
        // the captured batch would show a "restored" card that is actually
        // being deleted right now (B2).
        guard let entry = undoStack.last, !isPerformingMutation, !showAlbumPicker,
              !isDeletingBatch else { return }

        switch entry.decision {
        case .deleted:
            guard undoDeletion(entry.asset) else { return }
        case .addedToAlbum:
            guard let albumId = entry.albumId else { return }
            isPerformingMutation = true
            defer { isPerformingMutation = false }
            let generation = deckGeneration
            do {
                try await removeAssetFromAlbum(entry.asset.id, albumId)
                // The photo left the album whatever happened to the deck.
                sessionStats.organizedCount = max(0, sessionStats.organizedCount - 1)
                deleteSwipeRecord(for: entry.asset.id)
                forget([entry.asset.id])
                // A reload during the await emptied the stack and replaced the deck.
                guard generation == deckGeneration, !undoStack.isEmpty else { return }
                undoStack.removeLast()
                currentIndex = max(0, currentIndex - 1)
            } catch {
                errorMessage = L10n.format("Failed to undo album change: %@", error.localizedDescription)
                return
            }
        case .skipped:
            undoStack.removeLast()
            sessionStats.skippedCount = max(0, sessionStats.skippedCount - 1)
            currentIndex = max(0, currentIndex - 1)
            deleteSwipeRecord(for: entry.asset.id)
            forget([entry.asset.id])
        case .kept:
            undoStack.removeLast()
            sessionStats.keptCount = max(0, sessionStats.keptCount - 1)
            currentIndex = max(0, currentIndex - 1)
            deleteSwipeRecord(for: entry.asset.id)
            forget([entry.asset.id])
        }
        onSuccess()
    }

    // MARK: - Trim

    /// Replace Original from the trim editor: the clip is already saved, so
    /// delete the original now (one iOS prompt) and take it out of the deck.
    /// Returns false when the original stays (Don't Allow, or a failure).
    ///
    /// The card is removed, not advanced past: Undo steps `currentIndex` back
    /// by one, and an advance would leave the deleted original under it.
    func replaceCurrentWithTrimmedClip(_ trim: TrimResult, originalId: String) async -> Bool {
        guard currentAsset?.id == originalId, !isPerformingMutation, !isDeletingBatch else { return false }
        isPerformingMutation = true
        defer { isPerformingMutation = false }
        let deleted: Bool
        do {
            deleted = try await deleteTrimmedOriginal(originalId).contains(originalId)
        } catch {
            if case PhotoServiceError.userDeclined = error { return false }
            errorMessage = L10n.format("Couldn't delete the original: %@", error.localizedDescription)
            return false
        }
        guard deleted, let index = assets.firstIndex(where: { $0.id == originalId }) else { return false }

        // Exact tallies, like a committed batch: the original is gone, and
        // what it freed is its size minus the clip that replaces it.
        committedDeletionCount += 1
        committedDeletionBytes += trim.freedBytes
        sessionStats.deletedCount = committedDeletionCount + pendingDeletionIds.count
        sessionStats.deletedBytes = committedDeletionBytes + pendingDeletionBytes
        CleanupLedger.shared.record(kind: .swipe, itemCount: 1, freedBytes: trim.freedBytes)

        assets.remove(at: index)
        if index < detailedEnd { detailedEnd -= 1 }
        if deckKey != nil {
            SwipeDeckStore.removeEverywhere(assetIds: [originalId], context: modelContext)
        }
        recordSavedClip(clipId: trim.clipId)

        if currentIndex >= assets.count {
            showCompletion = true
        } else {
            detailVisibleCards()
            prefetchUpcoming(includingCurrent: true)
            detailUpcoming()
        }
        return true
    }

    /// The clip is a video the user made on purpose: mark it kept so Not
    /// Swiped Yet does not offer it for review later.
    func recordSavedClip(clipId: String) {
        upsertSwipeRecord(assetId: clipId, decision: .kept)
    }

    func commitDeletions(only reviewed: Set<String>? = nil) async {
        guard !isDeletingBatch else { return }
        // A saved deck's marks can change in another deck while this one waits:
        // a keep there clears the mark here. Delete only what is still marked.
        if let deckKey {
            let stillMarked = SwipeDeckStore.markedIds(deckKey: deckKey, context: modelContext)
            applyDeletionReview(keeping: Set(pendingDeletionIds).subtracting(stillMarked))
        }
        let batch = reviewed.map { selected in pendingDeletionIds.filter(selected.contains) } ?? pendingDeletionIds
        guard !batch.isEmpty else { return }
        isDeletingBatch = true
        deletionFailure = nil
        // Sizes come from the in-memory session assets (no re-fetch): only ids
        // the library confirms as deleted are counted, so assets that vanished
        // externally before commit can't overstate "Storage Freed" (SWIPE-08).
        // Merged with pre-exclusion pending sizes: after a reload `assets`
        // drops pending ids (`deckAssets`), so rebuilding from `assets` alone
        // reports zero freed bytes for them.
        let sizeById = pendingDeletionSizeById
        // Ids this batch sends. A swipe made while the request is in flight
        // joins `pendingDeletionIds` and must survive the success path.
        let requestedIds = Set(batch)
        do {
            let result = try await photoService.deleteAssets(identifiers: batch)
            let confirmedIds = result.deletedIds
            let freedBytes = confirmedIds.reduce(Int64(0)) { sum, id in sum + (sizeById[id] ?? 0) }
            committedDeletionCount += confirmedIds.count
            committedDeletionBytes += freedBytes
            CleanupLedger.shared.record(kind: .swipe, deletedIds: confirmedIds, sizeOf: { sizeById[$0] ?? 0 })
            deletionCommitted = true
            pendingDeletionIds.removeAll { requestedIds.contains($0) }
            for id in requestedIds {
                pendingDeletionSizeById.removeValue(forKey: id)
                pendingDeletionAssetById.removeValue(forKey: id)
            }
            HapticHelper.notification(.success)
        } catch is CancellationError {
            // A cancel is not a failure: nothing was deleted, so stay quiet
            // instead of reporting "Failed to delete N photos". The pending
            // list stays, exactly as for "Don't Allow".
        } catch let error as PhotoServiceError {
            // Partial failure: some assets WERE deleted. Reconcile state to the
            // survivors first, then surface an honest retry message (B6).
            var handled = false
            if let result = error.deletionOutcome {
                let succeededIds = result.removedIds
                // Bytes from the pre-delete size map — a post-delete fetch of
                // these ids is empty (they are gone), which is what inflated
                // pendingDeletionBytes before (B6).
                // Like the success path, only pre-delete-existing ids count —
                // externally-vanished ids clear from pending but add no bytes.
                let confirmedSucceeded = result.deletedIds
                let succeededBytes = confirmedSucceeded.reduce(Int64(0)) { sum, id in sum + (sizeById[id] ?? 0) }
                committedDeletionCount += confirmedSucceeded.count
                committedDeletionBytes += succeededBytes
                CleanupLedger.shared.record(kind: .swipe, deletedIds: confirmedSucceeded, sizeOf: { sizeById[$0] ?? 0 })
                pendingDeletionIds.removeAll { succeededIds.contains($0) }
                for id in succeededIds {
                    pendingDeletionSizeById.removeValue(forKey: id)
                    pendingDeletionAssetById.removeValue(forKey: id)
                }
                deletionCommitted = requestedIds.isDisjoint(with: pendingDeletionIds)
                // The per-item retry may have cleared the batch entirely —
                // that's success, not an error.
                handled = deletionCommitted
                if handled { HapticHelper.notification(.success) }
            }
            // "Don't Allow" is the user's choice, not a failure: the pending
            // list stays so they can confirm again.
            if !handled, case .userDeclined = error { handled = true }
            if !handled {
                recordDeletionFailure(error, requested: requestedIds)
            }
        } catch {
            recordDeletionFailure(error, requested: requestedIds)
        }
        // A partial result may also contain items already absent from Photos.
        sessionStats.deletedCount = committedDeletionCount + pendingDeletionIds.count
        sessionStats.deletedBytes = committedDeletionBytes + pendingDeletionBytes
        // Deleted photos leave every saved deck; the rest stay marked.
        if deckKey != nil {
            SwipeDeckStore.removeEverywhere(assetIds: requestedIds.subtracting(pendingDeletionIds), context: modelContext)
        }
        isDeletingBatch = false
    }

    /// Retrying a reviewed batch must never include unreviewed or newly marked items.
    private func recordDeletionFailure(_ error: Error, requested: Set<String>) {
        let remaining = requested.intersection(pendingDeletionIds)
        guard !remaining.isEmpty else { return }
        deletionFailure = DeletionFailure(error: error, ids: remaining)
    }

    /// One place for the failure copy, so the two catch paths above cannot
    /// drift apart, and the plural form goes through the catalog instead of an
    /// appended "s".
    nonisolated static func deletionFailureMessage(count: Int, error: Error) -> String {
        L10n.format(
            "Failed to delete %lld photo: %@",
            fallback: "Failed to delete %lld photos: %@",
            count,
            error.localizedDescription
        )
    }

    func discardPendingDeletions() {
        deletionFailure = nil
        // Pending deletions have no swipe records, only the saved deck's marks,
        // which go with them. Deletions the library already confirmed stay in
        // the stats; only the optimistic pending tally goes.
        sessionStats.deletedCount = committedDeletionCount
        sessionStats.deletedBytes = committedDeletionBytes
        forget(Set(pendingDeletionIds), matching: .marked)
        pendingDeletionIds.removeAll()
        pendingDeletionSizeById.removeAll()
        pendingDeletionAssetById.removeAll()
    }

    /// Releases every image this session asked the image manager to cache.
    /// Safe to call multiple times; used on the plain-back dismiss path and by
    /// `endSession` so a session never leaves images pinned in the cache (SWIPE-01).
    func stopAllCaching() async {
        cachedAssetIDs.removeAll()
        await photoService.stopAllCaching()
    }

    /// Called by `SwipeCardDeck` whenever its measured size (or the display
    /// scale) changes. An unchanged target is a no-op, so an ordinary layout
    /// pass cannot restart the prefetch. On a real change — a fold, unfold, or
    /// any resize — the entries cached at the old size are released at that
    /// size (PhotoKit matches on `targetSize`) and the visible window is
    /// re-cached at the new one, so the deck stops decoding for the old pose.
    func updateRenderTarget(_ target: CGSize) {
        guard target != renderTarget, target.width > 0, target.height > 0 else { return }
        let previous = renderTarget
        renderTarget = target
        if previous != .zero, !cachedAssetIDs.isEmpty {
            let releasing = Array(cachedAssetIDs)
            cachedAssetIDs.removeAll()
            Task {
                await stopImageCache(releasing, previous)
            }
        }
        prefetchUpcoming(includingCurrent: true)
    }

    func endSession() async {
        await stopAllCaching()
        showCompletion = true
    }

    // MARK: - Private

    private func advance() {
        currentIndex += 1
        if currentIndex >= assets.count {
            showCompletion = true
        } else {
            detailVisibleCards()
            // Pre-cache upcoming images
            prefetchUpcoming(includingCurrent: false)
            detailUpcoming()
        }
        // Release images that fell out of the visible + prefetch window so a
        // long session doesn't pin hundreds of images in the cache (SWIPE-01).
        releaseCachedAssetsOutsideWindow()
    }

    /// Replaces deck listings with complete summaries ahead of the current
    /// card, a window at a time, so a card has its file size and iCloud state
    /// before it is shown.
    private func detailUpcoming() {
        guard !isDetailing, detailedEnd < assets.count,
              detailedEnd - currentIndex < Self.detailWindow / 2 else { return }
        let range = Self.detailRange(startingAt: detailedEnd, count: assets.count)
        let ids = assets[range].map(\.id)
        let token = loadGeneration
        isDetailing = true
        Task {
            let details = await fetchDetails(for: ids)
            isDetailing = false
            guard token == loadGeneration else { return }
            Self.apply(details, to: &assets, in: range)
            detailedEnd = max(detailedEnd, range.upperBound)
            detailUpcoming()
        }
    }

    /// The window normally stays far ahead of the deck. If a fast run of
    /// swipes outruns it, the cards on screen are filled in here, on the spot,
    /// so no decision is recorded against a listing (which has no file size).
    private func detailVisibleCards() {
        let visibleEnd = min(currentIndex + 3, assets.count)
        guard detailedEnd < visibleEnd else { return }
        let range = detailedEnd..<visibleEnd
        Self.apply(loadDetails(assets[range].map(\.id)), to: &assets, in: range)
        detailedEnd = visibleEnd
    }

    /// `loadDetails`, off the main actor.
    private func fetchDetails(for ids: [String]) async -> [String: AssetSummary] {
        await Task.detached(priority: .userInitiated) { [loadDetails] in loadDetails(ids) }.value
    }

    /// Both the initial fetch and lookahead read at most one window of resources.
    static func detailRange(startingAt start: Int, count: Int) -> Range<Int> {
        start..<(start + min(detailWindow, count - start))
    }

    nonisolated static func apply(_ details: [String: AssetSummary], to deck: inout [AssetSummary], in range: Range<Int>) {
        for index in range where index < deck.count {
            if let detail = details[deck[index].id] { deck[index] = detail }
        }
    }

    /// How many cards, from the current one, keep a prefetched image. Each is a
    /// card-sized decode, so a wider window costs memory on every card.
    static let prefetchWindow = 4

    /// Caches the images the deck is about to show, at the deck's own size.
    /// The window matches `releaseCachedAssetsOutsideWindow`'s, so a card is
    /// never released while it is still about to be shown. Sized from
    /// `renderTarget`: with no measured deck there is nothing to size against,
    /// and the deck's first geometry change re-runs this.
    private func prefetchUpcoming(includingCurrent: Bool) {
        guard renderTarget != .zero else { return }
        let start = includingCurrent ? currentIndex : currentIndex + 1
        let end = min(max(currentIndex, 0) + Self.prefetchWindow, assets.count)
        guard start < end else { return }
        let ids = Array(assets[start..<end].map(\.id))
        guard !ids.isEmpty else { return }
        cachedAssetIDs.formUnion(ids)
        let target = renderTarget
        Task {
            await startImageCache(ids, target)
        }
    }

    /// Stops caching every asset that is no longer in the visible + prefetch
    /// window `[currentIndex, currentIndex + prefetchWindow)` (SWIPE-01).
    private func releaseCachedAssetsOutsideWindow() {
        let windowEnd = min(currentIndex + Self.prefetchWindow, assets.count)
        guard currentIndex < windowEnd else { return }
        let window = Set(assets[currentIndex..<windowEnd].map(\.id))
        let stale = cachedAssetIDs.subtracting(window)
        // Nothing can be cached before the deck has published a target, and
        // PhotoKit only releases an entry at the size it was cached with.
        guard !stale.isEmpty, renderTarget != .zero else { return }
        cachedAssetIDs.subtract(stale)
        let target = renderTarget
        Task {
            await stopImageCache(Array(stale), target)
        }
    }

    private func upsertSwipeRecord(asset: AssetSummary, decision: SwipeDecision, albumId: String? = nil) {
        upsertSwipeRecord(assetId: asset.id, decision: decision, albumId: albumId)
    }

    private func upsertSwipeRecord(assetId: String, decision: SwipeDecision, albumId: String? = nil) {
        let existingRecords = fetchSwipeRecords(matching: assetId)

        let record = existingRecords.first ?? SwipeRecord(
            assetLocalIdentifier: assetId,
            decision: decision,
            albumLocalIdentifier: albumId
        )

        record.decision = decision
        record.albumLocalIdentifier = albumId
        record.swipedAt = .now

        if existingRecords.isEmpty {
            modelContext.insert(record)
        }
        let duplicates = existingRecords.dropFirst()
        guard !duplicates.isEmpty else {
            save(context: "upsert swipe record")
            return
        }
        SwipeHistoryReader.whileIdle {
            for duplicate in duplicates {
                modelContext.delete(duplicate)
            }
            save(context: "upsert swipe record")
        }
    }

    private func deleteSwipeRecord(for assetId: String) {
        let records = fetchSwipeRecords(matching: assetId)
        guard !records.isEmpty else { return }
        SwipeHistoryReader.whileIdle {
            for record in records {
                modelContext.delete(record)
            }
            save(context: "delete swipe record")
        }
    }

    /// Fetches swipe records for one asset. Uses a `#Predicate` so the lookup is
    /// pushed into the store instead of loading the whole table and filtering in
    /// Swift — the previous full-table fetch was quadratic with swipe history
    /// (SWIPE-03 / APP-08).
    private func fetchSwipeRecords(matching assetId: String) -> [SwipeRecord] {
        let descriptor = FetchDescriptor<SwipeRecord>(
            predicate: #Predicate { $0.assetLocalIdentifier == assetId }
        )
        return (try? modelContext.fetch(descriptor)) ?? []
    }

    private func save(context: String) {
        do {
            try modelContext.save()
        } catch {
            // Swipe history is mission-critical: surface the failure rather than
            // letting the user believe their decisions were recorded.
            AppLog.data.error("Failed to \(context, privacy: .public): \(error.localizedDescription, privacy: .public)")
            errorMessage = L10n.string("Couldn't save your changes. Please try again.")
        }
    }

    /// All asset local identifiers with a swipe record. SwiftData on iOS 17 has
    /// no column projection (Core Data's `propertiesToFetch` has no SwiftData
    /// equivalent), so the full model is fetched and mapped — but the records
    /// themselves are tiny and this runs once per session, not per swipe.
    private func fetchSwipedIdentifiers() -> Set<String> {
        let descriptor = FetchDescriptor<SwipeRecord>()
        do {
            let records = try modelContext.fetch(descriptor)
            return Set(records.map(\.assetLocalIdentifier))
        } catch {
            AppLog.data.error("Failed to fetch swipe records: \(error.localizedDescription, privacy: .public)")
            return []
        }
    }
}
