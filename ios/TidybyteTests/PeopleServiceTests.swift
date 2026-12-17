import CoreGraphics
import XCTest
@testable import Tidybyte

/// Seed-group cache, deleted-photo pruning and scan cancellation. Uses a real store in a temporary folder and synthetic vectors.
final class PeopleServiceTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: "people-service-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    /// Five photos with the same vector, so they form one seed group.
    private func photos(_ prefix: String) -> [FaceStore.PhotoScan] {
        let vector = [Float16](repeating: 0.5, count: FaceEmbedder.vectorLength)
        return (0..<5).map { n in
            FaceStore.PhotoScan(
                assetId: "\(prefix)\(n)", modifiedAt: nil, creationDate: Date(timeIntervalSince1970: Double(n)),
                faces: [FaceRecord(box: CGRect(x: 0.1 + 0.01 * CGFloat(n), y: 0.2, width: 0.3, height: 0.4), quality: 0.9, vector: vector)])
        }
    }

    private func photo(_ id: String) -> PeoplePhoto {
        PeoplePhoto(id: id, creationDate: Date(timeIntervalSince1970: 1_000), modificationDate: Date(timeIntervalSince1970: 1_000))
    }

    func testSeedGroupsComputeOnceUntilFacesChange() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit(photos("a"))
        let service = PeopleService(library: StubLibrary(), store: store, isEnabled: { true }, hasFullAccess: { true })
        let before = await service.seedComputations
        XCTAssertEqual(before, 0, "nothing is computed before the first need")

        let first = try await service.seedGroups()
        let second = try await service.seedGroups()
        let computedOnce = await service.seedComputations
        XCTAssertEqual(computedOnce, 1)
        XCTAssertEqual(first, second)

        try await store.commit(photos("b"))
        _ = try await service.seedGroups()
        let afterCommit = await service.seedComputations
        XCTAssertEqual(afterCommit, 2)

        try await store.remove(assetIds: ["a0"])
        _ = try await service.seedGroups()
        let afterRemove = await service.seedComputations
        XCTAssertEqual(afterRemove, 3)

        await service.deleteAllFaceData()
        _ = try await service.seedGroups()
        let afterDelete = await service.seedComputations
        XCTAssertEqual(afterDelete, 4)
    }

    func testStatusLeavesOutPhotosDeletedFromTheLibrary() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit(photos("a"))
        let service = PeopleService(library: StubLibrary(existing: ["a1", "a2", "a3", "a4"]), store: store, isEnabled: { true }, hasFullAccess: { true })

        let status = await service.status()

        XCTAssertEqual(status, PeopleStatus(photosScanned: 4, faces: 4))
        let size = (try? FileManager.default.attributesOfItem(atPath: directory.appending(path: "faces.bin").path)[.size] as? Int) ?? -1
        XCTAssertEqual(size, 4 * FaceStore.rowBytes, "the row of the deleted photo is compacted away")
    }

    func testDeletingFaceDataStopsARunningScan() async throws {
        let library = StubLibrary(photos: (0..<40).map { photo("s\($0)") }, delay: .milliseconds(20))
        let service = PeopleService(library: library, store: FaceStore(directory: directory), isEnabled: { true }, hasFullAccess: { true })
        let scan = Task { try await service.scan(progress: { _ in }) }
        try await Task.sleep(for: .milliseconds(100))

        await service.deleteAllFaceData()
        let summary = try await scan.value

        XCTAssertTrue(summary.wasCancelled)
        let files = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        XCTAssertEqual(files, [], "the scan must not write after the delete")
    }

    func testScanIsRefusedWhenPeopleIsOff() async throws {
        let library = StubLibrary(photos: [photo("o1")])
        let service = PeopleService(library: library, store: FaceStore(directory: directory), isEnabled: { false }, hasFullAccess: { true })

        do {
            _ = try await service.scan(progress: { _ in })
            XCTFail("a scan must not start while People is off")
        } catch {
            XCTAssertEqual(error as? PeopleServiceError, .turnedOff)
        }
        let files = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        XCTAssertEqual(files, [])
    }

    /// Limited access lists only the selected photos. The missing ones are not deleted, so no row may go.
    func testLimitedAccessKeepsRowsOfPhotosItCannotList() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit(photos("a"))
        let service = PeopleService(library: StubLibrary(existing: ["a1", "a2", "a3", "a4"]), store: store,
                                    isEnabled: { true }, hasFullAccess: { false })

        let status = await service.status()

        XCTAssertEqual(status, PeopleStatus(photosScanned: 5, faces: 5))
    }

    func testScanIsRefusedWithLimitedAccess() async throws {
        let library = StubLibrary(photos: [photo("l1")])
        let service = PeopleService(library: library, store: FaceStore(directory: directory), isEnabled: { true }, hasFullAccess: { false })

        do {
            _ = try await service.scan(progress: { _ in })
            XCTFail("a scan must not start with limited access")
        } catch {
            XCTAssertEqual(error as? PeopleServiceError, .needsFullAccess)
        }
        let files = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        XCTAssertEqual(files, [])
    }
}

/// A library with the given photos. Every id exists unless `existing` says otherwise. Each image takes `delay`.
private struct StubLibrary: PeopleLibrary {
    var existing: Set<String>?
    var photos: [PeoplePhoto] = []
    var delay: Duration?

    func existingIds(_ ids: [String]) async -> Set<String> {
        existing.map { Set(ids).intersection($0) } ?? Set(ids)
    }

    func photos(ids: [String]?) async -> [PeoplePhoto] { photos }

    func analysisImage(assetId: String) async -> CGImage? {
        if let delay { try? await Task.sleep(for: delay) }
        return CGContext(data: nil, width: 64, height: 64, bitsPerComponent: 8, bytesPerRow: 0,
                         space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?
            .makeImage()
    }
}
