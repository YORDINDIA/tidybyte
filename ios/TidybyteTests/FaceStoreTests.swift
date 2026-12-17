import CoreGraphics
import XCTest
@testable import Tidybyte

/// Face index tests. Vectors are synthetic: no personal photo is used.
final class FaceStoreTests: XCTestCase {
    private var directory: URL!
    private var suiteName: String!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: "face-store-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
        suiteName = "FaceStoreTests.\(UUID().uuidString)"
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        UserDefaults(suiteName: suiteName)?.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    private func vector(_ seed: Int) -> [Float16] {
        (0..<FaceEmbedder.vectorLength).map { Float16(Float(($0 * 31 + seed * 7) % 97) / 96) }
    }

    private func face(_ seed: Int, x: CGFloat? = nil) -> FaceRecord {
        // Each seed gets its own box, so face keys do not collide.
        FaceRecord(box: CGRect(x: x ?? 0.01 * CGFloat(seed), y: 0.2, width: 0.3, height: 0.4), quality: 0.8, vector: vector(seed))
    }

    private func photo(_ id: String, faces: [FaceRecord], day: Double = 1_000) -> FaceStore.PhotoScan {
        FaceStore.PhotoScan(assetId: id, modifiedAt: Date(timeIntervalSince1970: day),
                            creationDate: Date(timeIntervalSince1970: day), faces: faces)
    }

    func testAppendThenReloadKeepsFacesAndScans() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([
            photo("a1", faces: [face(1), face(2)]),
            photo("a2", faces: [face(3, x: 0.5)])
        ])
        let reloaded = FaceStore(directory: directory)
        let count = await reloaded.faceCount
        let scanned = await reloaded.assetIdsScanned
        let scannedAgain = await reloaded.isScanned("a1", modifiedAt: Date(timeIntervalSince1970: 1_000), revision: FaceEmbedder.revision)
        XCTAssertEqual(count, 3)
        XCTAssertEqual(scanned, ["a1", "a2"])
        XCTAssertTrue(scannedAgain)
    }

    func testFloat16RoundTripKeepsExactValues() async throws {
        var values = [Float16](repeating: 0, count: FaceEmbedder.vectorLength)
        let exact: [Float16] = [0.5, -1.25, 2.0, 0.0009765625, 1000]
        for (index, value) in exact.enumerated() { values[index] = value }
        values[5] = Float16(0.1)
        let record = FaceRecord(box: CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4), quality: 0.9, vector: values)

        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", faces: [record])])
        let key = FaceItem.key(assetId: "a1", box: record.box)
        let (_, read) = try await FaceStore(directory: directory).vectors(forKeys: [key])

        XCTAssertEqual(read.count, FaceEmbedder.vectorLength)
        XCTAssertEqual(Array(read[0..<5]), exact.map { Float($0) })
        XCTAssertEqual(read[5], Float(Float16(0.1)))
    }

    func testRemoveByAssetIdsDropsOnlyThosePhotos() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([
            photo("a1", faces: [face(1), face(2)]),
            photo("a2", faces: [face(3)]),
            photo("a3", faces: [face(4)])
        ])
        try await store.remove(assetIds: ["a1", "a3"])

        let reloaded = FaceStore(directory: directory)
        let remaining = await reloaded.faces().map(\.assetId)
        let scanned = await reloaded.assetIdsScanned
        XCTAssertEqual(remaining, ["a2"])
        XCTAssertEqual(scanned, ["a2"])
    }

    func testDeleteAllRemovesFilesAndPeople() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", faces: [face(1)])])
        try await store.savePerson(FaceStore.PersonRecord(id: UUID(), name: "Test", confirmedKeys: [], rejectedKeys: []))

        await store.deleteAll()

        let count = await store.faceCount
        let people = await store.persons()
        XCTAssertEqual(count, 0)
        XCTAssertEqual(people, [])
        XCTAssertFalse(FileManager.default.fileExists(atPath: directory.appending(path: "faces.bin").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: directory.appending(path: "faces-index.json").path))
        let reloaded = FaceStore(directory: directory)
        let reloadedCount = await reloaded.faceCount
        XCTAssertEqual(reloadedCount, 0)
    }

    func testPersonRecordSurvivesReload() async throws {
        let id = UUID()
        let store = FaceStore(directory: directory)
        try await store.savePerson(FaceStore.PersonRecord(id: id, name: "Sam", confirmedKeys: ["k1"], rejectedKeys: ["k2"]))

        let people = await FaceStore(directory: directory).persons()
        XCTAssertEqual(people, [FaceStore.PersonRecord(id: id, name: "Sam", confirmedKeys: ["k1"], rejectedKeys: ["k2"])])
    }

    func testForEachBlockReadsEveryFaceOnce() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([
            photo("a1", faces: [face(1), face(2)]),
            photo("a2", faces: [face(3), face(4), face(5)])
        ])
        var seen: [String] = []
        var floats = 0
        try await store.forEachBlock(size: 2) { faces, values in
            seen += faces.map(\.key)
            floats += values.count
        }
        XCTAssertEqual(seen.count, 5)
        XCTAssertEqual(Set(seen).count, 5)
        XCTAssertEqual(floats, 5 * FaceEmbedder.vectorLength)
    }

    func testInconsistentIndexIsClearedOnLoad() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var index = FaceStore.Index()
        index.binRows = 10
        try JSONEncoder().encode(index).write(to: directory.appending(path: "faces-index.json"))

        let count = await FaceStore(directory: directory).faceCount
        XCTAssertEqual(count, 0)
    }

    func testDeleteAllRemovesTheWholeDirectory() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", faces: [face(1)])])
        try Data("old".utf8).write(to: directory.appending(path: "faces.bin.bak"))
        try Data("future".utf8).write(to: directory.appending(path: "future.bin"))

        await store.deleteAll()

        XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
    }

    func testPeopleDirectoryIsExcludedFromBackup() async throws {
        let store = FaceStore(directory: directory)
        try await store.commit([photo("a1", faces: [face(1)])])

        let values = try directory.resourceValues(forKeys: [.isExcludedFromBackupKey])
        XCTAssertEqual(values.isExcludedFromBackup, true)
    }

    func testIndexMismatchKeepsPersonRecords() async throws {
        let id = UUID()
        let store = FaceStore(directory: directory)
        try await store.savePerson(FaceStore.PersonRecord(id: id, name: "Sam", confirmedKeys: ["k1"], rejectedKeys: []))
        var index = FaceStore.Index()
        index.binRows = 10
        try JSONEncoder().encode(index).write(to: directory.appending(path: "faces-index.json"))

        let people = await FaceStore(directory: directory).persons()
        XCTAssertEqual(people.map(\.id), [id])
    }

    func testPeopleBetaIsOffByDefault() {
        let defaults = UserDefaults(suiteName: suiteName)!
        XCTAssertFalse(AppPreferences.peopleBetaEnabled(in: defaults))
        AppPreferences.savePeopleBetaEnabled(true, in: defaults)
        XCTAssertTrue(AppPreferences.peopleBetaEnabled(in: defaults))
    }
}
