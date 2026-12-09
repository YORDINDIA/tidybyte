import os
import XCTest
@testable import Tidybyte

/// The Smart Categories scan hands its checkpoint callback only the results
/// found since the previous callback. These tests pin that contract: the
/// batches rebuild the scan's results in order and exactly once, cancellation
/// returns what was found, resuming starts a fresh sequence, and the view
/// model's accumulation matches the service.
final class CategorizationDeltaTests: XCTestCase {

    private struct Batch: Sendable, Equatable {
        let ids: [String]
        let next: Int
    }

    @MainActor
    private func makeService() -> PhotoCategorizationService {
        PhotoCategorizationService(photoService: PhotoLibraryService(), visionService: VisionAnalysisService())
    }

    /// What the scan should report, worked out without the scan: a photo is
    /// found when `found(index)` holds, and the loop calls back after every
    /// index that is a multiple of ten, with the results since the last call.
    private func expected(
        count: Int, start: Int, found: (Int) -> Bool
    ) -> (batches: [Batch], tail: [String]) {
        var batches: [Batch] = []
        var pending: [String] = []
        for index in start..<count {
            if found(index) { pending.append(String(index)) }
            if index % 10 == 0 {
                batches.append(Batch(ids: pending, next: index + 1))
                pending = []
            }
        }
        return (batches, pending)
    }

    // MARK: - The batches rebuild the results

    @MainActor
    func testBatchesRebuildTheResultsInOrderAndExactlyOnce() async {
        let service = makeService()
        let found: @Sendable (Int) -> Bool = { $0 % 3 != 0 }
        for count in [0, 1, 2, 9, 10, 11, 21, 40, 101] {
            let photos = (0..<count).map { makeAsset(id: String($0)) }
            for start in Set([0, 7, 25, count]).filter({ $0 <= count }).sorted() {
                let seen = OSAllocatedUnfairLock(initialState: [Batch]())
                let results = await Task {
                    await service.scan(
                        photoCount: count,
                        startIndex: start,
                        progress: { _ in },
                        checkpoint: { added, next in
                            seen.withLock { $0.append(Batch(ids: added.map(\.id), next: next)) }
                        },
                        classify: { @Sendable index in
                            guard found(index) else { return nil }
                            let asset = photos[index]
                            return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                        }
                    )
                }.value
                let batches = seen.withLock { $0 }
                let reference = expected(count: count, start: start, found: found)
                let label = "count=\(count), start=\(start)"

                XCTAssertEqual(batches, reference.batches, label)
                let delivered = batches.flatMap(\.ids)
                XCTAssertEqual(results.map(\.id), delivered + reference.tail, label)
                XCTAssertEqual(Set(delivered).count, delivered.count, "no result is delivered twice: \(label)")
                XCTAssertEqual(results.map(\.id), (start..<count).filter(found).map(String.init), label)
            }
        }
    }

    /// A run that resumes at `startIndex` reports only its own results, with
    /// cursors counted in the full list.
    @MainActor
    func testResumeReportsOnlyTheNewResultsAndTheFullListCursor() async {
        let service = makeService()
        let photos = (0..<45).map { makeAsset(id: String($0)) }
        let seen = OSAllocatedUnfairLock(initialState: [Batch]())
        let results = await Task {
            await service.scan(
                photoCount: photos.count,
                startIndex: 25,
                progress: { _ in },
                checkpoint: { added, next in
                    seen.withLock { $0.append(Batch(ids: added.map(\.id), next: next)) }
                },
                classify: { @Sendable index in
                    let asset = photos[index]
                    return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                }
            )
        }.value
        let batches = seen.withLock { $0 }
        XCTAssertEqual(batches.map(\.next), [31, 41])
        XCTAssertEqual(batches[0].ids, (25...30).map(String.init))
        XCTAssertEqual(batches[1].ids, (31...40).map(String.init))
        XCTAssertEqual(results.map(\.id), (25..<45).map(String.init))
    }

    // MARK: - Cancellation

