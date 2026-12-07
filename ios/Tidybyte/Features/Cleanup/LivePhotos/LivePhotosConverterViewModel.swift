import SwiftUI
import SwiftData
import Photos

enum ConversionState {
    case idle
    case converting
    /// Step 1 done: the still is saved. The Live Photo is deleted in step 2.
    case copySaved
    case completed
    case failed(String)

    /// Idle, or failed (the Live Photo is still in the library).
    var isConvertible: Bool {
        switch self {
        case .idle, .failed: true
        case .converting, .copySaved, .completed: false
        }
    }
}

struct LivePhotoItem: Identifiable {
    let id: String
    let asset: AssetSummary
    var conversionState: ConversionState = .idle
    var savedBytes: Int64 = 0
    var replacementId: String? = nil
}

@Observable
@MainActor
final class LivePhotosConverterViewModel {
    var items: [LivePhotoItem] = []
    var isLoading = true
    private(set) var hasLoadedItems = false
    var convertingAll = false
    var errorMessage: String?
    /// Outcome of the most recent Convert All, so the view can decide the
    /// haptic/summary (COMP-09): success only when `failed == 0`.
    var lastBatch: (converted: Int, failed: Int)?
    private(set) var isCancelled = false
    /// Which step of the conversion is running, for the bottom bar.
    private(set) var phase: ReplacePhase = .idle
    /// Saved stills whose Live Photos are still in the library (the user
    /// tapped "Don't Allow"). The view offers Try Again / Remove Copies.
    /// `OriginalsCommit.commit` already settles them as kept-both in the journal.
    var keptOriginals: [PendingOriginal] = []
    /// True while a retry or Remove Copies runs, so Convert All and the
    /// swipe review stay disabled.
    private(set) var isBusy = false
    /// D2: the Convert-All loop, owned by the VM so leaving the screen can
    /// cancel it instead of letting it keep converting (and deleting originals)
    /// with no way to stop — COMP-08 was never ported to this tool.
    private var batchTask: Task<Void, Never>?

    private let photoService = PhotoLibraryService.shared

    /// List order. Newest first is the fetch order, so the default changes nothing.
    var sortOrder: MediaSortOrder = .newest {
        didSet { items = sortOrder.sorted(items, asset: \.asset) }
    }
    static let sortOptions: [MediaSortOrder] = [.newest, .oldest, .largest]

    var totalSize: Int64 {
        items.reduce(0) { $0 + $1.asset.fileSize }
    }

    var estimatedSavings: Int64 {
        // Live Photos are roughly 2x the size of stills
        items.reduce(0) { $0 + $1.asset.fileSize / 2 }
    }

    func loadIfNeeded() async {
        guard !hasLoadedItems else { return }
        await load()
    }

    func load() async {
        isLoading = true
        errorMessage = nil
        let livePhotos = await photoService.fetchLivePhotos()
        items = sortOrder.sorted(livePhotos.map { LivePhotoItem(id: $0.id, asset: $0) }, asset: \.asset)
        hasLoadedItems = true
        isLoading = false
    }

    /// Re-fetches Live Photos without toggling `isLoading`, so the existing list
    /// stays visible under the pull-to-refresh spinner instead of flashing the skeleton.
    /// D3: blocked during Convert All — replacing rows mid-batch resets every
    /// row's state and lets the user re-tap Convert on an item whose original is
    /// already deleted (guaranteed assetNotFound failure).
    func refresh(modelContext: ModelContext) async {
        await refresh(fetch: { await photoService.fetchLivePhotos() },
                      savedIDs: { await originalsWithSavedCopies(modelContext: modelContext) })
    }

    func refresh(fetch: () async -> [AssetSummary], savedIDs: () async -> Set<String>) async {
        guard !convertingAll, !isBusy else { return }
        errorMessage = nil
        let assets = await fetch()
        let saved = await savedIDs()
        // The user may have started a conversion during either read.
        guard !convertingAll, !isBusy else { return }
        items = sortOrder.sorted(assets.map { asset in
            var row = LivePhotoItem(id: asset.id, asset: asset)
            if saved.contains(asset.id) { row.conversionState = .copySaved }
            return row
        }, asset: \.asset)
        hasLoadedItems = true
    }

