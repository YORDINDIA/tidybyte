import CoreGraphics
import XCTest
@testable import Tidybyte

/// The confirm loop across sessions: a person's rejected faces stay hidden when the same group is opened again.
@MainActor
final class PersonConfirmModelTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: "person-confirm-model-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    /// Thirty photos with one face each. Every face has the same vector, so every face ranks as a match.
    /// Page one holds 24, so six photos stay undecided for the next session.
    private func makeService() async throws -> PeopleService {
        let store = FaceStore(directory: directory)
        let vector = [Float16](repeating: 0.5, count: FaceEmbedder.vectorLength)
        try await store.commit((0..<30).map { n in
            FaceStore.PhotoScan(
                assetId: "p\(n)", modifiedAt: nil, creationDate: Date(timeIntervalSince1970: Double(n)),
                faces: [FaceRecord(box: CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4), quality: 0.9, vector: vector)])
        })
        return PeopleService(library: NoLibrary(), store: store, isEnabled: { true }, hasFullAccess: { true })
    }

    func testRejectedFaceIsNotShownInANewSession() async throws {
        let service = try await makeService()
        let faces = await service.allFaces()
        let seed = try XCTUnwrap(faces.first { $0.assetId == "p14" })
        let first = PersonConfirmModel(seed: [seed], service: service)
        await first.loadIfNeeded()
        let rejected = try XCTUnwrap(first.session.page.first { $0.key != seed.key })
        first.toggleWrong(rejected.key)
        await first.next()

        let second = PersonConfirmModel(seed: [seed], service: service)
        await second.loadIfNeeded()

        XCTAssertEqual(second.personId, first.personId, "the same group reopens the same person")
        XCTAssertFalse(second.session.page.isEmpty)
        XCTAssertFalse(second.session.page.contains { $0.key == rejected.key })
    }
}

private struct NoLibrary: PeopleLibrary {
    func existingIds(_ ids: [String]) async -> Set<String> { Set(ids) }
    func photos(ids: [String]?) async -> [PeoplePhoto] { [] }
    func analysisImage(assetId: String) async -> CGImage? { nil }
}