    @MainActor
    func testCancellationReturnsEverythingFoundAndNeverMoreThanWasDelivered() async {
        enum Stop: Equatable, Sendable {
            case photo(Int), checkpoint(Int)
        }
        let service = makeService()
        let count = 23
        let photos = (0..<count).map { makeAsset(id: String($0)) }
        let found: @Sendable (Int) -> Bool = { $0 % 2 == 0 }
        for start in [0, 5] {
            let indices = start..<count
            let checkpoints = indices.filter { $0.isMultiple(of: 10) }.map { $0 + 1 }
            for stop in indices.map(Stop.photo) + checkpoints.map(Stop.checkpoint) {
                let seen = OSAllocatedUnfairLock(initialState: [Batch]())
                let results = await Task {
                    await service.scan(
                        photoCount: count,
                        startIndex: start,
                        progress: { _ in },
                        checkpoint: { added, next in
                            seen.withLock { $0.append(Batch(ids: added.map(\.id), next: next)) }
                            if stop == .checkpoint(next) { withUnsafeCurrentTask { $0?.cancel() } }
                        },
                        classify: { @Sendable index in
                            if stop == .photo(index) { withUnsafeCurrentTask { $0?.cancel() } }
                            guard found(index) else { return nil }
                            let asset = photos[index]
                            return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                        }
                    )
                }.value
                let completed: Int
                switch stop {
                case .photo(let index): completed = index + 1
                case .checkpoint(let next): completed = next
                }
                let label = "start=\(start), stop=\(stop)"
                let returned = results.map(\.id)
                let delivered = seen.withLock { $0 }.flatMap(\.ids)
                XCTAssertEqual(returned, (start..<completed).filter(found).map(String.init), label)
                XCTAssertEqual(Array(returned.prefix(delivered.count)), delivered,
                               "the delivered batches are a prefix of the returned results: \(label)")
                if case .checkpoint = stop {
                    XCTAssertEqual(returned, delivered, "a cancel inside a callback loses nothing: \(label)")
                }
            }
        }
    }

    /// The tail (results after the last callback) is not lost on a cancel: the
    /// cursor the callback reported does not cover those photos either, so a
    /// resume from it scans them again. Delivered batches plus the resumed
    /// run's results are every result, once, for a cancel at any photo.
    @MainActor
    func testResumingFromTheLastDeliveredCursorLosesNoTailResult() async {
        let service = makeService()
        let count = 37
        let photos = (0..<count).map { makeAsset(id: String($0)) }
        let found: @Sendable (Int) -> Bool = { $0 % 3 != 1 }
        let everything = (0..<count).filter(found).map(String.init)
        for stop in 0..<count {
            let seen = OSAllocatedUnfairLock(initialState: [Batch]())
            _ = await Task {
                await service.scan(
                    photoCount: count,
                    startIndex: 0,
                    progress: { _ in },
                    checkpoint: { added, next in
                        seen.withLock { $0.append(Batch(ids: added.map(\.id), next: next)) }
                    },
                    classify: { @Sendable index in
                        if index == stop { withUnsafeCurrentTask { $0?.cancel() } }
                        guard found(index) else { return nil }
                        let asset = photos[index]
                        return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                    }
                )
            }.value
            let batches = seen.withLock { $0 }
            let cursor = batches.last?.next ?? 0
            let resumed = await Task {
                await service.scan(
                    photoCount: count,
                    startIndex: cursor,
                    progress: { _ in },
                    checkpoint: { _, _ in },
                    classify: { @Sendable index in
                        guard found(index) else { return nil }
                        let asset = photos[index]
                        return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                    }
                )
            }.value
            XCTAssertEqual(batches.flatMap(\.ids) + resumed.map(\.id), everything, "cancel at photo \(stop)")
        }
    }

    // MARK: - The view model's buffer

    @MainActor
    func testViewModelAccumulationMatchesTheServiceResults() async {
        let service = makeService()
        let found: @Sendable (Int) -> Bool = { $0 % 4 != 1 }
        for (count, start) in [(30, 0), (37, 0), (37, 12), (10, 0), (11, 0), (0, 0)] {
            let photos = (0..<count).map { makeAsset(id: String($0)) }
            let model = SmartCategoriesViewModel()
            let results = await Task {
                await service.scan(
                    photoCount: count,
                    startIndex: start,
                    progress: { _ in },
                    checkpoint: { added, next in
                        await model.accumulateCheckpoint(added, cursor: next)
                    },
                    classify: { @Sendable index in
                        guard found(index) else { return nil }
                        let asset = photos[index]
                        return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                    }
                )
            }.value
            let reference = expected(count: count, start: start, found: found)
            let label = "count=\(count), start=\(start)"
            // The buffer holds every result up to the last callback; the rest
            // reach the view model only through the returned array.
            let returned = results.map(\.id)
            XCTAssertEqual(model.checkpointPartial.map(\.id), Array(returned.dropLast(reference.tail.count)), label)
            XCTAssertEqual(model.checkpointPartial.map(\.id) + reference.tail, returned, label)
        }
    }

    // MARK: - Helpers

    private func makeAsset(id: String) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: .now,
            modificationDate: .now,
            pixelWidth: 4000,
            pixelHeight: 3000,
            duration: 0,
            fileSize: 1_000_000,
            filename: "photo.jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }
}
