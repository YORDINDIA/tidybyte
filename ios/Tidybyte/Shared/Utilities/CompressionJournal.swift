import Foundation
import Photos
import SwiftData

/// Crash-safety journal for the save-compressed-then-delete-original swap
/// performed by video/photo compression and Live Photo conversion (D1).
///
/// Without a journal, killing the app between "save replacement" and "delete
/// original" leaves a permanent duplicate in the library, and killing it
/// between "delete original" and "write the history row" silently loses the
/// COMP-16 guard (the replacement has a new id, so the item looks never-done).
///
/// Protocol per item:
/// 1. `beginPending` BEFORE the swap starts (outcome `"pending"`).
/// 2. `markSaveAttempted` immediately BEFORE the `performChanges` that writes
///    the replacement — i.e. after the export/encode/data-read phase, not
///    before it. This is what makes step 4's last case decidable.
/// 3. The service reports the replacement id + the real compressed size as
///    soon as the save commits; `recordReplacement` stores both on the
///    still-pending row.
/// 4. The normal completion path UPDATES that row to its final outcome.
/// 5. `reconcile` runs whenever a tool loads: every surviving pending row is
///    resolved against the current library —
///      - original gone, replacement journaled → the swap finished; finalize
///        as completed with the sizes journaled at save-commit time.
///      - original gone, no replacement → the user deleted the original
///        outside the swap; nothing to credit, mark failed.
///      - original + replacement   → crash hit the deadly window. When the
///                                   batch meant to delete the original
///                                   (`deletesOriginal`), finish the swap:
///                                   delete the original. Otherwise delete
///                                   the orphaned replacement, mark failed.
///      - original only            → nothing durable happened; drop the row —
///                                   unless `saveAttempted` is set, in which
///                                   case the save had already begun and a
///                                   copy may exist that the journal cannot
///                                   name; surface it as failed instead of
///                                   hiding it.
///
/// `saveAttempted` (written by `markSaveAttempted` immediately before the
/// replacement `performChanges`) is what lets reconcile tell "we died during
/// the export" apart from "we died between the library write and the journal
/// update" — the first is safe to drop, the second may have stranded a copy.
/// Thrown when the journal itself cannot persist. The pending row is the
/// durability anchor for the whole save-then-delete swap — without it a crash
/// mid-swap is unrecoverable, so callers must abort the swap (not proceed
/// without a journal) when this surfaces.
enum CompressionJournalError: LocalizedError, Sendable {
    case beginPendingFailed(String)

    var errorDescription: String? {
        switch self {
        case .beginPendingFailed(let detail):
            "Could not save the pending compression record: \(detail)"
        }
    }
}

@MainActor
enum CompressionJournal {

    /// Inserts the pending row for `assetId`. Returns the record so callers can
    /// finalize the SAME row later (no lookup ambiguity across batch items).
    ///
    /// Throws when the insert cannot be persisted: the caller must abort the
    /// swap — proceeding without a durable pending row would leave a crash
    /// mid-swap unrecoverable (a permanent duplicate or a lost history guard).
    static func beginPending(
        modelContext: ModelContext,
        mediaType: CompressionMediaType,
        assetId: String,
        originalSize: Int64,
        compressedSize: Int64,
        exportPreset: String,
        deletesOriginal: Bool = false
    ) throws -> CompressionRecord {
        // PhotoKit may still be displaying a removal we already submitted.
        // A new compression of that target can retry when the request returns.
        guard !removing.contains(assetId) else { throw POSIXError(.EBUSY) }
        let record = CompressionRecord(
            assetLocalIdentifier: assetId,
            replacementAssetLocalIdentifier: nil,
            originalSizeBytes: originalSize,
            compressedSizeBytes: compressedSize,
            exportPreset: exportPreset,
            outcome: CompressionOutcome.pending.rawValue,
            mediaType: mediaType.rawValue,
            deletesOriginal: deletesOriginal
        )
        modelContext.insert(record)
        do {
            try modelContext.save()
        } catch {
            // Detach the undurable row so a later unrelated save cannot persist
            // it as a phantom pending row that reconcile would then chase.
            modelContext.delete(record)
            throw CompressionJournalError.beginPendingFailed(error.localizedDescription)
        }
        return record
    }

