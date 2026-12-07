import Photos
import SwiftData
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class CompressionRegressionTests: XCTestCase {

    /// Held for the lifetime of the test so the in-memory store (and the
    /// container's mainContext) stays valid.
    private var container: ModelContainer!

    override func tearDown() async throws {
        container = nil
        try await super.tearDown()
    }

    // MARK: - Helpers

    private func makeAsset(
        id: String,
        pixelWidth: Int,
        pixelHeight: Int,
        fileSize: Int64 = 100_000_000,
        mediaType: MediaType = .video,
        isLivePhoto: Bool = false
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: mediaType,
            creationDate: nil,
            modificationDate: nil,
            pixelWidth: pixelWidth,
            pixelHeight: pixelHeight,
            duration: mediaType == .video ? 10 : 0,
            fileSize: fileSize,
            filename: nil,
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: isLivePhoto,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    func testRecoveredCopiesAreExcludedOnlyWhenTheyStillExist() async throws {
        let schema = Schema([CompressionRecord.self])
        container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = container.mainContext
        for recovered in 0..<4 {
            for present in 0..<4 {
                let ids = (0..<2).map { "recover-\(recovered)-\(present)-\($0)" }
                let swaps = try ids.map { try CompressionSwap(mediaType: .video, assetId: $0, originalSize: 100,
                                                               exportPreset: "720p", modelContext: context) }
                for (id, swap) in zip(ids, swaps) { swap.recordReplacement(id: id + "-copy", size: 70) }
                let excluded = await CompressionBatchRunner.previouslyCompletedIDs(modelContext: context, reconcile: { _ in
                    for index in ids.indices where recovered & (1 << index) != 0 { swaps[index].finalizeKeptBoth() }
                }, existingIDs: { requested in
                    Set(ids.indices.filter { present & (1 << $0) != 0 }.map { ids[$0] + "-copy" }).intersection(requested)
                })
                XCTAssertEqual(excluded, Set(ids.indices.filter { recovered & present & (1 << $0) != 0 }.map { ids[$0] }))
            }
        }
    }

    func testPreflightIsProtectedAndProgressUsesThePostRecoveryCount() async {
        let application = UIApplication.shared
        let previous = application.isIdleTimerDisabled
        defer { application.isIdleTimerDisabled = previous }
        let ids = ["a", "b", "c"]
        for initialIdleSetting in [false, true] {
            for mask in 0..<8 {
                application.isIdleTimerDisabled = initialIdleSetting
                let eligible = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
                let (session, pending) = await CompressionSession.preparing(title: "Test batch") {
                    XCTAssertTrue(application.isIdleTimerDisabled)
                    await Task.yield()
                    XCTAssertTrue(application.isIdleTimerDisabled)
                    return eligible
                }
                XCTAssertEqual(pending, eligible)
                XCTAssertEqual(session.total, eligible.count)
                session.end()
                XCTAssertEqual(application.isIdleTimerDisabled, initialIdleSetting)
            }
        }
    }

    func testExpirationAtTheEndOfTheFirstPassDoesNotRepeatForegroundFailures() async {
        let active = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = active }
        let ids = ["a", "b", "c"]
        for mask in 1..<8 {
            let deferred = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            let session = CompressionSession.begin(title: "Test retry", total: ids.count)
            var finalAttempts: [String] = []
            await session.processItems(ids, isCancelled: { false }, setPhase: { _ in }) { id, finalPass in
                if !finalPass {
                    if id == ids.last { session.backgroundTimeEnded() }
                    return deferred.contains(id) ? .later : .done
                }
                finalAttempts.append(id)
                let decision = session.afterFailure(userStopped: false, error: CocoaError(.fileReadUnknown))
                return decision == .retry ? .waitAndRetry : .done
            }
            XCTAssertEqual(finalAttempts, deferred)
            XCTAssertEqual(session.done, ids.count)
            session.end()
        }
    }

    func testLivePhotoRefreshPublishesSavedMarksWithTheRebuiltRows() async {
        let ids = ["a", "b", "c"]
        let assets = ids.map { makeAsset(id: $0, pixelWidth: 20, pixelHeight: 10, mediaType: .photo, isLivePhoto: true) }
        let model = LivePhotosConverterViewModel()
        for mask in 0..<8 {
            let saved = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
            await model.refresh(fetch: { assets }, savedIDs: { saved.union(["no-longer-listed"]) })
            let marked = model.items.compactMap { item -> String? in
                guard case .copySaved = item.conversionState else { return nil }
                return item.id
            }
            XCTAssertEqual(Set(marked), saved)
            XCTAssertEqual(Set(LivePhotosConverterViewModel.eligibleIds(items: model.items, accepted: nil)), Set(ids).subtracting(saved))
        }
    }

    func testStoppingAStillReadCancelsTheActualRequestAcrossRegistration() async throws {
        enum Stop { case alreadyCancelled, insideStart, afterStart, none }
        for id: Int32 in [7, 21, 2000] {
            for stop in [Stop.alreadyCancelled, .insideStart, .afterStart, .none] {
                let cancelled = LockedValue<[Int32]>([])
                let started = AsyncStream<Void>.makeStream()
                var late: (@Sendable (Error?) -> Void)?
                var startCount = 0
                let read = Task {
                    if stop == .alreadyCancelled { withUnsafeCurrentTask { $0?.cancel() } }
                    return try await LivePhotosConverterViewModel.readStillData(start: { chunk, finish in
                        startCount += 1
                        late = finish
                        chunk(Data([1]))
                        if stop == .insideStart { withUnsafeCurrentTask { $0?.cancel() } }
                        if stop != .afterStart { chunk(Data([2])); finish(nil) }
                        started.continuation.yield(())
                        return id
                    }, cancel: { id in cancelled.withValue { $0.append(id) } })
                }
                if stop == .afterStart {
                    var iterator = started.stream.makeAsyncIterator()
                    _ = await iterator.next()
                    read.cancel()
                    late?(nil)
                }
                switch await read.result {
                case .success(let bytes):
                    XCTAssertEqual(stop, .none)
                    XCTAssertEqual(bytes, Data([1, 2]))
                case .failure(let error):
                    XCTAssertNotEqual(stop, .none)
                    XCTAssertTrue(error is CancellationError)
                }
                XCTAssertEqual(startCount, stop == .alreadyCancelled ? 0 : 1)
                XCTAssertEqual(cancelled.withValue { $0 }, stop == .alreadyCancelled ? [] : [id])
            }
        }
    }

    // MARK: - One delete prompt per batch

    func testPartitionCommitsItemsWhoseOriginalIsGone() {
        let split = OriginalsCommit.partition(["a", "b", "c"], id: { $0 }, stillPresent: ["b"])
        XCTAssertEqual(split.committed, ["a", "c"])
        XCTAssertEqual(split.kept, ["b"])
    }

    func testRemovingCopiesOnlyTouchesRowsWhoseOriginalStillExists() async throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext
        // Each bit selects one of two rows. Vary which originals still exist
        // and which copy deletions the library confirms after the prompt.
        for originals in 0..<4 {
            for remainingCopies in 0..<4 {
                let prefix = "copies-\(originals)-\(remainingCopies)-"
                let rows = try (0..<2).map { index -> PendingOriginal in
                    let id = prefix + String(index)
                    let swap = try CompressionSwap(mediaType: .video, assetId: id, originalSize: 100,
                                                   exportPreset: "720p", modelContext: context)
                    swap.recordReplacement(id: id + "-copy", size: 60)
                    swap.finalizeKeptBoth()
                    return PendingOriginal(assetId: id, originalSize: 100, compressedSize: 60, swap: swap)
                }
                var library = Set(rows.map { $0.assetId + "-copy" })
                var requested: [[String]] = []
                for (index, row) in rows.enumerated() where originals & (1 << index) != 0 {
                    library.insert(row.assetId)
                }
                let outcome = await OriginalsCommit.removeCopies(rows, existingIds: { ids in
                    Set(ids).intersection(library)
                }, deleteCopies: { ids in
                    requested.append(ids)
                    for (index, row) in rows.enumerated() where remainingCopies & (1 << index) == 0 {
                        let copy = row.assetId + "-copy"
                        if ids.contains(copy) { library.remove(copy) }
                    }
                })

                let active = rows.indices.filter { originals & (1 << $0) != 0 }
                let kept = active.filter { remainingCopies & (1 << $0) != 0 }
                let settled = rows.indices.filter { !active.contains($0) }
                let deleteIds = active.map { rows[$0].assetId + "-copy" }
                XCTAssertEqual(requested, deleteIds.isEmpty ? [] : [deleteIds])
                XCTAssertEqual(outcome.completed.map(\.assetId), settled.map { rows[$0].assetId })
                XCTAssertEqual(outcome.kept.map(\.assetId), kept.map { rows[$0].assetId })
                XCTAssertEqual(outcome.allCopiesRemoved, kept.isEmpty)
                let live = LivePhotosConverterViewModel()
                let untouched = prefix + "unrelated"
                live.items = (rows.map(\.assetId) + [untouched]).map { id in
                    LivePhotoItem(id: id, asset: makeAsset(id: id, pixelWidth: 100, pixelHeight: 100, mediaType: .photo, isLivePhoto: true),
                                  conversionState: .copySaved, replacementId: id + "-copy")
                }
                live.applyRemovedCopies(outcome, to: rows)
                XCTAssertEqual(live.items.map(\.id), active.map { rows[$0].assetId } + [untouched])
                XCTAssertEqual(live.keptOriginals.map(\.assetId), kept.map { rows[$0].assetId })
                let available = active.filter { !kept.contains($0) }.map { rows[$0].assetId }
                XCTAssertEqual(LivePhotosConverterViewModel.eligibleIds(items: live.items, accepted: nil), available)
                for item in live.items {
                    XCTAssertEqual(item.replacementId, available.contains(item.id) ? nil : item.id + "-copy")
                }
                let photo = PhotoCompressionViewModel()
                let video = VideoCompressionViewModel()
                let ids = rows.map(\.assetId) + [untouched]
                let photos = ids.map { makeAsset(id: $0, pixelWidth: 100, pixelHeight: 100, mediaType: .photo) }
                let videos = ids.map { makeAsset(id: $0, pixelWidth: 100, pixelHeight: 100) }
                photo.photos = photos.map { PhotoItem(id: $0.id, asset: $0, compressionState: .copySaved) }
                video.videos = videos.map { VideoItem(id: $0.id, asset: $0, compressionState: .copySaved) }
                photo.selectedIds = Set(ids)
                video.selectedIds = Set(ids)
                photo.applyRemovedCopies(outcome, to: rows)
                video.applyRemovedCopies(outcome, to: rows)
                let visible = active.map { rows[$0].assetId } + [untouched]
                XCTAssertEqual(photo.photos.map(\.id), visible)
                XCTAssertEqual(video.videos.map(\.id), visible)
                for selected in [photo.selectedIds, video.selectedIds] { XCTAssertEqual(selected, Set(visible)) }
                for pending in [photo.keptOriginals, video.keptOriginals] {
                    XCTAssertEqual(pending.map(\.assetId), kept.map { rows[$0].assetId })
                }
                for states in [photo.photos.map(\.compressionState), video.videos.map(\.compressionState)] {
                    let labels = states.map { state in
                        switch state {
                        case .keptOriginal: "kept"
                        case .waiting: "waiting"
                        case .copySaved: "untouched"
                        default: "unexpected"
                        }
                    }
                    XCTAssertEqual(labels, active.map { kept.contains($0) ? "kept" : "waiting" } + ["untouched"])
                }
                let records = try context.fetch(FetchDescriptor<CompressionRecord>())
                for (index, row) in rows.enumerated() {
                    let record = try XCTUnwrap(records.first { $0.assetLocalIdentifier == row.assetId })
                    let expected: CompressionOutcome = settled.contains(index) ? .completed :
                        (kept.contains(index) ? .kept : .skipped)
                    XCTAssertEqual(record.outcome, expected.rawValue)
                    if settled.contains(index) { XCTAssertTrue(library.contains(row.assetId + "-copy")) }
                }
            }
        }
    }

    func testPartitionKeepsEverythingWhenUserDeclines() {
        let split = OriginalsCommit.partition(["a", "b"], id: { $0 }, stillPresent: ["a", "b"])
        XCTAssertTrue(split.committed.isEmpty)
        XCTAssertEqual(split.kept, ["a", "b"])
    }

    /// Reconcile must not touch a row whose swap is still waiting for the
    /// Originals Kept choice: deleting its copy would race Try Again.
    func testSwapIsLiveUntilFinalized() throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let swap = try CompressionSwap(
            mediaType: .video,
            assetId: "live-test",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: container.mainContext
        )
        XCTAssertTrue(CompressionSwap.isLive(assetId: "live-test"))
        swap.finalizeOriginalKept(copyRemoved: true)
        XCTAssertFalse(CompressionSwap.isLive(assetId: "live-test"))
    }

    /// A kept-both row whose copy the user later deleted in Photos must settle
    /// when its swap fails again: the pending-only lookup used to skip it, so
    /// the row kept naming an absent copy in `savedCopyIds` (blocking the
    /// original from every candidate list) while the UI reported the item as
    /// failed.
    func testMarkFailedSettlesKeptRowWhoseReplacementIsAbsent() async throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext
        let swap = try CompressionSwap(
            mediaType: .video,
            assetId: "kept-gone",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: context
        )
        swap.recordReplacement(id: "copy-1", size: 40)
        swap.finalizeKeptBoth()
        XCTAssertEqual(CompressionJournal.savedCopyIds(modelContext: context), ["copy-1"])

        await swap.markFailed(replacementAbsent: true)

        XCTAssertNil(CompressionJournal.savedCopyIds(modelContext: context).first, "the absent copy must leave `savedCopyIds`")
        let record = try XCTUnwrap(
            try context.fetch(FetchDescriptor<CompressionRecord>()).first
        )
        XCTAssertEqual(record.outcome, "failed")
        XCTAssertNil(record.replacementAssetLocalIdentifier)
        XCTAssertEqual(record.compressedSizeBytes, 0)
    }

    func testSwapSettlesOnlyItsOwnJournalRow() async throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext
        let first = try CompressionSwap(mediaType: .video, assetId: "first", originalSize: 100, exportPreset: "720p", modelContext: context)
        let second = try CompressionSwap(mediaType: .video, assetId: "second", originalSize: 100, exportPreset: "720p", modelContext: context)

        await first.markSkipped()
        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        XCTAssertEqual(records.first { $0.assetLocalIdentifier == "first" }?.outcome, "skipped")
        XCTAssertEqual(records.first { $0.assetLocalIdentifier == "second" }?.outcome, "pending")
        await second.markFailed()
        XCTAssertEqual(records.first { $0.assetLocalIdentifier == "second" }?.outcome, "failed")
    }

    func testVideoCandidateSelectionExcludesEverySettledCopyEvenWhenTheFetchOverlaps() async throws {
        let model = VideoCompressionViewModel()
        let custom = try XCTUnwrap(CompressionPreset.presets.last)
        let schema = Schema([CompressionRecord.self])
        for settledBeforeFetch in 0..<4 {
            for visibleCopies in 0..<4 {
                container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
                let context = container.mainContext
                let rows = try ["a", "b"].map { id in
                    let row = try CompressionJournal.beginPending(modelContext: context, mediaType: .video, assetId: id,
                                                                  originalSize: 100, compressedSize: 60, exportPreset: "720p")
                    CompressionJournal.recordReplacement(row, replacementId: id + "-copy", modelContext: context)
                    return row
                }
                func settle(_ i: Int) {
                    CompressionJournal.finalize(rows[i], outcome: i == 0 ? .completed : .kept, modelContext: context)
                }
                for i in rows.indices where settledBeforeFetch & (1 << i) != 0 { settle(i) }
                // The kept original b remains available; completed original a is gone.
                var library = ["unrelated", "b"]
                if visibleCopies & 1 != 0 { library.insert("a-copy", at: 0) }
                if visibleCopies & 2 != 0 { library.append("b-copy") }
                model.videos = await model.candidateVideos(presets: ["b": custom], modelContext: context) {
                    for i in rows.indices where settledBeforeFetch & (1 << i) == 0 { settle(i) }
                    return library.map { self.makeAsset(id: $0, pixelWidth: 100, pixelHeight: 100) }
                }
                XCTAssertEqual(model.videos.map(\.id), ["unrelated", "b"])
                XCTAssertEqual(model.videos.map { $0.selectedPreset.id }, [model.defaultPreset.id, custom.id])
                model.selectAll()
                XCTAssertEqual(model.selectedIds, ["unrelated", "b"])
            }
        }
    }

    func testKeptOriginalsCanRetryExactlyWhenAllTheirJournaledCopiesDisappear() async throws {
        let schema = Schema([CompressionRecord.self])
        // After a retry, the user can restore an older copy from Recently Deleted.
        let pairs = [("a", "a-first"), ("a", "a-retry"), ("b", "b-copy")]
        for reverse in [false, true] {
            container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
            let context = container.mainContext
            for (id, copy) in reverse ? Array(pairs.reversed()) : pairs {
                let row = try CompressionJournal.beginPending(modelContext: context, mediaType: .video, assetId: id,
                                                              originalSize: 100, compressedSize: 60, exportPreset: "720p")
                CompressionJournal.recordReplacement(row, replacementId: copy, modelContext: context)
                CompressionJournal.finalize(row, outcome: .kept, modelContext: context)
            }
            for mask in 0..<8 {
                let surviving = pairs.indices.filter { mask & (1 << $0) != 0 }.map { pairs[$0] }
                let library = Set(surviving.map { $0.1 } + ["a", "b", "unrelated"])
                let blocked = await CompressionBatchRunner.previouslyCompletedIDs(modelContext: context, reconcile: { _ in }) { ids in
                    library.intersection(ids)
                }
                XCTAssertEqual(blocked, Set(surviving.map { $0.0 }))
            }
        }
    }

    func testPhotoCompressionCandidatesSkipCopiesSmallAndHEIC() {
        func photo(_ id: String, size: Int64, file: String, live: Bool = false) -> AssetSummary {
            AssetSummary(
                id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                pixelWidth: 4000, pixelHeight: 3000, duration: 0, fileSize: size,
                filename: file, isFavorite: false, isBurst: false, burstIdentifier: nil,
                isLivePhoto: live, isScreenshot: false, isLocallyAvailable: true
            )
        }
        let assets = [
            photo("big-jpg", size: 5_000_000, file: "IMG_1.JPG"),
            photo("small-jpg", size: 500_000, file: "IMG_2.JPG"),
            photo("big-heic", size: 5_000_000, file: "IMG_3.HEIC"),
            photo("copy", size: 5_000_000, file: "IMG_4.JPG"),
            photo("live", size: 5_000_000, file: "IMG_5.JPG", live: true)
        ]
        let large = PhotoCompressionPolicy.candidates(from: assets, excluding: ["copy"], showAll: false)
        XCTAssertEqual(large.map(\.id), ["big-jpg"])
        let all = PhotoCompressionPolicy.candidates(from: assets, excluding: ["copy"], showAll: true)
        XCTAssertEqual(all.map(\.id), ["big-jpg", "small-jpg", "big-heic"], "a compressed copy and a Live Photo are never listed")
    }

    func testPhotoCompressionSortOrders() {
        func photo(_ id: String, size: Int64, taken: TimeInterval?) -> AssetSummary {
            AssetSummary(
                id: id, mediaType: .photo, creationDate: taken.map { Date(timeIntervalSince1970: $0) },
                modificationDate: nil, pixelWidth: 4000, pixelHeight: 3000, duration: 0, fileSize: size,
                filename: "\(id).JPG", isFavorite: false, isBurst: false, burstIdentifier: nil,
                isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
            )
        }
        // Library (added) order: a, b, c. "b" is an old photo added later.
        let assets = [photo("a", size: 3, taken: 200), photo("b", size: 9, taken: 100), photo("c", size: 5, taken: 300)]
        XCTAssertEqual(PhotoCompressionSortOrder.ordered(assets, by: .recentlyAdded), ["c", "b", "a"])
        XCTAssertEqual(PhotoCompressionSortOrder.ordered(assets, by: .dateTaken), ["c", "a", "b"])
        XCTAssertEqual(PhotoCompressionSortOrder.ordered(assets, by: .largestFirst), ["b", "c", "a"])
    }

    func testMaxSizePresetSkipsPhotosAlreadyUnderTheLimit() {
        func photo(size: Int64) -> AssetSummary {
            AssetSummary(
                id: "p", mediaType: .photo, creationDate: nil, modificationDate: nil,
                pixelWidth: 4000, pixelHeight: 3000, duration: 0, fileSize: size,
                filename: "p.JPG", isFavorite: false, isBurst: false, burstIdentifier: nil,
                isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
            )
        }
        let preset = PhotoCompressionPreset.maxSize(megabytes: 4.5)
        XCTAssertEqual(preset.targetBytes, 4_500_000)
        XCTAssertTrue(PhotoCompressionViewModel.isAlreadyUnderTarget(photo(size: 4_500_000), preset: preset))
        XCTAssertFalse(PhotoCompressionViewModel.isAlreadyUnderTarget(photo(size: 4_500_001), preset: preset))
        XCTAssertFalse(PhotoCompressionViewModel.isAlreadyUnderTarget(photo(size: 1),
                                                                      preset: PhotoCompressionPreset.presets[0]),
                       "quality presets never skip on size")
    }

    func testDeletePhotoOriginalsPreferenceDefaultsOn() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: #function))
        defaults.removePersistentDomain(forName: #function)
        XCTAssertTrue(AppPreferences.deletePhotoOriginalsAfterCompression(in: defaults))
        AppPreferences.saveDeletePhotoOriginalsAfterCompression(false, in: defaults)
        XCTAssertFalse(AppPreferences.deletePhotoOriginalsAfterCompression(in: defaults))
    }

    func testIsUserDeclinedMatchesPhotoKitCancelOnly() {
        let declined = NSError(domain: PHPhotosErrorDomain, code: PHPhotosError.Code.userCancelled.rawValue)
        let other = NSError(domain: PHPhotosErrorDomain, code: PHPhotosError.Code.accessUserDenied.rawValue)
        XCTAssertTrue(PhotoServiceError.isUserDeclined(declined))
        XCTAssertTrue(PhotoServiceError.isUserDeclined(PhotoServiceError.userDeclined()))
        XCTAssertFalse(PhotoServiceError.isUserDeclined(other))
        XCTAssertFalse(PhotoServiceError.isUserDeclined(PhotoServiceError.albumNotFound))
    }

    // MARK: - COMP-10: effectivePreset never upscales

    func testEffectivePresetStays1080pFor4KSource() {
        let asset = makeAsset(id: "a", pixelWidth: 3840, pixelHeight: 2160)
        let preset = VideoCompressionService.effectivePreset(for: asset, selected: CompressionPreset.presets[0])
        XCTAssertEqual(preset.id, "1080p")
    }

    func testEffectivePresetFallsBackTo720pFor720pSource() {
        let asset = makeAsset(id: "a", pixelWidth: 1280, pixelHeight: 720)
        let preset = VideoCompressionService.effectivePreset(for: asset, selected: CompressionPreset.presets[0])
        XCTAssertEqual(preset.id, "720p")
    }

    func testEffectivePresetFallsBackTo480pFor480pSource() {
        let asset = makeAsset(id: "a", pixelWidth: 640, pixelHeight: 480)
        let preset = VideoCompressionService.effectivePreset(for: asset, selected: CompressionPreset.presets[0])
        XCTAssertEqual(preset.id, "480p")
    }

    func testEffectivePresetSub480pSourceUsesSmallestPreset() {
        let asset = makeAsset(id: "a", pixelWidth: 320, pixelHeight: 240)
        let preset = VideoCompressionService.effectivePreset(for: asset, selected: CompressionPreset.presets[0])
        XCTAssertEqual(preset.id, "480p")
    }

    func testEffectivePresetNeverUpgradesSelection() {
        let asset4K = makeAsset(id: "a", pixelWidth: 3840, pixelHeight: 2160)
        XCTAssertEqual(VideoCompressionService.effectivePreset(for: asset4K, selected: CompressionPreset.presets[2]).id, "480p")
        XCTAssertEqual(VideoCompressionService.effectivePreset(for: asset4K, selected: CompressionPreset.presets[1]).id, "720p")
    }

    func testEffectivePresetUnknownDimensionsFallsBackToSmallest() {
        let asset = makeAsset(id: "a", pixelWidth: 0, pixelHeight: 0)
        let preset = VideoCompressionService.effectivePreset(for: asset, selected: CompressionPreset.presets[0])
        XCTAssertEqual(preset.id, "480p")
    }

    func testEstimateUsesEffectivePresetAndCustomFallback() {
        let asset = makeAsset(id: "a", pixelWidth: 1280, pixelHeight: 720)
        let model = VideoCompressionViewModel()
        let standard = VideoItem(id: "a", asset: asset, selectedPreset: CompressionPreset.presets[0])
        XCTAssertEqual(model.estimateSize(for: standard), 5_000_000)
        let custom = CompressionPreset(
            id: "custom", label: "Custom", preset: "custom", description: "",
            targetLongestEdge: 640, estimatedBitrate: 6_000_000
        )
        let customItem = VideoItem(id: "a", asset: asset, selectedPreset: custom)
        XCTAssertEqual(VideoCompressionService.effectivePreset(for: asset, selected: custom).id, "custom")
        XCTAssertEqual(model.estimateSize(for: customItem), 7_500_000)
    }

    // MARK: - COMP-12: deterministic batch order

    func testSortedBatchIdsOrdersByFileSizeDescendingThenId() {
        let sizes: [String: Int64] = [
            "small": 10,
            "big": 1000,
            "medium": 500,
            "tie-a": 500,
            "tie-b": 500
        ]
        let ids = sortedBatchIds(selected: Set(sizes.keys), fileSizes: sizes)
        XCTAssertEqual(ids, ["big", "medium", "tie-a", "tie-b", "small"])
    }

    func testSortedBatchIdsMissingSizesFallbackToIdOrder() {
        let sizes: [String: Int64] = ["a": 10, "b": 0, "c": 0]
        let ids = sortedBatchIds(selected: Set(sizes.keys), fileSizes: sizes)
        XCTAssertEqual(ids, ["a", "b", "c"])
    }

    func testHistorySortOrdersEverySubsetByOriginalSizeOrQueryDate() {
        // Largest refers to the original size shown in each row. Savings and outcome
        // deliberately disagree with that order, including within equal-size pairs.
        let samples: [(original: Int64, compressed: Int64, outcome: CompressionOutcome)] = [
            (80, 10, .completed), (300, 299, .completed), (80, 0, .failed),
            (0, 0, .skipped), (200, 0, .pending), (300, 180, .completed)
        ]
        let newestFirst = samples.enumerated().map { index, sample in
            CompressionRecord(
                assetLocalIdentifier: String(index), originalSizeBytes: sample.original,
                compressedSizeBytes: sample.compressed, compressedAt: Date(timeIntervalSince1970: Double(100 - index)),
                exportPreset: "720p", outcome: sample.outcome.rawValue
            )
        }
        for mask in 0..<(1 << samples.count) {
            let records = newestFirst.enumerated().compactMap { mask & (1 << $0.offset) != 0 ? $0.element : nil }
            func ids(_ order: MediaSortOrder) -> [String] {
                CompressionHistoryView.sortedRecords(records, by: order).map(\.assetLocalIdentifier)
            }
            let largest = [300, 200, 80, 0] as [Int64]
            let expected = largest.flatMap { size in records.filter { $0.originalSizeBytes == size } }
            XCTAssertEqual(ids(.largest), expected.map(\.assetLocalIdentifier), "mask \(mask)")
            XCTAssertEqual(ids(.newest), records.map(\.assetLocalIdentifier))
            XCTAssertEqual(ids(.oldest), records.reversed().map(\.assetLocalIdentifier))
        }
    }

    // MARK: - COMP-01: history totals exclude failed records

    func testCompressionRecordSucceededAndSavedBytes() {
        let completed = CompressionRecord(
            assetLocalIdentifier: "a",
            originalSizeBytes: 100,
            compressedSizeBytes: 40,
            exportPreset: "1080p",
            outcome: "completed"
        )
        XCTAssertTrue(completed.succeeded)
        XCTAssertEqual(completed.savedBytes, 60)

        let skipped = CompressionRecord(
            assetLocalIdentifier: "b",
            originalSizeBytes: 100,
            compressedSizeBytes: 100,
            exportPreset: "1080p",
            outcome: "skipped"
        )
        // A skipped record is a deliberate outcome (kept original, no savings),
        // not a failure — it must not render a red badge.
        XCTAssertFalse(skipped.succeeded)
        XCTAssertFalse(skipped.isFailed)
        XCTAssertEqual(skipped.savedBytes, 0)

        let failed = CompressionRecord(
            assetLocalIdentifier: "c",
            originalSizeBytes: 100,
            compressedSizeBytes: 0,
            exportPreset: "1080p",
            outcome: "failed"
        )
        XCTAssertFalse(failed.succeeded)
        XCTAssertTrue(failed.isFailed)
        // COMP-01: a failed record (compressedSizeBytes == 0) must not
        // contribute its whole original size as "savings".
        XCTAssertEqual(failed.savedBytes, 0)
    }

    func testHistoryTotalSavedExcludesFailedRecords() throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext

        context.insert(CompressionRecord(
            assetLocalIdentifier: "a",
            originalSizeBytes: 1_000,
            compressedSizeBytes: 400,
            exportPreset: "1080p",
            outcome: "completed"
        ))
        context.insert(CompressionRecord(
            assetLocalIdentifier: "b",
            originalSizeBytes: 2_000,
            compressedSizeBytes: 1_800,
            exportPreset: "720p",
            outcome: "skipped"
        ))
        context.insert(CompressionRecord(
            assetLocalIdentifier: "c",
            originalSizeBytes: 3_000,
            compressedSizeBytes: 0,
            exportPreset: "1080p",
            outcome: "failed"
        ))
        try context.save()

        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        let totalSaved = records.reduce(Int64(0)) { $0 + $1.savedBytes }
        // Only the completed record contributes (1000 - 400).
        XCTAssertEqual(totalSaved, 600)
    }

    // MARK: - Kept-both durability (PR #2: kill with the Originals Kept
    // alert open must not delete the saved copy on next launch)

    func testKeptBothDeclineLeavesDurableNonPendingRow() throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext

        let swap = try CompressionSwap(
            mediaType: .video,
            assetId: "kept-test",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: context
        )
        swap.recordReplacement(id: "copy-1", size: 50)
        swap.finalizeKeptBoth()

        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        XCTAssertEqual(records.count, 1)
        let row = try XCTUnwrap(records.first)
        // Non-pending rows are invisible to reconcile, so a later launch can
        // never resolve this row to deleteOrphanThenFail.
        XCTAssertEqual(row.outcome, CompressionOutcome.kept.rawValue)
        XCTAssertTrue(row.isKept)
        XCTAssertFalse(row.succeeded)
        XCTAssertFalse(row.isFailed)
        XCTAssertEqual(row.savedBytes, 0)
        XCTAssertEqual(row.replacementAssetLocalIdentifier, "copy-1")
    }

    func testKeptBothRowPromotesToCompletedOnTryAgain() throws {
        let schema = Schema([CompressionRecord.self])
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        container = try ModelContainer(for: schema, configurations: [configuration])
        let context = container.mainContext

        let swap = try CompressionSwap(
            mediaType: .video,
            assetId: "kept-promote-test",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: context
        )
        swap.recordReplacement(id: "copy-1", size: 50)
        swap.finalizeKeptBoth()
        // finalizeKeptBoth deliberately leaves the swap live so Try Again can
        // still promote the row.
        swap.finalizeCompleted(compressedSize: 50)

        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.outcome, CompressionOutcome.completed.rawValue)
        XCTAssertTrue(records.first?.succeeded == true)
    }
}