    /// D2: starts Convert All on a VM-owned task so leaving the screen cancels
    /// it. Idempotent while running. `ids` limits the batch to the photos the
    /// swipe review marked; nil converts every row `eligibleIds` accepts
    /// (idle, or failed and retried).
    func startConvertAll(ids: Set<String>? = nil, modelContext: ModelContext) {
        guard batchTask == nil else { return }
        batchTask = Task { [weak self] in
            await self?.convertAll(ids: ids, modelContext: modelContext)
            self?.batchTask = nil
        }
    }

    /// D2: requests cancellation of the running batch.
    func cancelConvertAll() {
        isCancelled = true
        batchTask?.cancel()
    }

    /// Live Photos that already have a still from an earlier conversion whose
    /// original was kept (a declined prompt, or a stop before the commit).
    /// They show "Copy saved" and leave the batch, so no second still is made.
    func markAlreadyConverted(modelContext: ModelContext) async {
        for id in await originalsWithSavedCopies(modelContext: modelContext) {
            if let idx = items.firstIndex(where: { $0.id == id }), items[idx].conversionState.isConvertible {
                items[idx].conversionState = .copySaved
            }
        }
    }

    private func originalsWithSavedCopies(modelContext: ModelContext) async -> Set<String> {
        let settled = CompressionJournal.settledReplacements(modelContext: modelContext)
        let existing = await photoService.existingIds(settled.map(\.copy))
        return CompressionJournal.idsWithLiveCopy(settled: settled, liveCopies: existing)
    }

    /// Step 2: delete the Live Photos of every saved still in one call (one
    /// iOS prompt). Returns how many were committed and how many failed.
    @discardableResult
    private func commitOriginals(_ pending: [PendingOriginal]) async -> (committed: Int, failed: Int) {
        guard !pending.isEmpty else { return (0, 0) }
        let outcome = await OriginalsCommit.commit(pending) { phase = $0 }
        return applyOriginalCommit(outcome)
    }

    func applyOriginalCommit(_ outcome: OriginalsCommit.Outcome) -> (committed: Int, failed: Int) {
        let indexById = Dictionary(items.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { first, _ in first })
        for item in outcome.committed {
            if let idx = indexById[item.assetId] {
                items[idx].savedBytes = max(0, item.originalSize - item.compressedSize)
                items[idx].replacementId = item.swap.replacementId
                items[idx].conversionState = .completed
            }
        }
        // A still that vanished mid-batch fails its item: the Live Photo was
        // never deleted, so the row must offer Convert again instead of sitting
        // on `.copySaved`, which has no action at all.
        for item in outcome.failed {
            if let idx = indexById[item.assetId] {
                items[idx].conversionState = .failed(OriginalsCommit.missingStillMessage)
            }
        }
        keptOriginals = outcome.kept
        return (outcome.committed.count, outcome.failed.count)
    }

    /// "Try Again" on the Originals Kept alert. Clears `keptOriginals`
    /// synchronously so the alert does not re-present.
    @discardableResult
    func retryRemovingOriginals(
        commit: @escaping @MainActor ([PendingOriginal], (ReplacePhase) -> Void) async -> OriginalsCommit.Outcome =
            OriginalsCommit.commit(_:setPhase:)
    ) -> Task<Void, Never>? {
        let pending = keptOriginals
        keptOriginals = []
        guard !pending.isEmpty else { return nil }
        isBusy = true
        return Task {
            let outcome = await commit(pending) { phase = $0 }
            _ = applyOriginalCommit(outcome)
            outcome.updateRetryError(&errorMessage, missingMessage: OriginalsCommit.missingStillMessage)
            isBusy = false
        }
    }

