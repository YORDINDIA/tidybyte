import CoreGraphics
import XCTest
@testable import Tidybyte

/// Scan bookkeeping with a fake library and blank images. Face detection is not
/// the subject here, so the photos contain no face.
final class PeopleScannerTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: "people-scanner-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    private func blankImage() throws -> CGImage {
        let context = try XCTUnwrap(CGContext(
            data: nil, width: 256, height: 256, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        return try XCTUnwrap(context.makeImage())
    }

    private func photo(_ id: String) -> PeoplePhoto {
        PeoplePhoto(id: id, creationDate: Date(timeIntervalSince1970: 1_000), modificationDate: Date(timeIntervalSince1970: 1_000))
    }

    func testUnavailablePhotosAreTriedAgainLater() async throws {
        let image = try blankImage()
        let library = FakePeopleLibrary(photos: ["p1", "p2", "p3"].map(photo), image: image, unavailable: ["p1"])
        let store = FaceStore(directory: directory)
        let scanner = PeopleScanner(library: library, store: store)

        let first = try await scanner.scan(progress: { _ in })
        let scannedAfterFirst = await store.assetIdsScanned
        XCTAssertEqual(first.analyzed, 2)
        XCTAssertEqual(first.unavailable, 1)
        XCTAssertEqual(scannedAfterFirst, ["p2", "p3"])

        await library.makeAvailable("p1")
        let second = try await scanner.scan(progress: { _ in })
        XCTAssertEqual(second.analyzed, 1)
        XCTAssertEqual(second.skipped, 2)
    }

    func testDeletedPhotosAreRemovedFromTheIndex() async throws {
        let image = try blankImage()
        let library = FakePeopleLibrary(photos: ["p1", "p2"].map(photo), image: image, unavailable: [])
        let store = FaceStore(directory: directory)
        let scanner = PeopleScanner(library: library, store: store)
        _ = try await scanner.scan(progress: { _ in })

        await library.remove("p2")
        let summary = try await scanner.scan(progress: { _ in })

        let scanned = await store.assetIdsScanned
        XCTAssertEqual(summary.removed, 1)
        XCTAssertEqual(scanned, ["p1"])
    }
}

/// A library that holds the given photos. Every readable photo has the same blank image.
private actor FakePeopleLibrary: PeopleLibrary {
    private var photos: [PeoplePhoto]
    private let image: CGImage
    private var unavailable: Set<String>

    init(photos: [PeoplePhoto], image: CGImage, unavailable: Set<String>) {
        self.photos = photos
        self.image = image
        self.unavailable = unavailable
    }

    func makeAvailable(_ id: String) {
        unavailable.remove(id)
    }

    func remove(_ id: String) {
        photos.removeAll { $0.id == id }
    }

    func existingIds(_ ids: [String]) -> Set<String> {
        Set(ids).intersection(photos.map(\.id))
    }

    func photos(ids: [String]?) -> [PeoplePhoto] {
        guard let ids else { return photos }
        return photos.filter { ids.contains($0.id) }
    }

    func analysisImage(assetId: String) -> CGImage? {
        unavailable.contains(assetId) ? nil : image
    }
}
