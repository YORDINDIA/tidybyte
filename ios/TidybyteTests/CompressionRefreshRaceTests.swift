import SwiftData
import XCTest
@testable import Tidybyte

/// A library fetch can land after a compression batch or a delete has started.
/// The batch holds row positions, so the list must not shrink under it.
@MainActor
final class CompressionRefreshRaceTests: XCTestCase {
    private enum Busy: CaseIterable { case compressing, deleting }

    private func makeContainer() throws -> ModelContainer {
        let schema = Schema([CompressionRecord.self])
        return try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .video, creationDate: nil, modificationDate: nil,
            pixelWidth: 1920, pixelHeight: 1080, duration: 10, fileSize: 1_000_000,
            filename: "\(id).MOV", isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func makeModel() -> VideoCompressionViewModel {
        let model = VideoCompressionViewModel()
        model.videos = ["a", "b", "c"].map { VideoItem(id: $0, asset: asset($0)) }
        return model
    }

    private func start(_ busy: Busy, on model: VideoCompressionViewModel) {
        switch busy {
        case .compressing: model.isCompressing = true
        case .deleting: model.isDeleting = true
        }
    }

    func testARefreshThatLandsDuringABatchOrDeleteKeepsTheRows() async throws {
        let container = try makeContainer()
        for busy in Busy.allCases {
            let model = makeModel()
            await model.refresh(modelContext: container.mainContext) {
                self.start(busy, on: model)
                return [self.asset("a")]
            }
            XCTAssertEqual(model.videos.map(\.id), ["a", "b", "c"], "\(busy)")
            XCTAssertEqual(model.item(id: "c")?.id, "c", "\(busy)")
        }
    }

    func testALoadThatLandsDuringABatchOrDeleteKeepsTheRowsAndStopsLoading() async throws {
        let container = try makeContainer()
        for busy in Busy.allCases {
            let model = makeModel()
            await model.load(modelContext: container.mainContext) {
                XCTAssertTrue(model.isLoading)
                self.start(busy, on: model)
                return [self.asset("a")]
            }
            XCTAssertEqual(model.videos.map(\.id), ["a", "b", "c"], "\(busy)")
            XCTAssertFalse(model.isLoading, "\(busy)")
        }
    }

    func testAnUndisturbedRefreshStillReplacesTheRows() async throws {
        let container = try makeContainer()
        let model = makeModel()
        await model.refresh(modelContext: container.mainContext) { [self.asset("b")] }
        XCTAssertEqual(model.videos.map(\.id), ["b"])
        XCTAssertNil(model.item(id: "c"))
    }

    /// A finished removal of "b". The tests apply it while a fetch that still
    /// lists "b" waits.
    private func removalOfB(in context: ModelContext) throws -> OriginalsCommit.Outcome {
        let swap = try CompressionSwap(mediaType: .video, assetId: "b", originalSize: 2, exportPreset: "720p", modelContext: context)
        return OriginalsCommit.Outcome(
            committed: [PendingOriginal(assetId: "b", originalSize: 2, compressedSize: 1, swap: swap)], kept: []
        )
    }

    func testARefreshFromBeforeAFinishedRemovalDoesNotBringTheVideoBack() async throws {
        let container = try makeContainer()
        let model = makeModel()
        let removal = try removalOfB(in: container.mainContext)
        let before = ["a", "b", "c"].map { asset($0) }
        await model.refresh(modelContext: container.mainContext) {
            model.applyOriginalRetry(removal, success: {})
            return before
        }
        XCTAssertEqual(model.videos.map(\.id), ["a", "c"])
        let after = ["a", "c", "d"].map { asset($0) }
        await model.refresh(modelContext: container.mainContext) { after }
        XCTAssertEqual(model.videos.map(\.id), ["a", "c", "d"], "a later refresh works again")
    }

    func testARefreshFromBeforeAFinishedRemovalDoesNotBringThePhotoBack() async throws {
        let container = try makeContainer()
        let model = PhotoCompressionViewModel()
        model.showAllPhotos = true
        let removal = try removalOfB(in: container.mainContext)
        let photos = ["a", "b", "c"].map { makeTestAsset(id: $0, filename: "\($0).jpg") }
        await model.refresh(modelContext: container.mainContext) { photos }
        XCTAssertEqual(model.photos.map(\.id), ["a", "b", "c"])
        await model.refresh(modelContext: container.mainContext) {
            model.applyOriginalRetry(removal, success: {})
            return photos
        }
        XCTAssertEqual(model.photos.map(\.id), ["a", "c"])
        model.showAllPhotos = false
        model.showAllPhotos = true
        XCTAssertEqual(model.photos.map(\.id), ["a", "c"], "the filter reads the same list")
    }

    func testAnOlderFetchNeverReplacesANewerOne() {
        var order = ListFetchOrder()
        let older = order.begin()
        let newer = order.begin()
        XCTAssertTrue(order.accept(newer))
        XCTAssertFalse(order.accept(older))
        let running = order.begin()
        order.rowsChanged()
        XCTAssertFalse(order.accept(running))
        XCTAssertTrue(order.accept(order.begin()))
    }

    func testDetachedWorkStopsWhenItsCallerIsCancelled() async {
        let (started, signal) = AsyncStream.makeStream(of: Void.self)
        let caller = Task {
            await runDetached { () -> Bool in
                signal.yield()
                let deadline = Date().addingTimeInterval(30)
                while !Task.isCancelled, Date() < deadline { Thread.sleep(forTimeInterval: 0.005) }
                return Task.isCancelled
            }
        }
        for await _ in started { break }
        caller.cancel()
        let sawCancel = await caller.value
        XCTAssertTrue(sawCancel)
    }

    func testAPhotoStateForAMissingRowIsIgnored() {
        let model = PhotoCompressionViewModel()
        model.photos = [PhotoItem(id: "a", asset: asset("a"))]
        model.setCompressionState(.copySaved, at: 1)
        model.setCompressionState(.copySaved, at: -1)
        XCTAssertEqual(model.photos.count, 1)
        guard case .waiting = model.item(id: "a")?.compressionState else {
            return XCTFail("a missing row changed another row")
        }
    }
}