    /// Stores the replacement id + the real compressed size on the pending row
    /// the moment the save commits — the earliest point a crash could strand a
    /// duplicate. The size journaled here is what reconcile trusts when it
    /// finalizes a row whose bookkeeping was lost. `compressedSize` stays
    /// optional only as a default; video, photo, and Live Photo conversion
    /// all pass the real size at commit time.
    ///
    /// Deliberately best-effort (`try?`): unlike `beginPending`, the durable
    /// pending row already exists by the time this runs, so a failed save only
    /// delays bookkeeping that `finalize` (or `reconcile`, via `saveAttempted`)
    /// still resolves. Throwing here would also force the services'
    /// non-throwing `onReplacementSaved` callbacks to change signature.
    static func recordReplacement(
        _ record: CompressionRecord,
        replacementId: String,
        compressedSize: Int64? = nil,
        modelContext: ModelContext
    ) {
        record.replacementAssetLocalIdentifier = replacementId
        if let compressedSize {
            record.compressedSizeBytes = compressedSize
        }
        try? modelContext.save()
    }

    /// Marks the row as past the point where the library save has begun. MUST be
    /// called (and persisted) immediately BEFORE the `performChanges` that
    /// creates the replacement, and never before the export/data-read phase:
    /// from this moment on, a crash can leave a copy in the library whose id the
    /// journal never learned, and reconcile needs to know that.
    ///
    /// Deliberately best-effort (`try?`) for the same reason as
    /// `recordReplacement`: the pending row from `beginPending` is already
    /// durable, and the service `onSaveWillCommit` callbacks are non-throwing.
    static func markSaveAttempted(_ record: CompressionRecord, modelContext: ModelContext) {
        record.saveAttempted = true
        try? modelContext.save()
    }

    /// Finalizes the pending row with its real outcome (completed / skipped /
    /// failed). Sizes were captured at `beginPending`.
    static func finalize(
        _ record: CompressionRecord,
        outcome: CompressionOutcome,
        modelContext: ModelContext
    ) {
        record.outcome = outcome.rawValue
        try? modelContext.save()
    }

    /// Marks a still-pending journal row for this asset as failed (the swap
    /// attempt threw before or during completion), after removing any
    /// replacement that attempt stranded. No-op when no pending row exists.
    /// Shared by the photo/video batch loops (previously verbatim private copies
    /// in both view models).
    /// Pass `replacementAbsent: true` when the caller has already proven the
    /// journaled copy is gone (the batch commit verifies replacements against
    /// the library before touching originals). Asking PhotoKit to delete an
    /// asset we know is absent reports not-gone, which would leave the row
    /// PENDING forever — every later `reconcile` would retry the same
    /// impossible delete. With the flag set the row settles immediately.
    static func markPendingFailed(
        assetId: String,
        replacementAbsent: Bool = false,
        modelContext: ModelContext
    ) async {
        await resolvePending(
            assetId: assetId,
            outcome: .failed,
            replacementAbsent: replacementAbsent,
            modelContext: modelContext
        )
    }

    /// Marks a still-pending row for an attempt that legitimately did not swap:
    /// an intentional skip (no savings), an iCloud-only size we refused to touch,
    /// or a user cancel. `CompressionRecord.isFailed` renders a red badge, so
    /// these must not be recorded as failures.
    static func markPendingSkipped(assetId: String, modelContext: ModelContext) async {
        await resolvePending(
            assetId: assetId,
            outcome: .skipped,
            replacementAbsent: false,
            modelContext: modelContext
        )
    }

    private static func resolvePending(
        assetId: String,
        outcome: CompressionOutcome,
        replacementAbsent: Bool,
        modelContext: ModelContext
    ) async {
        var descriptor = FetchDescriptor<CompressionRecord>(
            predicate: #Predicate { $0.outcome == "pending" && $0.assetLocalIdentifier == assetId }
        )
        descriptor.fetchLimit = 1
        if let record = try? modelContext.fetch(descriptor).first {
            await resolveStrandedReplacement(
                of: record,
                outcome: outcome,
                replacementAbsent: replacementAbsent,
                modelContext: modelContext
            )
            return
        }
        // A row this swap already settled as kept-both can still reach a
        // failure: the user taps Try Again, and the copy they once declined to
        // remove has since been deleted in Photos. The pending-only fetch above
        // misses it, and without this fallback the row would keep naming an
        // absent copy in `savedCopyIds` forever while the UI reports the item
        // as failed.
        guard replacementAbsent, outcome == .failed,
              let kept = try? modelContext.fetch(FetchDescriptor<CompressionRecord>(
                  predicate: #Predicate { $0.outcome == "kept" && $0.assetLocalIdentifier == assetId }
              )).first else { return }
        AppLog.compression.info(
            "Settling a kept-both row whose copy is gone (\(assetId, privacy: .public))"
        )
        await resolveStrandedReplacement(
            of: kept,
            outcome: .failed,
            replacementAbsent: true,
            modelContext: modelContext
        )
    }

