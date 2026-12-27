import AVFoundation
import Photos
import UIKit

struct CompressionPreset: Identifiable, Sendable {
    let id: String
    /// The resolution ("1080p", "720p") is a technical name, not a word, so it
    /// stays as-is in every language. Only `description` is prose.
    let label: String
    let preset: String
    let description: String
    let targetLongestEdge: Int
    let estimatedBitrate: Int64

    /// Not a plain `static let`: the descriptions are localized, and a `let`
    /// built once would keep the launch-time language after the user switches.
    /// `LocalizedValueCache` rebuilds the array when the app language changes
    /// and otherwise returns the stored one, so a row that asks for the presets
    /// several times does not repeat the string lookups.
    static var presets: [CompressionPreset] { presetCache.value }

    private static let presetCache = LocalizedValueCache<[CompressionPreset]> {
        [
            CompressionPreset(id: "1080p", label: "1080p HD", preset: AVAssetExportPreset1920x1080,
                              description: L10n.string("Good quality, moderate savings"),
                              targetLongestEdge: 1920, estimatedBitrate: 8_000_000),
            CompressionPreset(id: "720p", label: "720p", preset: AVAssetExportPreset1280x720,
                              description: L10n.string("Decent quality, major savings"),
                              targetLongestEdge: 1280, estimatedBitrate: 4_000_000),
            CompressionPreset(id: "480p", label: "480p", preset: AVAssetExportPreset640x480,
                              description: L10n.string("Lower quality, maximum savings"),
                              targetLongestEdge: 640, estimatedBitrate: 2_000_000)
        ]
    }


}

struct CompressionResult: Sendable {
    let originalSize: Int64
    let compressedSize: Int64
    let replacementAssetIdentifier: String?
    /// True when compression would not have saved space, so the original was
    /// left untouched and no replacement was created.
    let skipped: Bool
}

/// A saved trim: the new clip and the sizes the caller reports as freed.
struct TrimResult: Sendable {
    let clipId: String
    let clipSize: Int64
    /// 0 when PhotoKit reports no size (iCloud-only original).
    let originalSize: Int64
    let reencoded: Bool

    /// What deleting the original frees. Never negative.
    var freedBytes: Int64 { max(0, originalSize - clipSize) }
}

/// Outcome counts for one compression batch, surfaced after the loop so the UI
/// can present a single summary (rather than an alert popping per failed item
/// mid-batch — COMP-11).
struct CompressionBatchSummary: Sendable, Equatable {
    let completed: Int
    let failed: Int
    let skipped: Int
    let cancelled: Bool
}

enum CompressionState: Sendable {
    case waiting
    case exporting(Float)
    /// Step 1 done: the new copy is saved. The original is deleted in step 2,
    /// with the rest of the batch.
    case copySaved
    case completed(savedBytes: Int64)
    /// The item was intentionally left untouched (no savings, unknown size,
    /// or already compressed previously) and stays in the list so the user
    /// can see why (COMP-04, COMP-07, COMP-16).
    case keptOriginal(reason: String)
    case failed(String)
}

/// Deterministic batch order: descending file size (matching the on-screen
/// sorted list), ties broken by local identifier. `Set` iteration alone is
/// nondeterministic, which made per-item progress flicker between runs
/// (COMP-12).
func sortedBatchIds(selected: Set<String>, fileSizes: [String: Int64]) -> [String] {
    selected.sorted { lhs, rhs in
        let lhsSize = fileSizes[lhs] ?? 0
        let rhsSize = fileSizes[rhs] ?? 0
        if lhsSize != rhsSize { return lhsSize > rhsSize }
        return lhs < rhs
    }
}