    /// "Remove Copies" on the Originals Kept alert: the Live Photos stay,
    /// the new stills go.
    func removeCopies() {
        let pending = keptOriginals
        keptOriginals = []
        guard !pending.isEmpty else { return }
        isBusy = true
        Task {
            let outcome = await OriginalsCommit.removeCopies(pending)
            applyRemovedCopies(outcome, to: pending)
            isBusy = false
        }
    }

    func applyRemovedCopies(_ outcome: OriginalsCommit.CopiesOutcome, to pending: [PendingOriginal]) {
        if !outcome.allCopiesRemoved { errorMessage = OriginalsCommit.copiesKeptMessage }
        let completed = Set(outcome.completed.map(\.assetId))
        let retained = Set(outcome.kept.map(\.assetId))
        let removedCopies = Set(pending.map(\.assetId)).subtracting(completed).subtracting(retained)
        items.removeAll { completed.contains($0.id) }
        for index in items.indices where removedCopies.contains(items[index].id) {
            // The original is available for conversion again after its still is removed.
            items[index].conversionState = .idle
            items[index].replacementId = nil
            items[index].savedBytes = 0
        }
        keptOriginals = outcome.kept
    }

    private func setState(_ state: ConversionState, for itemId: String) {
        // Re-lookup: the array may have shifted during an await.
        if let idx = items.firstIndex(where: { $0.id == itemId }) {
            items[idx].conversionState = state
        }
    }

    /// The rows a batch converts, in list order, narrowed to `accepted` when
    /// the swipe review passed a set. A failed row is retried: its Live Photo
    /// was never deleted.
    nonisolated static func eligibleIds(items: [LivePhotoItem], accepted: Set<String>?) -> [String] {
        items.compactMap { item -> String? in
            guard item.conversionState.isConvertible else { return nil }
            if let accepted, !accepted.contains(item.id) { return nil }
            return item.id
        }
    }

    func convertAll(ids accepted: Set<String>? = nil, modelContext: ModelContext) async {
        guard !isBusy else { return }
        errorMessage = nil
        isCancelled = false
        convertingAll = true
        // Keeps the screen awake and the batch going in the background, from
        // the first await on. Ends on every exit.
        let (session, pendingIds) = await CompressionSession.preparing(title: L10n.string("Converting Live Photos")) {
            await CompressionJournal.reconcile(modelContext: modelContext)
            await markAlreadyConverted(modelContext: modelContext)
            return Self.eligibleIds(items: items, accepted: accepted)
        }
        defer { session.end() }
        // One album pass for the whole batch instead of one predicate scan
        // per album per item inside `performConversion`.
        let albumMap = await photoService.userAlbumIdentifiers(for: Set(pendingIds))
        var saved: [PendingOriginal] = []
        var failed = 0

        /// One try at one conversion. `lastTry`: an off-screen failure now counts.
        func attempt(_ itemId: String, lastTry: Bool) async -> AttemptResult {
            setState(.converting, for: itemId)
            do {
                let pending = try await performConversion(assetId: itemId, modelContext: modelContext, albumIdentifiers: albumMap[itemId] ?? [], session: session)
                saved.append(pending)
                setState(.copySaved, for: itemId)
                return .done
            } catch {
                // A cancel or an interruption is not a failure: the row goes
                // back to idle, so it stays eligible.
                switch session.afterFailure(userStopped: isCancelled, error: error) {
                case .stop:
                    setState(.idle, for: itemId)
                    return .stop
                case .retry:
                    setState(.idle, for: itemId)
                    return .waitAndRetry
                case .later where !lastTry:
                    setState(.idle, for: itemId)
                    return .later
                case .later, .fail:
                    break
                }
                failed += 1
                setState(.failed(error.localizedDescription), for: itemId)
                return .done
            }
        }

        await session.processItems(pendingIds, isCancelled: { isCancelled }, setPhase: { phase = $0 }) { id, lastTry in
            guard items.contains(where: { $0.id == id }) else { return .done }
            return await attempt(id, lastTry: lastTry)
        }
        // Step 2: one delete for every saved still — one iOS prompt. Also runs
        // after a Stop, so finished items finish. The prompt needs the app on screen.
        if !saved.isEmpty { await session.waitForForeground() }
        let result = await commitOriginals(saved)
        finishBatch(result, conversionFailures: failed, selectedCount: pendingIds.count)
    }