    /// Finalizes a pending row for an attempt that ended without a swap, first
    /// removing the replacement it stranded (if any). The row is only finalized
    /// once the stranded copy is really gone: `reconcile` only looks at PENDING
    /// rows, so finalizing while a duplicate still exists would hide that
    /// duplicate from the cleanup permanently.
    private static func resolveStrandedReplacement(
        of record: CompressionRecord,
        outcome: CompressionOutcome,
        replacementAbsent: Bool,
        modelContext: ModelContext
    ) async {
        guard let orphanId = record.replacementAssetLocalIdentifier else {
            // Nothing durable was ever saved (or a rollback already removed it).
            finalize(record, outcome: outcome, modelContext: modelContext)
            return
        }
        // The caller already verified this copy is absent. Deleting it again
        // would report not-gone and strand the row pending, so settle it now.
        if !replacementAbsent {
            guard await PhotoLibraryService.shared.removeOrphanedAsset(id: orphanId) else {
                AppLog.compression.error(
                    "Could not remove stranded replacement \(orphanId, privacy: .public); leaving the journal row pending so the next reconcile retries"
                )
                return
            }
        }
        // The copy this row described is gone — zero its size so History doesn't
        // advertise a compression that no longer exists (the same invariant
        // COMP-01 relies on: non-completed rows carry compressedSizeBytes == 0).
        record.replacementAssetLocalIdentifier = nil
        record.compressedSizeBytes = 0
        finalize(record, outcome: outcome, modelContext: modelContext)
    }

    /// What reconcile should do with one leftover pending row. Split out as a
    /// pure decision table so the crash-window semantics are unit-testable —
    /// `reconcile` itself needs a live photo library to exercise the
    /// "original still present" branches.
    enum Resolution: Equatable, Sendable {
        /// Original gone + replacement journaled: the swap finished; the
        /// journaled compressed size is real.
        case completed
        /// Original gone, no replacement journaled: the user deleted the
        /// original outside the swap — nothing to credit, so record a failure
        /// instead of phantom savings.
        case failed
        /// Both copies exist: remove the orphaned replacement, then fail.
        case deleteOrphanThenFail(id: String)
        /// Both copies exist and the batch meant to replace the original (an
        /// app kill before the one delete commit). Finish the swap: delete the
        /// original, then complete. A decline keeps both, as in the batch.
        case deleteOriginalThenComplete
        /// A library write had begun but its id never reached the journal, so a
        /// copy may exist that we cannot name. Surface it as a failed attempt —
        /// dropping the row would hide that duplicate from every cleanup path.
        case failedWithPossibleOrphan
        /// Nothing durable happened (the attempt died before any library write).
        case dropRow
    }

    /// `replacementExists`: the journaled copy is still in the library. Only
    /// then may a row finish its swap by deleting the original; with the copy
    /// gone the original is the only version left.
    nonisolated static func resolution(
        originalExists: Bool,
        replacementId: String?,
        saveAttempted: Bool,
        deletesOriginal: Bool = false,
        replacementExists: Bool = true
    ) -> Resolution {
        switch (originalExists, replacementId) {
        case (false, .some):
            return .completed
        case (false, .none):
            return .failed
        case (true, .some(let orphanId)):
            // A copy that is already gone "removes" as absent, which settles
            // the row as failed with the original untouched.
            return deletesOriginal && replacementExists ? .deleteOriginalThenComplete : .deleteOrphanThenFail(id: orphanId)
        case (true, .none):
            return saveAttempted ? .failedWithPossibleOrphan : .dropRow
        }
    }

    /// Resolves every leftover pending row against the live library (see the
    /// type doc). Called on tool load; failures are logged, never fatal.
    /// Rows with the kept-both outcome are terminal and never reach this
    /// method: the fetch below is pending-only, so a decline settled durably
    /// by `CompressionSwap.finalizeKeptBoth` can never resolve to
    /// `deleteOrphanThenFail` and lose the user's saved copy.
    /// Original id → the replacement copy that row settled on. Rows that never
    /// journaled a copy (failures, copy-removed skips) are absent.
    ///
    /// Callers verify the replacement is still in the library before treating
    /// the original as done: a kept-both row whose copy the user later deleted
    /// must become compressible again, and this mapping is what makes that
    /// check possible.
    static func settledReplacements(modelContext: ModelContext) -> [String: String] {
        let records = (try? modelContext.fetch(FetchDescriptor<CompressionRecord>(
            predicate: #Predicate { $0.outcome != "pending" && $0.outcome != "failed" }
        ))) ?? []
        return records.reduce(into: [String: String]()) { result, record in
            if let replacement = record.replacementAssetLocalIdentifier {
                result[record.assetLocalIdentifier] = replacement
            }
        }
    }