actor VideoCompressionService {
    private let photoService: PhotoLibraryService

    init(photoService: PhotoLibraryService) {
        self.photoService = photoService
    }

    // MARK: - Preset Selection

    /// Picks the export preset for an asset without ever upscaling (COMP-10):
    /// when the source's longest edge is smaller than the selected preset's
    /// target, falls back to the largest preset that still fits — down to the
    /// smallest (480p) for sub-640p sources. Exporting with a preset larger
    /// than the source both wastes space and can fail outright on sub-1080p
    /// sources, which was the default first-run experience.
    static func effectivePreset(for asset: AssetSummary, selected: CompressionPreset) -> CompressionPreset {
        let longestEdge = max(asset.pixelWidth, asset.pixelHeight)
        // One read: each access is a language check, and the three reads below
        // must see the same array.
        let presets = CompressionPreset.presets
        guard let selectedRank = presets.firstIndex(where: { $0.id == selected.id }) else {
            // Unknown/custom preset — the caller chose it explicitly.
            return selected
        }
        // `presets` is ordered largest → smallest; walk from the selected one
        // downward in size until a target fits the source.
        for rank in selectedRank..<presets.count {
            let candidate = presets[rank]
            if longestEdge >= candidate.targetLongestEdge {
                return candidate
            }
        }
        // Source smaller than every preset (or dimensions unknown): fall back
        // to the smallest preset rather than failing the export.
        return presets[presets.count - 1]
    }

    // MARK: - Compress Video

    func compressVideo(
        assetId: String,
        preset: CompressionPreset,
        onSaveWillCommit: (@MainActor @Sendable () -> Void)? = nil,
        onReplacementSaved: (@MainActor @Sendable (String, Int64) -> Void)? = nil,
        onProgress: @escaping @MainActor @Sendable (Float) -> Void
    ) async throws -> CompressionResult {
        guard let phAsset = photoService.getPHAsset(for: assetId) else {
            throw CompressionError.assetNotFound
        }

        let originalSize = getFileSize(for: phAsset)
        guard originalSize > 0 else {
            // A size of 0 means PhotoKit reported no size. Compressing would
            // make the "does this save space?" check meaningless and could
            // delete a large original in exchange for a 0-byte history record,
            // so skip instead (COMP-07).
            throw CompressionError.sizeUnknown
        }

        let load = await loadAVAsset(from: phAsset)
        if let error = Self.loadError(for: load) { throw error }
        guard case .loaded(let avAssetBox) = load else { throw CompressionError.videoLoadTimedOut }
        let avAsset = avAssetBox.value
        // The load does not stop on a cancel, so the user can press Stop during
        // a long iCloud download and arrive here already cancelled.
        guard !Task.isCancelled else { throw CompressionError.cancelled }

        // Export to a temp file; guarantee it is removed on every exit path.
        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("mp4")
        defer { try? FileManager.default.removeItem(at: tempURL) }

        guard let exportSession = AVAssetExportSession(asset: avAsset, presetName: preset.preset) else {
            throw CompressionError.exportSessionCreationFailed
        }

        // Setting an unsupported outputFileType raises an Objective-C exception, which is a crash.
        guard exportSession.supportedFileTypes.contains(.mp4) else {
            throw CompressionError.exportSessionCreationFailed
        }
        exportSession.outputURL = tempURL
        exportSession.outputFileType = .mp4
        exportSession.shouldOptimizeForNetworkUse = true

        try await Self.run(UncheckedSendableBox(exportSession), onProgress: onProgress)

        let compressedSize = try exportedSize(at: tempURL)

        // Respect batch cancellation: once the user cancels, stop before
        // replacing anything so no half-finished swap happens (COMP-08).
        guard !Task.isCancelled else {
            throw CompressionError.cancelled
        }

        // If compression wouldn't actually save space, keep the original untouched.
        guard compressedSize < originalSize else {
            AppLog.compression.info("No savings compressing \(assetId, privacy: .public); keeping original")
            return CompressionResult(
                originalSize: originalSize,
                compressedSize: originalSize,
                replacementAssetIdentifier: nil,
                skipped: true
            )
        }

        // D1: tell the journal a library write is about to begin. This is the
        // last moment the row can be written before a copy could exist without
        // its id being recorded — reconcile needs it to tell a crash here apart
        // from a crash during the export (which strands nothing).
        let replacementId = try await saveCopy(
            of: phAsset, fileURL: tempURL,
            failureMessage: L10n.string("Failed to save compressed video to library."),
            onSaveWillCommit: onSaveWillCommit
        ) { id in
            // D1: report the durable new copy to the journal immediately, with the
            // real exported size so the journal never has to guess at 0.
            await onReplacementSaved?(id, compressedSize)
        }

        // A cancel that landed after the save keeps the saved copy: the
        // batch still offers it in the single delete-originals commit.

        // The original is NOT deleted here. The batch deletes every original
        // in one `OriginalsCommit.commit` call after all copies are saved, so
        // the user sees one iOS prompt per batch instead of one per video.
        return CompressionResult(
            originalSize: originalSize,
            compressedSize: compressedSize,
            replacementAssetIdentifier: replacementId,
            skipped: false
        )
    }

    // MARK: - Trim Video

    /// Loads the video once for the trim editor, which plays, thumbnails and
    /// exports from the same `AVAsset`, so an iCloud video downloads once.
    func loadVideo(assetId: String) async -> AssetLoad {
        guard let phAsset = photoService.getPHAsset(for: assetId) else {
            return .failed(L10n.string("Video not found."))
        }
        return await loadAVAsset(from: phAsset)
    }

    /// Saves `range` of the video as a new video next to the original. The
    /// original is not touched: the caller deletes it for "Replace Original".
    ///
    /// Passthrough copies the samples without re-encoding, so the clip keeps
    /// the original's quality. Passthrough cuts on sample boundaries, so the
    /// clip can start up to one keyframe early (Photos does the same). Assets
    /// that passthrough cannot write (slow-motion compositions) re-encode at
    /// the highest quality instead.
    func trimVideo(
        assetId: String,
        asset: UncheckedSendableBox<AVAsset>,
        range: CMTimeRange,
        onProgress: @escaping @MainActor @Sendable (Float) -> Void
    ) async throws -> TrimResult {
        guard let phAsset = photoService.getPHAsset(for: assetId) else {
            throw CompressionError.assetNotFound
        }
        guard let export = await Self.trimExport(for: asset) else {
            throw CompressionError.exportSessionCreationFailed
        }
        let avAsset = asset.value
        let (preset, fileType) = export
        guard let exportSession = AVAssetExportSession(asset: avAsset, presetName: preset),
              exportSession.supportedFileTypes.contains(fileType) else {
            throw CompressionError.exportSessionCreationFailed
        }

        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension(fileType == .mov ? "mov" : "mp4")
        defer { try? FileManager.default.removeItem(at: tempURL) }
        exportSession.outputURL = tempURL
        exportSession.outputFileType = fileType
        exportSession.timeRange = range

        try await Self.run(UncheckedSendableBox(exportSession), onProgress: onProgress)
        let clipSize = try exportedSize(at: tempURL)
        guard !Task.isCancelled else { throw CompressionError.cancelled }

        let clipId = try await saveCopy(
            of: phAsset, fileURL: tempURL,
            failureMessage: L10n.string("Failed to save the clip to your library.")
        )
        return TrimResult(
            clipId: clipId,
            clipSize: clipSize,
            originalSize: getFileSize(for: phAsset),
            reencoded: preset != AVAssetExportPresetPassthrough
        )
    }

    /// The preset and file type a trim uses: passthrough when the asset
    /// allows it, else the highest-quality re-encode. `.mov` first: camera
    /// originals (HEVC, multi-track) do not always fit in `.mp4`.
    static func trimExport(for asset: UncheckedSendableBox<AVAsset>) async -> (preset: String, fileType: AVFileType)? {
        for preset in [AVAssetExportPresetPassthrough, AVAssetExportPresetHighestQuality] {
            for fileType in [AVFileType.mov, .mp4] {
                if await AVAssetExportSession.compatibility(ofExportPreset: preset, with: asset.value, outputFileType: fileType) {
                    return (preset, fileType)
                }
            }
        }
        return nil
    }

    /// Whether a trim of this asset must re-encode, for the editor's notice.
    static func trimNeedsReencode(_ asset: UncheckedSendableBox<AVAsset>) async -> Bool {
        await trimExport(for: asset)?.preset != AVAssetExportPresetPassthrough
    }

    // MARK: - Helpers

    /// Runs an export, reporting progress, and maps a failed or cancelled
    /// export to `CompressionError`. Shared by compression and trimming.
    static func run(
        _ sessionBox: UncheckedSendableBox<AVAssetExportSession>,
        onProgress: @escaping @MainActor @Sendable (Float) -> Void
    ) async throws {
        // Poll progress on a background-priority task that is always cancelled on scope exit.
        // AVAssetExportSession isn't Sendable, but reading `.progress` while the export
        // runs is the documented, thread-safe polling pattern (pre-iOS 18). Box it so the
        // capture across the isolation boundary is explicit rather than an unchecked leak.
        let exportSession = sessionBox.value
        let progressTask = Task(priority: .utility) {
            var lastSent: Float = -1
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(200))
                let p = sessionBox.value.progress
                // Guard: only hop to the main actor when progress moved
                // meaningfully (or finished) — every tick used to do a
                // firstIndex + @Observable publish, churning the main thread
                // for minutes during long encodes.
                if abs(p - lastSent) >= 0.02 || p >= 1.0 {
                    lastSent = p
                    await onProgress(p)
                }
            }
        }
        defer { progressTask.cancel() }

        // D4: task cancellation now actually stops the in-flight encode —
        // previously `cancelExport()` was never called, so "Cancel" let the
        // export run to completion (minutes for long videos) before the batch
        // loop noticed. The gate keeps a cancel from landing before the start.
        let gate = ExportGate(sessionBox)
        await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                gate.start { continuation.resume() }
            }
        } onCancel: {
            gate.cancel()
        }

        guard exportSession.status == .completed else {
            // A cancelled export surfaces as a failed status with no error —
            // map it to the typed cancelled case so the batch summary counts
            // it correctly instead of reporting an export failure (D4).
            if Task.isCancelled || exportSession.status == .cancelled {
                throw CompressionError.cancelled
            }
            guard let error = exportSession.error as NSError? else {
                throw CompressionError.exportFailed(L10n.string("Unknown error"))
            }
            throw exportFailure(for: error)
        }
    }

    /// Orders the start and the cancel of one export. `cancelExport()` moves a
    /// session that has not started to `.cancelled`, and starting it after that
    /// raises an Objective-C exception, which Swift cannot catch: the app
    /// crashes. `withTaskCancellationHandler` cancels first when the task is
    /// already cancelled, so without this gate, that order was reachable.
    private final class ExportGate: Sendable {
        private enum Phase: Sendable { case ready, started, cancelled }
        private let phase = LockedValue(Phase.ready)
        private let session: UncheckedSendableBox<AVAssetExportSession>

        init(_ session: UncheckedSendableBox<AVAssetExportSession>) { self.session = session }

        /// Calls `onFinish` once: when the export ends, or at once if a cancel
        /// came first and the export never starts. Both AVFoundation calls are
        /// made under the lock; `onFinish` must not call back into the gate.
        func start(onFinish: @escaping @Sendable () -> Void) {
            let started = phase.withValue { phase in
                guard phase == .ready else { return false }
                phase = .started
                session.value.exportAsynchronously(completionHandler: onFinish)
                return true
            }
            if !started { onFinish() }
        }

        func cancel() {
            phase.withValue { phase in
                if phase == .started { session.value.cancelExport() }
                phase = .cancelled
            }
        }
    }

    /// Verifies the exported file exists and is non-empty before trusting it.
    private func exportedSize(at url: URL) throws -> Int64 {
        let size: Int64
        do {
            let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
            size = (attrs[.size] as? Int64) ?? 0
        } catch {
            throw CompressionError.fileSizeReadFailed
        }
        guard size > 0 else {
            throw CompressionError.exportFailed(L10n.string("Exported file was empty."))
        }
        return size
    }

    /// Saves `fileURL` as a new video that keeps the original's date,
    /// location, favorite and hidden state, then adds it to the original's
    /// albums (best effort). Burst membership cannot be carried over — there
    /// is no creation-request API for it (COMP-17). Returns the new asset id.
    private func saveCopy(
        of phAsset: PHAsset,
        fileURL: URL,
        failureMessage: String,
        onSaveWillCommit: (@MainActor @Sendable () -> Void)? = nil,
        onSaved: (@Sendable (String) async -> Void)? = nil
    ) async throws -> String {
        // Capture album membership so the copy joins the same albums.
        let albumIdentifiers = await photoService.userAlbumIdentifiers(containing: phAsset.localIdentifier)

        await onSaveWillCommit?()
        var placeholder: PHObjectPlaceholder?
        try await PHPhotoLibrary.shared().performChanges {
            let request = PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: fileURL)
            request?.creationDate = phAsset.creationDate
            request?.location = phAsset.location
            request?.isFavorite = phAsset.isFavorite
            request?.isHidden = phAsset.isHidden
            placeholder = request?.placeholderForCreatedAsset
        }

        guard let newId = placeholder?.localIdentifier else {
            throw CompressionError.exportFailed(failureMessage)
        }
        await onSaved?(newId)

        for albumId in albumIdentifiers {
            do {
                try await photoService.addToAlbum(assetIdentifiers: [newId], albumIdentifier: albumId)
            } catch {
                AppLog.photo.error("Failed to restore album \(albumId, privacy: .public): \(error.localizedDescription, privacy: .public)")
            }
        }
        return newId
    }

    /// What `loadAVAsset` reports. The cases are kept apart so the user sees
    /// why a load failed: a timeout, a PhotoKit error and a cancel need
    /// different text.
    enum AssetLoad: Sendable {
        case loaded(UncheckedSendableBox<AVAsset>)
        case timedOut
        case failed(String)
        case cancelled
    }

    /// The error a failed load reports, or nil when the asset loaded.
    static func loadError(for load: AssetLoad) -> CompressionError? {
        switch load {
        case .loaded: nil
        case .timedOut: .videoLoadTimedOut
        case .failed(let detail): .assetLoadFailed(detail)
        case .cancelled: .cancelled
        }
    }

    /// Maps a failed export to its error. An interrupted export means the app
    /// left the foreground mid-encode (AVError -11847), so the message says
    /// what to do instead of quoting AVFoundation.
    static func exportFailure(for error: NSError) -> CompressionError {
        if error.domain == AVFoundationErrorDomain,
           error.code == AVError.Code.operationInterrupted.rawValue {
            return .exportInterrupted
        }
        // Domain and code in the text: AVFoundation's sentence is often
        // generic, and the row text is the only thing a reporter can send.
        return .exportFailed("\(error.localizedDescription) (\(error.domain) \(error.code))")
    }

    /// Loads the asset's `AVAsset`. The load fails after `LoadStall.limit`
    /// seconds with no progress, not after a fixed time, so a slow iCloud
    /// download that keeps moving completes and a stalled one still fails
    /// (COMP-03). Reports the PhotoKit error detail when the request fails,
    /// instead of folding it into the timeout.
    private func loadAVAsset(from phAsset: PHAsset) async -> AssetLoad {
        await withCheckedContinuation { (continuation: CheckedContinuation<AssetLoad, Never>) in
            let resumer = ContinuationResumer<AssetLoad>(continuation)
            let stall = StallWatch()

            let options = PHVideoRequestOptions()
            options.deliveryMode = .highQualityFormat
            options.isNetworkAccessAllowed = true
            // Each progress tick moves the stall deadline. Runs on an arbitrary queue.
            options.progressHandler = { _, _, _, _ in
                let at = LoadStall.now()
                Task { await stall.recordProgress(at: at) }
            }

            // Wire the timeout + cleanup hook BEFORE issuing the request so a
            // synchronously-delivered callback still cancels the timeout Task
            // (otherwise it lingers, orphaned, for the full timeout).
            let manager = PHImageManager.default()
            // The cancel closure reads this on whichever queue resumes first.
            let requestID = LockedValue<PHImageRequestID>(PHInvalidImageRequestID)
            let timeoutTask = watchForStall(stall) { resumer.resume(.timedOut) }
            resumer.onResume = {
                manager.cancelImageRequest(requestID.withValue { $0 })
                timeoutTask.cancel()
            }

            let id = manager.requestAVAsset(
                forVideo: phAsset,
                options: options
            ) { avAsset, _, info in
                // Our own timeout cancels the request, which calls back here.
                // The resumer ignores that second resume.
                if let avAsset {
                    resumer.resume(.loaded(UncheckedSendableBox(avAsset)))
                } else if let error = info?[PHImageErrorKey] as? NSError {
                    resumer.resume(.failed("\(error.localizedDescription) (\(error.domain) \(error.code))"))
                } else if info?[PHImageCancelledKey] as? Bool == true {
                    resumer.resume(.cancelled)
                } else {
                    resumer.resume(.failed(L10n.string("Unknown error")))
                }
            }
            // Stored after the call returns, never under the lock (see LockedValue).
            requestID.withValue { $0 = id }
        }
    }

    private func getFileSize(for asset: PHAsset) -> Int64 {
        let resources = PHAssetResource.assetResources(for: asset)
        var total: Int64 = 0
        for resource in resources {
            if resource.responds(to: NSSelectorFromString("fileSize")),
               let size = resource.value(forKey: "fileSize") as? Int64 {
                total += size
            }
        }
        return total
    }
}

enum CompressionError: LocalizedError {
    case assetNotFound
    case videoLoadTimedOut
    case sizeUnknown
    case cancelled
    case exportSessionCreationFailed
    case exportFailed(String)
    case fileSizeReadFailed
    case assetLoadFailed(String)
    /// AVFoundation stopped the export because the app left the foreground (-11847).
    case exportInterrupted

    var errorDescription: String? {
        // User-facing: the compression tool shows these in its error banner.
        switch self {
        case .assetNotFound: L10n.string("Video not found.")
        case .videoLoadTimedOut: L10n.string("Couldn't load the video (it may still be in iCloud). Please try again.")
        case .sizeUnknown: L10n.string("Video size unknown (iCloud-only) — skipped.")
        case .cancelled: L10n.string("Cancelled.")
        case .exportSessionCreationFailed: L10n.string("Failed to create export session.")
        case .exportFailed(let msg): L10n.format("Export failed: %@", msg)
        case .fileSizeReadFailed: L10n.string("Failed to read file size.")
        case .assetLoadFailed(let msg): L10n.format("Couldn't load the video: %@", msg)
        case .exportInterrupted: L10n.string("TidyByte stopped compression because it left the foreground. Keep TidyByte open while it compresses, then try again.")
        }
    }
}