    func finishBatch(_ result: (committed: Int, failed: Int), conversionFailures: Int, selectedCount: Int) {
        let totalFailed = conversionFailures + result.failed
        phase = .idle
        convertingAll = false
        lastBatch = (converted: result.committed, failed: totalFailed)
        // COMP-09: one aggregated message instead of reporting only the last
        // error.
        if totalFailed > 0 {
            // Through `L10n`, not string interpolation: an interpolated literal
            // is not a catalog key, so it shipped English in all 20 languages.
            errorMessage = L10n.format(
                "Converted %lld of %lld. %lld failed.",
                result.committed,
                selectedCount,
                totalFailed
            )
        }
    }

    /// The resource type of the still to save. An edited Live Photo keeps its
    /// edit in `.fullSizePhoto`; `.photo` is the unedited original. The
    /// Live Photo is deleted after the save, so saving `.photo` would drop the edit.
    nonisolated static func stillResourceType(available: [PHAssetResourceType]) -> PHAssetResourceType? {
        if available.contains(.fullSizePhoto) { return .fullSizePhoto }
        if available.contains(.photo) { return .photo }
        return nil
    }

    /// Reads the still's bytes from PhotoKit. Stop (task cancellation) ends the
    /// read and cancels the PhotoKit request, so no still is saved after Stop.
    private func readStillData(_ photoResource: PHAssetResource, session: CompressionSession) async throws -> Data {
        let resourceManager = PHAssetResourceManager.default()
        let options = PHAssetResourceRequestOptions()
        options.isNetworkAccessAllowed = true
        return try await Self.readStillData(in: session, start: { chunk, finish in
            resourceManager.requestData(for: photoResource, options: options,
                                        dataReceivedHandler: chunk, completionHandler: finish)
        }, cancel: { resourceManager.cancelDataRequest($0) })
    }

