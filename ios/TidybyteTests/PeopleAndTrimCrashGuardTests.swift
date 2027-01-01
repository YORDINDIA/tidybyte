import AVFoundation
import CoreGraphics
import XCTest
@testable import Tidybyte

/// Damaged face data, and closing the trim editor early, must not crash.
/// Vectors are synthetic: no personal photo is used.
final class PeopleAndTrimCrashGuardTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory
            .appending(path: "face-guard-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    private var binURL: URL { directory.appending(path: "faces.bin") }
    private var indexURL: URL { directory.appending(path: "faces-index.json") }

    // MARK: - Clustering

    func testRowWithoutFiniteDistancesKeepsItsOwnLabel() {
        for bad in [Float.nan, .infinity] {
            for badRow in 0..<4 {
                var pairwise = [Float](repeating: 0.1, count: 6)
                for other in 0..<4 where other != badRow {
                    pairwise[FaceRanker.pairIndex(min(badRow, other), max(badRow, other), count: 4)] = bad
                }

                let labels = FaceRanker.averageLinkageLabels(pairwise: pairwise, count: 4, cut: 0.66)

                XCTAssertEqual(labels.count, 4)
                let good = Set((0..<4).filter { $0 != badRow }.map { labels[$0] })
                XCTAssertEqual(good.count, 1, "The good rows stay one cluster")
                XCTAssertFalse(good.contains(labels[badRow]))
            }
        }
    }

    func testClusteringEndsWhenNoDistanceIsFinite() {
        for bad in [Float.nan, .infinity] {
            let labels = FaceRanker.averageLinkageLabels(pairwise: [Float](repeating: bad, count: 10), count: 5, cut: 0.66)
            XCTAssertEqual(Set(labels).count, 5)
        }
    }

    func testSeedGroupsLeaveOutRowsWithInvalidValues() {
        let dimension = FaceRanker.dimension
        var vectors: [Float] = []
        for row in 0..<7 {
            var vector = [Float](repeating: 0, count: dimension)
            vector[0] = 1
            vector[1] = Float(row) * 0.001
            if row == 0 { vector[2] = .nan }
            if row == 3 { vector[2] = .infinity }
            vectors += vector
        }

        let groups = FaceRanker.seedGroups(vectors: vectors, qualities: [Float](repeating: 0.9, count: 7), count: 7)

        XCTAssertEqual(groups.map { Set($0) }, [[1, 2, 4, 5, 6]])
    }

    // MARK: - Face file

    private func photo(_ id: String, value: Float16) -> FaceStore.PhotoScan {
        let face = FaceRecord(box: CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4), quality: 0.8,
                              vector: [Float16](repeating: value, count: FaceEmbedder.vectorLength))
        let date = Date(timeIntervalSince1970: 1_000)
        return FaceStore.PhotoScan(assetId: id, modifiedAt: date, creationDate: date, faces: [face])
    }

    func testShortReadThrows() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", value: 1), photo("a2", value: 2)])
        let handle = try FileHandle(forWritingTo: binURL)
        try handle.truncate(atOffset: UInt64(FaceStore.rowBytes + 10))
        try handle.close()

        let keys = await store.faces().map(\.key)
        do {
            _ = try await store.vectors(forKeys: keys)
            XCTFail("A short row must not be returned")
        } catch {}
        do {
            try await store.forEachBlock(size: 2) { _, _ in XCTFail("A short block must not be returned") }
            XCTFail("A short block must throw")
        } catch {}
    }

    func testCompactKeepsTheRightRowsWhenTheIndexSaveFails() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", value: 1), photo("a2", value: 2)])
        try await store.remove(assetIds: ["a1"])
        // A folder in the index's place makes the atomic write fail.
        try FileManager.default.removeItem(at: indexURL)
        try FileManager.default.createDirectory(at: indexURL, withIntermediateDirectories: true)

        do {
            try await store.compact()
            XCTFail("The failed index save must be reported")
        } catch {}

        let keys = await store.faces().map(\.key)
        let (faces, values) = try await store.vectors(forKeys: keys)
        XCTAssertEqual(faces.map(\.assetId), ["a2"])
        XCTAssertEqual(values, [Float](repeating: 2, count: FaceEmbedder.vectorLength))
        XCTAssertFalse(FileManager.default.fileExists(atPath: indexURL.path), "The stale index is gone")
        let relaunched = await FaceStore(directory: directory).faceCount
        XCTAssertEqual(relaunched, 0)
    }

    // MARK: - Trim editor

    @MainActor
    private func makeTrimModel() -> VideoTrimViewModel {
        let asset = AssetSummary(
            id: "video", mediaType: .video, creationDate: nil, modificationDate: nil,
            pixelWidth: 100, pixelHeight: 100, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
        return VideoTrimViewModel(asset: asset, service: VideoCompressionService(photoService: .shared))
    }

    @MainActor
    func testTeardownBeforeTheLoadEndsCreatesNoPlayer() async {
        let model = makeTrimModel()
        model.teardown()
        await model.prepare(UncheckedSendableBox<AVAsset>(AVMutableComposition()))
        XCTAssertNil(model.player)
        XCTAssertEqual(model.loadState, .loading)
    }

    @MainActor
    func testOpenEditorStillGetsItsPlayer() async {
        let model = makeTrimModel()
        await model.prepare(UncheckedSendableBox<AVAsset>(AVMutableComposition()))
        XCTAssertNotNil(model.player)
        XCTAssertEqual(model.loadState, .ready)
        model.teardown()
        XCTAssertNil(model.player)
    }
}
