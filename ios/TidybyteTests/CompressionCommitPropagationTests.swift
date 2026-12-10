import SwiftData
import XCTest
@testable import Tidybyte

@MainActor
final class CompressionCommitPropagationTests: XCTestCase {
    private enum Disposition: CaseIterable { case committed, kept, missing }

    private func container() throws -> ModelContainer {
        let schema = Schema([CompressionRecord.self])
        return try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    private static func saved(
        _ id: String, in context: ModelContext, mediaType: CompressionMediaType = .video
    ) throws -> PendingOriginal {
        let swap = try CompressionSwap(mediaType: mediaType, assetId: id, originalSize: 100,
                                       exportPreset: "720p", modelContext: context)
        swap.recordReplacement(id: id + "-copy", size: 60)
        return PendingOriginal(assetId: id, originalSize: 100, compressedSize: 60, swap: swap)
    }

    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .video, creationDate: nil, modificationDate: nil,
                     pixelWidth: 100, pixelHeight: 100, duration: 10, fileSize: 100, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                     isScreenshot: false, isLocallyAvailable: true)
    }

    func testVanishedCopiesPropagateFromOriginalCommitIntoBatchRowsAndTotals() async throws {
        let active = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = active; CleanupLedger.shared.dismissDeletionNotice() }
        let ids = ["a", "b"]
        for first in Disposition.allCases {
            for second in Disposition.allCases {
                for earlyFailure in [false, true] {
                    let store = try container()
                    let context = store.mainContext
                    let dispositions = [first, second]
                    let committed = Set(ids.indices.filter { dispositions[$0] == .committed }.map { ids[$0] })
                    let kept = Set(ids.indices.filter { dispositions[$0] == .kept }.map { ids[$0] })
                    let missing = Set(ids).subtracting(committed.union(kept))
                    let viable = committed.union(kept)
                    var library = Set(ids + viable.map { $0 + "-copy" })
                    var removalRequests: [Set<String>] = []
                    var states: [Int: CompressionState] = [:]
                    let result = await CompressionBatchRunner.run(
                        title: "Commit test", selected: ["a", "b", "early", "unlisted"],
                        fileSizes: [:], indexById: ["a": 0, "b": 1, "early": 2], alreadyCompletedIds: [],
                        isCancelled: { false }, isSizeUnknown: { _ in false }, modelContext: context,
                        handlers: .init(setState: { states[$0] = $1 }, setPhase: { _ in }),
                        commitSaved: { pending in
                            await OriginalsCommit.commit(pending, existingIds: { library.intersection($0) }, deleteOriginals: { requested in
                                removalRequests.append(Set(requested))
                                library.subtract(committed)
                                return committed
                            })
                        },
                        execute: { id, _, _ in
                            if id == "early" {
                                if earlyFailure { throw CocoaError(.fileReadUnknown) }
                                return .skipped
                            }
                            return .saved(try Self.saved(id, in: context))
                        })
                    XCTAssertEqual(removalRequests, viable.isEmpty ? [] : [viable])
                    XCTAssertTrue(library.isSuperset(of: missing))
                    XCTAssertEqual(result.successfulIds, committed)
                    XCTAssertEqual(Set(result.kept.map(\.assetId)), kept)
                    XCTAssertEqual(result.summary, CompressionBatchSummary(completed: committed.count,
                                                                          failed: missing.count + (earlyFailure ? 1 : 0),
                                                                          skipped: earlyFailure ? 1 : 2, cancelled: false))
                    let rows = try ModelContext(store).fetch(FetchDescriptor<CompressionRecord>())
                    for (i, id) in ids.enumerated() {
                        let row = try XCTUnwrap(rows.first { $0.assetLocalIdentifier == id })
                        switch dispositions[i] {
                        case .committed:
                            XCTAssertEqual(row.outcome, "completed")
                            guard case .completed(40)? = states[i] else { XCTFail("Missing completed row"); continue }
                        case .kept:
                            XCTAssertEqual(row.outcome, "kept")
                            guard case .copySaved? = states[i] else { XCTFail("Missing kept copy"); continue }
                        case .missing:
                            XCTAssertEqual(row.outcome, "failed")
                            guard case .failed(let message)? = states[i] else { XCTFail("Missing failure"); continue }
                            XCTAssertEqual(message, OriginalsCommit.missingReplacementMessage)
                        }
                    }
                }
            }
        }
    }

    func testOriginalRetryUpdatesRowsSelectionAndFeedbackForEveryDisposition() throws {
        for first in Disposition.allCases {
            for second in Disposition.allCases {
                let store = try container()
                let rows = try ["a", "b"].map { try Self.saved($0, in: store.mainContext) }
                let dispositions = [first, second]
                func matching(_ disposition: Disposition) -> [PendingOriginal] {
                    rows.indices.filter { dispositions[$0] == disposition }.map { rows[$0] }
                }
                let outcome = OriginalsCommit.Outcome(committed: matching(.committed), kept: matching(.kept), failed: matching(.missing))
                let visible = rows.indices.filter { dispositions[$0] != .committed }.map { rows[$0].assetId } + ["untouched"]
                let failed = Set(outcome.failed.map(\.assetId))
                let clean = outcome.committed.count == rows.count
                for staleBanner in [false, true] {
                    let prior = staleBanner ? OriginalsCommit.copiesKeptMessage : "independent error"
                    let expectedError: String? = !failed.isEmpty ? OriginalsCommit.missingReplacementMessage
                        : (outcome.kept.isEmpty && staleBanner ? nil : prior)
                    let assets = ["a", "b", "untouched"].map(asset)
                    let photo = PhotoCompressionViewModel()
                    let video = VideoCompressionViewModel()
                    photo.photos = assets.map { PhotoItem(id: $0.id, asset: $0, compressionState: .copySaved) }
                    video.videos = assets.map { VideoItem(id: $0.id, asset: $0, compressionState: .copySaved) }
                    photo.selectedIds = Set(assets.map(\.id))
                    video.selectedIds = photo.selectedIds
                    photo.errorMessage = prior
                    video.errorMessage = prior
                    var photoFeedback = 0, videoFeedback = 0
                    photo.applyOriginalRetry(outcome) { photoFeedback += 1 }
                    video.applyOriginalRetry(outcome) { videoFeedback += 1 }
                    XCTAssertEqual(photo.photos.map(\.id), visible)
                    XCTAssertEqual(video.videos.map(\.id), visible)
                    XCTAssertEqual(photo.selectedIds, Set(visible))
                    XCTAssertEqual(video.selectedIds, Set(visible))
                    XCTAssertEqual(photo.keptOriginals.map(\.assetId), outcome.kept.map(\.assetId))
                    XCTAssertEqual(video.keptOriginals.map(\.assetId), outcome.kept.map(\.assetId))
                    XCTAssertEqual(photo.errorMessage, expectedError)
                    XCTAssertEqual(video.errorMessage, expectedError)
                    XCTAssertEqual([photoFeedback, videoFeedback], clean ? [1, 1] : [0, 0])
                    for states in [photo.photos.map(\.compressionState), video.videos.map(\.compressionState)] {
                        for (id, state) in zip(visible, states) {
                            if failed.contains(id) {
                                guard case .waiting = state else { XCTFail("Retry unavailable for \(id)"); continue }
                            } else {
                                guard case .copySaved = state else { XCTFail("Changed an unaffected row"); continue }
                            }
                        }
                    }
                }
            }
        }
    }

    func testInterruptedLivePhotoConversionsPersistASkipWhileOtherErrorsFail() async throws {
        let wasActive = CompressionSession.isAppActive
        defer { CompressionSession.isAppActive = wasActive }
        let store = try container()
        for stopped in [false, true] {
            for cancelled in [false, true] {
                for active in [false, true] {
                    CompressionSession.isAppActive = { active }
                    let model = LivePhotosConverterViewModel()
                    if stopped { model.cancelConvertAll() }
                    let id = "still-\(stopped)-\(cancelled)-\(active)"
                    let swap = try CompressionSwap(mediaType: .livePhoto, assetId: id, originalSize: 100,
                                                   exportPreset: "still", modelContext: store.mainContext)
                    let error: Error = cancelled ? CancellationError() : LivePhotoError.invalidImageData
                    await model.settleConversionError(error, swap: swap)
                    let rows = try ModelContext(store).fetch(FetchDescriptor<CompressionRecord>())
                    let record = try XCTUnwrap(rows.first { $0.assetLocalIdentifier == id })
                    let skipped = stopped || cancelled || !active
                    XCTAssertEqual(record.outcome, skipped ? "skipped" : "failed")
                    XCTAssertEqual(record.isFailed, !skipped)
                    XCTAssertFalse(record.isPending)
                    XCTAssertEqual(record.savedBytes, 0)
                    XCTAssertFalse(CompressionSwap.isLive(assetId: id))
                }
            }
        }
    }

    func testLostReplacementRetriesSettleTheirOwnAttemptAndKeepTheSiblingLive() async throws {
        for target in 0..<2 {
            for targetKept in [false, true] {
                for siblingKept in [false, true] {
                    let store = try container()
                    let context = store.mainContext
                    let id = "shared-original"
                    let swaps = try (0..<2).map { i in
                        let swap = try CompressionSwap(mediaType: .video, assetId: id, originalSize: 100,
                                                       exportPreset: "attempt-\(i)", modelContext: context)
                        swap.recordReplacement(id: "copy-\(i)", size: 60)
                        return swap
                    }
                    let sibling = 1 - target
                    if targetKept { swaps[target].finalizeKeptBoth() }
                    if siblingKept { swaps[sibling].finalizeKeptBoth() }
                    await swaps[target].markFailed(replacementAbsent: true)
                    let stored = try ModelContext(store).fetch(FetchDescriptor<CompressionRecord>())
                    let failed = try XCTUnwrap(stored.first { $0.exportPreset == "attempt-\(target)" })
                    let other = try XCTUnwrap(stored.first { $0.exportPreset == "attempt-\(sibling)" })
                    XCTAssertEqual(failed.outcome, "failed")
                    XCTAssertNil(failed.replacementAssetLocalIdentifier)
                    XCTAssertEqual(other.outcome, siblingKept ? "kept" : "pending")
                    XCTAssertEqual(other.replacementAssetLocalIdentifier, "copy-\(sibling)")
                    XCTAssertTrue(CompressionSwap.isLive(assetId: id))
                    swaps[sibling].finalizeCompleted(compressedSize: 60)
                    XCTAssertFalse(CompressionSwap.isLive(assetId: id))
                }
            }
        }
    }

    func testLiveOriginalRetryPublishesOnlyItsCurrentFailureAndSettlesTheJournal() async throws {
        for first in Disposition.allCases {
            for second in Disposition.allCases {
                for previous: String? in [nil, OriginalsCommit.copiesKeptMessage, "Unrelated error"] {
                    let store = try container()
                    let ids = ["a", "b"]
                    let dispositions = [first, second]
                    let kept = Set(ids.indices.filter { dispositions[$0] == .kept }.map { ids[$0] })
                    let missing = Set(ids.indices.filter { dispositions[$0] == .missing }.map { ids[$0] })
                    let model = LivePhotosConverterViewModel()
                    model.items = ids.map { LivePhotoItem(id: $0, asset: asset($0), conversionState: .copySaved) }
                    model.keptOriginals = try ids.map { try Self.saved($0, in: store.mainContext, mediaType: .livePhoto) }
                    for row in model.keptOriginals { row.swap.finalizeKeptBoth() }
                    model.errorMessage = previous

                    // The committed originals have disappeared on another device. No write is submitted to Photos.
                    let library = kept.union(ids.filter { !missing.contains($0) }.map { $0 + "-copy" }).union(missing)
                    let retry = try XCTUnwrap(model.retryRemovingOriginals { pending, _ in
                        await OriginalsCommit.commit(pending, existingIds: { library.intersection($0) }, deleteOriginals: { requested in
                            XCTAssertEqual(Set(requested), Set(ids).subtracting(missing))
                            return []
                        })
                    })
                    XCTAssertTrue(model.isBusy)
                    XCTAssertTrue(model.keptOriginals.isEmpty)
                    await retry.value
                    XCTAssertFalse(model.isBusy)
                    XCTAssertEqual(Set(model.keptOriginals.map(\.assetId)), kept)
                    let expected = previous == OriginalsCommit.copiesKeptMessage && kept.isEmpty ? nil : previous
                    XCTAssertEqual(model.errorMessage, missing.isEmpty ? expected : OriginalsCommit.missingStillMessage)

                    let persisted = try ModelContext(store).fetch(FetchDescriptor<CompressionRecord>())
                    for (id, disposition) in zip(ids, dispositions) {
                        let row = try XCTUnwrap(persisted.first { $0.assetLocalIdentifier == id })
                        let item = try XCTUnwrap(model.items.first { $0.id == id })
                        switch (disposition, item.conversionState) {
                        case (.committed, .completed): XCTAssertEqual(row.outcome, "completed")
                        case (.kept, .copySaved): XCTAssertEqual(row.outcome, "kept")
                        case (.missing, .failed(let message)):
                            XCTAssertEqual(row.outcome, "failed")
                            XCTAssertEqual(message, OriginalsCommit.missingStillMessage)
                        default: XCTFail("Unexpected state for \(id)")
                        }
                    }
                }
            }
        }
    }

    func testMissingConvertedStillsBecomeRetryableAndJoinTheLivePhotoFailureTotal() throws {
        for first in Disposition.allCases {
            for second in Disposition.allCases {
                let store = try container()
                let rows = try ["a", "b"].map { try Self.saved($0, in: store.mainContext) }
                let dispositions = [first, second]
                func matching(_ d: Disposition) -> [PendingOriginal] {
                    rows.indices.filter { dispositions[$0] == d }.map { rows[$0] }
                }
                let outcome = OriginalsCommit.Outcome(committed: matching(.committed), kept: matching(.kept), failed: matching(.missing))
                for earlierFailures in 0...1 {
                    let model = LivePhotosConverterViewModel()
                    model.items = ["a", "b", "unrelated"].map { LivePhotoItem(id: $0, asset: asset($0), conversionState: .copySaved) }
                    let counts = model.applyOriginalCommit(outcome)
                    model.finishBatch(counts, conversionFailures: earlierFailures, selectedCount: rows.count + earlierFailures)
                    XCTAssertEqual(model.lastBatch?.converted, outcome.committed.count)
                    XCTAssertEqual(model.lastBatch?.failed, outcome.failed.count + earlierFailures)
                    XCTAssertEqual(model.keptOriginals.map(\.assetId), outcome.kept.map(\.assetId))
                    XCTAssertEqual(model.errorMessage != nil, !outcome.failed.isEmpty || earlierFailures != 0)
                    XCTAssertEqual(model.items.filter { $0.conversionState.isConvertible }.map(\.id), outcome.failed.map(\.assetId))
                    for i in rows.indices {
                        switch (dispositions[i], model.items[i].conversionState) {
                        case (.committed, .completed):
                            XCTAssertEqual(model.items[i].replacementId, rows[i].swap.replacementId)
                            XCTAssertEqual(model.items[i].savedBytes, 40)
                        case (.missing, .failed(let message)): XCTAssertEqual(message, OriginalsCommit.missingStillMessage)
                        case (.kept, .copySaved): break
                        default: XCTFail("Incorrect conversion state")
                        }
                    }
                }
            }
        }
    }
}
