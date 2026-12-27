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