    static func readStillData(
        in session: CompressionSession? = nil,
        start: (_ chunk: @escaping @Sendable (Data) -> Void, _ finish: @escaping @Sendable (Error?) -> Void) -> Int32,
        cancel: @escaping (Int32) -> Void
    ) async throws -> Data {
        let relay = session?.beginResourceRead() ?? CancelRelay()
        defer { session?.finishResourceRead(relay) }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                let resumer = ThrowingContinuationResumer<Data>(continuation)
                let request = PendingRequest(cancel: cancel)
                let buffer = LockedValue(Data())
                let stall = StallWatch()
                let timeout = watchForStall(stall) { resumer.resume(throwing: LivePhotoError.conversionTimedOut) }
                resumer.onResume = {
                    request.cancel()
                    timeout.cancel()
                }
                relay.install { resumer.resume(throwing: CancellationError()) }
                guard !relay.isCancelled else { return }
                request.started(start({ chunk in
                    let at = LoadStall.now()
                    Task { await stall.recordProgress(at: at) }
                    buffer.withValue { $0.append(chunk) }
                }, { error in
                    if let error { resumer.resume(throwing: error) }
                    else { resumer.resume(returning: buffer.withValue { $0 }) }
                }))
            }
        } onCancel: { relay.cancel() }
    }

    /// Step 1 of a conversion: save the still as a new asset. The Live Photo
    /// itself is deleted later, in `commitOriginals`.
    private func performConversion(assetId: String, modelContext: ModelContext, albumIdentifiers: [String], session: CompressionSession) async throws -> PendingOriginal {
        guard let phAsset = photoService.getPHAsset(for: assetId) else {
            throw LivePhotoError.assetNotFound
        }

        let resources = PHAssetResource.assetResources(for: phAsset)
        guard let stillType = Self.stillResourceType(available: resources.map(\.type)),
              let photoResource = resources.first(where: { $0.type == stillType }) else {
            throw LivePhotoError.noPhotoResource
        }

        let originalSize = resources.reduce(Int64(0)) { total, resource in
            guard resource.responds(to: NSSelectorFromString("fileSize")),
                  let size = resource.value(forKey: "fileSize") as? Int64 else {
                return total
            }
            return total + size
        }

        // D1 (review pass): journal this swap like video/photo compression so a
        // crash mid-conversion can't leave a permanent Live Photo duplicate.
        // Throws when the pending row is not durable — that aborts the
        // conversion before any library write (no journal, no swap).
        let swap = try CompressionSwap(
            mediaType: .livePhoto,
            assetId: assetId,
            originalSize: originalSize,
            exportPreset: "still",
            deletesOriginal: true,
            modelContext: modelContext
        )

        do {
            // Read the still-image resource bytes directly. Writing these bytes back
            // (rather than decoding to a UIImage and re-encoding) preserves the
            // original quality and EXIF metadata.
            let imageData = try await readStillData(photoResource, session: session)
            try Task.checkCancellation()

            guard !imageData.isEmpty else {
                throw LivePhotoError.invalidImageData
            }

            // Save as a new still photo, preserving the original's metadata
            // (including hidden state — COMP-17). Burst membership cannot be
            // carried over: PHAssetCreationRequest has no burst-linkage API, so a
            // converted still loses its burst grouping.
            //
            // D1: the still is about to be written to the library — from here a
            // crash could strand a copy whose id the journal never learned.
            swap.markSaveAttempted()
            var placeholder: PHObjectPlaceholder?
            try await PHPhotoLibrary.shared().performChanges {
                let request = PHAssetCreationRequest.forAsset()
                let resourceOptions = PHAssetResourceCreationOptions()
                resourceOptions.originalFilename = photoResource.originalFilename
                request.addResource(with: .photo, data: imageData, options: resourceOptions)
                request.creationDate = phAsset.creationDate
                request.location = phAsset.location
                request.isFavorite = phAsset.isFavorite
                request.isHidden = phAsset.isHidden
                placeholder = request.placeholderForCreatedAsset
            }

            guard let replacementId = placeholder?.localIdentifier else {
                await swap.markFailed()
                throw LivePhotoError.invalidImageData
            }
            // D1: the durable new copy exists — record it in the journal at the
            // earliest crash point that could strand a duplicate.
            swap.recordReplacement(id: replacementId, size: Int64(imageData.count))

            // Restore album membership on the replacement (best effort).
            for albumId in albumIdentifiers {
                do {
                    try await photoService.addToAlbum(assetIdentifiers: [replacementId], albumIdentifier: albumId)
                } catch {
                    AppLog.photo.error("Failed to restore album \(albumId, privacy: .public): \(error.localizedDescription, privacy: .public)")
                }
            }

            // The Live Photo is NOT deleted here: the caller deletes all originals
            // in one `OriginalsCommit.commit` call (one iOS prompt per batch).
            return PendingOriginal(
                assetId: assetId,
                originalSize: originalSize,
                compressedSize: Int64(imageData.count),
                swap: swap
            )
        } catch {
            await settleConversionError(error, swap: swap)
            throw error
        }
    }

    func settleConversionError(_ error: Error, swap: CompressionSwap) async {
        if isCancelled || error is CancellationError || CompressionSession.isInterrupted {
            await swap.markSkipped()
        } else {
            await swap.markFailed()
        }
    }
}

enum LivePhotoError: LocalizedError {
    case assetNotFound
    case noPhotoResource
    case invalidImageData
    case conversionTimedOut

    var errorDescription: String? {
        // Surfaced in the converter's error banner, so these resolve through
        // `L10n` rather than staying English literals.
        switch self {
        case .assetNotFound: L10n.string("Live Photo not found.")
        case .noPhotoResource: L10n.string("Could not find still image in Live Photo.")
        case .invalidImageData: L10n.string("Invalid image data.")
        case .conversionTimedOut: L10n.string("Timed out loading the photo (it may still be in iCloud). Please try again.")
        }
    }
}