    /// Originals whose settled copy is still in the library (`liveCopies`):
    /// these must not be compressed or converted again. A copy the user later
    /// deleted in Photos frees its original for a new run.
    nonisolated static func idsWithLiveCopy(settled: [String: String], liveCopies: Set<String>) -> Set<String> {
        Set(settled.filter { liveCopies.contains($0.value) }.keys)
    }

    /// Copies this app made that are still named on a settled row: completed
    /// swaps, and copies the user chose to keep next to the original.
    static func savedCopyIds(modelContext: ModelContext) -> Set<String> {
        let records = (try? modelContext.fetch(FetchDescriptor<CompressionRecord>(
            predicate: #Predicate { $0.outcome != "pending" }
        ))) ?? []
        return Set(records.compactMap(\.replacementAssetLocalIdentifier))
    }

    /// Whether PhotoKit can answer existence checks for every asset. Only full
    /// access qualifies. Without access `existingIds` returns an empty set, which
    /// reads as "every original is gone". Limited access hides unselected
    /// originals the same way, so it would settle rows as completed by mistake.
    nonisolated static func canReadLibrary(_ status: PHAuthorizationStatus) -> Bool {
        status == .authorized
    }

    /// Compare the inputs that select a destructive operation. A journaled
    /// replacement can change without moving the row out of "pending".
    private struct PendingSwap: Equatable {
        let original: String
        let replacement: String?
        let saveAttempted: Bool
        let deletesOriginal: Bool

        init(_ record: CompressionRecord) {
            original = record.assetLocalIdentifier
            replacement = record.replacementAssetLocalIdentifier
            saveAttempted = record.saveAttempted
            deletesOriginal = record.deletesOriginal
        }
    }

    /// Different tool loads may reconcile the same store while PhotoKit waits.
    /// Persisted row IDs also identify the same entry across ModelContexts.
    private static var reconciling = Set<PersistentIdentifier>()
    private static var removing = Set<String>()

