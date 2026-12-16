import CoreGraphics
import XCTest
@testable import Tidybyte

/// New-photo suggestions: which undecided photos count, the top-page gate, and the saved-person rule.
final class PeopleSuggestionTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: "people-suggestion-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    /// A ranked face, nearest first, at `distance` from the confirmed set.
    private func face(_ key: String, asset: String, distance: Float) -> FaceItem {
        var item = FaceItem(key: key, assetId: asset, box: CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4),
                            quality: 0.9, creationDate: nil, distance: nil)
        item.distance = distance
        return item
    }

    func testDecidedPhotosNeverCount() {
        let ranking = [
            face("a1", asset: "p1", distance: 0.2), face("a2", asset: "p2", distance: 0.2),
            face("a3", asset: "p3", distance: 0.2), face("a4", asset: "p4", distance: 0.2),
            face("a5", asset: "p5", distance: 0.3)
        ]

        let count = PeopleSuggestion.newPhotoCount(ranking: ranking, decidedAssets: ["p1"], threshold: 0.66)

        XCTAssertEqual(count, 4, "p1 is decided, so p2...p5 are the new photos")
    }

    func testTopPageNeedsThreeMatchesOrThereIsNoSuggestion() {
        let ranking = [
            face("a1", asset: "p1", distance: 0.2), face("a2", asset: "p2", distance: 0.3),
            face("a3", asset: "p3", distance: 0.9), face("a4", asset: "p4", distance: 0.95)
        ]

        XCTAssertNil(PeopleSuggestion.newPhotoCount(ranking: ranking, decidedAssets: [], threshold: 0.66))
    }

    func testOnlyFacesWithinThresholdCount() {
        let ranking = [
            face("a1", asset: "p1", distance: 0.5), face("a2", asset: "p2", distance: 0.7),
            face("a3", asset: "p3", distance: 0.2), face("a4", asset: "p4", distance: 0.3)
        ]

        let count = PeopleSuggestion.newPhotoCount(ranking: ranking, decidedAssets: [], threshold: 0.66)

        XCTAssertEqual(count, 3)
    }

    func testPhotosAreCountedOnceEvenWithSeveralMatchingFaces() {
        let ranking = [
            face("a1", asset: "p1", distance: 0.1), face("a2", asset: "p1", distance: 0.12),
            face("a3", asset: "p2", distance: 0.1), face("a4", asset: "p3", distance: 0.1)
        ]

        XCTAssertEqual(PeopleSuggestion.newPhotoCount(ranking: ranking, decidedAssets: [], threshold: 0.66), 3)
    }

    func testOnlyPeopleWithAnAlbumGetSuggestions() async throws {
        let store = FaceStore(directory: directory)
        let vector = [Float16](repeating: 0.5, count: FaceEmbedder.vectorLength)
        let box = CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4)
        try await store.commit((0..<8).map { n in
            FaceStore.PhotoScan(assetId: "p\(n)", modifiedAt: nil, creationDate: Date(timeIntervalSince1970: Double(n)),
                                faces: [FaceRecord(box: box, quality: 0.9, vector: vector)])
        })
        let person = FaceStore.PersonRecord(id: UUID(), name: "Sam",
                                            confirmedKeys: [FaceItem.key(assetId: "p0", box: box), FaceItem.key(assetId: "p1", box: box)],
                                            rejectedKeys: [])
        try await store.savePerson(person)

        let withoutAlbum = try await PeopleService(library: AllPhotosExist(), store: store, isEnabled: { true }, hasFullAccess: { true }).suggestions()
        XCTAssertEqual(withoutAlbum, [])

        let service = PeopleService(library: AllPhotosExist(), store: store, isEnabled: { true }, hasFullAccess: { true },
                                    albumExists: { id in id == person.id })
        let suggestions = try await service.suggestions()
        XCTAssertEqual(suggestions.map(\.newPhotoCount), [6], "p2...p7 are undecided")
        XCTAssertEqual(suggestions.first?.confirmed.count, 2)
    }
}

/// A library in which every photo still exists.
private struct AllPhotosExist: PeopleLibrary {
    func existingIds(_ ids: [String]) async -> Set<String> { Set(ids) }
    func photos(ids: [String]?) async -> [PeoplePhoto] { [] }
    func analysisImage(assetId: String) async -> CGImage? { nil }
}