    static func reconcile(
        modelContext: ModelContext,
        authorization: PHAuthorizationStatus? = nil,
        existingIds: (@MainActor ([String]) async -> Set<String>)? = nil,
        removeAssets: (@MainActor ([String]) async -> Set<String>)? = nil
    ) async {
        func hasAccess() -> Bool {
            canReadLibrary(authorization ?? PHPhotoLibrary.authorizationStatus(for: .readWrite))
        }
        guard hasAccess() else { return }
        let descriptor = FetchDescriptor<CompressionRecord>(predicate: #Predicate { $0.outcome == "pending" })
        guard let pending = try? modelContext.fetch(descriptor) else { return }
        var snapshots: [PersistentIdentifier: PendingSwap] = [:]
        for row in pending where !CompressionSwap.isLive(assetId: row.assetLocalIdentifier) {
            let id = row.persistentModelID
            if reconciling.insert(id).inserted { snapshots[id] = PendingSwap(row) }
        }
        guard !snapshots.isEmpty else { return }
        defer { reconciling.subtract(snapshots.keys) }
        AppLog.compression.info("Reconciling \(snapshots.count, privacy: .public) pending compression record(s)")

        // A fresh context observes saves made in a different tool's context.
        // The caller's context also sees its own unsaved edits and deletions.
        // Both must still agree with the snapshot before a removal or write.
        func currentRows() -> [CompressionRecord] {
            let reader = ModelContext(modelContext.container)
            guard let stored = try? reader.fetch(descriptor),
                  let local = try? modelContext.fetch(descriptor) else { return [] }
            let currentIDs = Set(stored.compactMap { row in
                snapshots[row.persistentModelID] == PendingSwap(row) ? row.persistentModelID : nil
            })
            return local.filter { row in
                currentIDs.contains(row.persistentModelID) && row.outcome == "pending"
                    && !CompressionSwap.isLive(assetId: row.assetLocalIdentifier)
                    && snapshots[row.persistentModelID] == PendingSwap(row)
            }
        }

        var ids = Set(snapshots.values.map(\.original))
        ids.formUnion(snapshots.values.compactMap(\.replacement))
        let lookup = existingIds ?? { await PhotoLibraryService.shared.existingIds($0) }
        let present = await lookup(Array(ids))
        guard hasAccess() else { return }

        var resolutions: [PersistentIdentifier: Resolution] = [:]
        var originalSizes: [String: Int64] = [:]
        var toRemove = Set<String>()
        let eligible = currentRows()
        for row in eligible {
            let original = row.assetLocalIdentifier
            let replacement = row.replacementAssetLocalIdentifier
            let decision = resolution(originalExists: present.contains(original), replacementId: replacement,
                                      saveAttempted: row.saveAttempted, deletesOriginal: row.deletesOriginal,
                                      replacementExists: replacement.map(present.contains) ?? false)
            switch decision {
            case .deleteOrphanThenFail(let id):
                guard !removing.contains(id), !CompressionSwap.isLive(assetId: id) else { continue }
                toRemove.insert(id)
            case .deleteOriginalThenComplete:
                guard !removing.contains(original) else { continue }
                toRemove.insert(original)
                originalSizes[original] = row.originalSizeBytes
            default: break
            }
            resolutions[row.persistentModelID] = decision
        }
        removing.formUnion(toRemove)
        defer { removing.subtract(toRemove) }
        let remove = removeAssets ?? { await PhotoLibraryService.shared.removeOrphanedAssets(ids: $0) }
        let removed = toRemove.isEmpty ? Set<String>() : await remove(Array(toRemove))
        CleanupLedger.shared.publishDeletion(deletedIds: removed.intersection(originalSizes.keys), sizeOf: { originalSizes[$0] ?? 0 })

        // A submitted PhotoKit request can finish after an independent edit.
        // Its library result does not authorize rewriting the newer journal row.
        guard hasAccess() else { return }
        for record in toRemove.isEmpty ? eligible : currentRows() {
            guard let resolution = resolutions[record.persistentModelID] else { continue }
            switch resolution {
            case .completed:
                // Original gone and a replacement was journaled: the swap
                // completed; only the bookkeeping was lost. The compressed size
                // was journaled at recordReplacement time, so the finalized
                // savings are real (not originalSize - 0).
                record.outcome = "completed"
            case .failed:
                record.outcome = "failed"
            case .deleteOrphanThenFail(let orphanId):
                // Deadly window: both copies exist. Roll forward by removing
                // the orphaned replacement (the original is untouched and
                // remains the user's copy), then mark failed so the user sees
                // the item again. If the removal fails the row stays PENDING so
                // the next reconcile retries instead of hiding the duplicate
                // for good.
                guard removed.contains(orphanId) else {
                    AppLog.compression.error(
                        "Reconcile could not remove stranded replacement \(orphanId, privacy: .public); will retry on the next load"
                    )
                    continue
                }
                record.replacementAssetLocalIdentifier = nil
                record.outcome = "failed"
            case .deleteOriginalThenComplete:
                // The journaled compressed size is real, so the savings are too.
                // A decline keeps both versions, settled like a declined commit,
                // so no later reconcile asks again or deletes the copy.
                record.outcome = removed.contains(record.assetLocalIdentifier) ? "completed" : "kept"
            case .failedWithPossibleOrphan:
                // The journal cannot name the copy, so it cannot remove it —
                // the honest thing is to leave a failed row the user can see.
                AppLog.compression.error(
                    "Interrupted compression for \(record.assetLocalIdentifier, privacy: .public): the library save had started but no replacement id was journaled — a duplicate may exist"
                )
                record.outcome = "failed"
            case .dropRow:
                modelContext.delete(record)
            }
        }
        try? modelContext.save()
    }
}

extension PhotoLibraryService {
    /// Best-effort deletion used only by journal reconciliation (no UI context,
    /// no selection semantics — just remove the stranded copy). Returns whether
    /// the asset is really gone. Callers MUST check the result rather than
    /// assume success: `deleteAssets` reports success as a *subset* of the
    /// identifiers it was given, and its per-identifier fallback throws
    /// `partialDeletion` carrying the ids that DID succeed when it is
    /// cancelled (or partially fails) — `removeOrphanedAssets` recovers that
    /// partial set from the error below instead of dropping it.
    fileprivate func removeOrphanedAsset(id: String) async -> Bool {
        await removeOrphanedAssets(ids: [id]).contains(id)
    }

    /// Batch form: one `deleteAssets` call (one iOS prompt). Returns the ids
    /// that are really gone, including those removed by a partial failure.
    /// Runs even when the caller was cancelled (a batch after Stop).
    fileprivate func removeOrphanedAssets(ids: [String]) async -> Set<String> {
        guard !ids.isEmpty else { return [] }
        do {
            return try await ignoringCancellation { try await self.deleteAssets(identifiers: ids).removedIds }
        } catch {
            return (error as? PhotoServiceError)?.deletionOutcome?.removedIds ?? []
        }
    }
}