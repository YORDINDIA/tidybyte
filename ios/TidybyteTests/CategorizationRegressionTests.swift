import XCTest
@testable import Tidybyte

/// Regression tests for the Smart Categories taxonomy mapping (D-05) and the
/// Photo Quality (Blurry) eligibility rules (D-04). Covers the pure helpers
/// and the resumable scan loop with a deterministic per-photo classifier.
final class CategorizationRegressionTests: XCTestCase {

    // MARK: - bucket(forIdentifier:) normalization (D-05)

    func testExactMatch() {
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "food"), .food)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "whiteboard"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "sunset_sunrise"), .nature)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "dog"), .pets)
    }

    /// Keys that no Vision revision 2 identifier matches. They were dropped
    /// or replaced, so they must not map to a bucket any more.
    func testRetiredKeysNoLongerMatch() {
        let retired = ["meal", "beverage", "dish", "snack", "produce", "cuisine", "pet", "puppy", "landscape",
                       "field", "sea", "menu", "coast", "cloud", "sunset", "sunrise", "paper", "letter"]
        for identifier in retired {
            XCTAssertNil(PhotoCategorizationService.bucket(forIdentifier: identifier), identifier)
        }
    }

    /// Live replacements for the retired keys map to the bucket the retired key was meant for.
    func testReplacementKeysMapToTheirBuckets() {
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "shore"), .nature)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "cloudy"), .nature)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "printed_page"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "envelope"), .documents)
    }

    func testCaseDifferences() {
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "Food"), .food)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "WHITEBOARD"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "Mountain"), .nature)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "Dog"), .pets)
    }

    func testSpaceVsUnderscore() {
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "baked_goods"), .food)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "baked goods"), .food)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "  Baked Goods  "), .food)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: " ocean "), .nature)
    }

    func testUnknownIdentifierReturnsNil() {
        XCTAssertNil(PhotoCategorizationService.bucket(forIdentifier: "quantum_computing"))
        XCTAssertNil(PhotoCategorizationService.bucket(forIdentifier: ""))
        XCTAssertNil(PhotoCategorizationService.bucket(forIdentifier: "   "))
        XCTAssertNil(PhotoCategorizationService.bucket(forIdentifier: "MixedCase"))
    }

    // MARK: - Priority order (D-05)

    /// Text-heavy content lands in `.memes` only for screenshots; every other
    /// text-heavy capture is a document/receipt/whiteboard.
    func testTextHeavyPrecedenceDocumentsBeforeMemes() {
        XCTAssertEqual(PhotoCategorizationService.textHeavyBucket(isScreenshot: false), .documents)
        XCTAssertEqual(PhotoCategorizationService.textHeavyBucket(isScreenshot: true), .memes)
    }

    /// Label-driven document identifiers must resolve to `.documents` and
    /// never collapse into the memes bucket.
    func testDocumentIdentifiersMapToDocuments() {
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "document"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "receipt"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "whiteboard"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "printed_page"), .documents)
        XCTAssertEqual(PhotoCategorizationService.bucket(forIdentifier: "newspaper"), .documents)
    }

    @MainActor
    func testCancellationInsidePhotoOrCheckpointNeverPublishesCompletion() async {
        let service = PhotoCategorizationService(photoService: PhotoLibraryService(), visionService: VisionAnalysisService())
        enum Stop: Equatable, Sendable {
            case photo(Int), checkpoint(Int), finish
        }
        for count in [0, 1, 2, 10, 11, 20, 21, 22] {
            let photos = (0..<count).map { makeAsset(id: String($0)) }
            for start in Set([0, max(0, count - 2), count]).sorted() {
                let indices = start..<count
                let checkpoints = indices.filter { $0.isMultiple(of: 10) }.map { $0 + 1 }
                for stop in [.finish] + indices.map(Stop.photo) + checkpoints.map(Stop.checkpoint) {
                    let (updates, sink) = AsyncStream<Float>.makeStream()
                    let ids = await Task {
                        await service.scan(
                            photoCount: photos.count,
                            startIndex: start,
                            progress: { sink.yield($0) },
                            checkpoint: { _, next in
                                if stop == .checkpoint(next) { withUnsafeCurrentTask { $0?.cancel() } }
                            },
                            classify: { @Sendable index in
                                let asset = photos[index]
                                if stop == .photo(index) {
                                    withUnsafeCurrentTask { $0?.cancel() }
                                }
                                return CategorizedPhoto(id: asset.id, asset: asset, categories: [.other])
                            }
                        ).map(\.id)
                    }.value
                    sink.finish()
                    var values: [Float] = []
                    for await update in updates { values.append(update) }
                    let completed: Int
                    switch stop {
                    case .photo(let index): completed = index + 1
                    case .checkpoint(let next): completed = next
                    case .finish: completed = count
                    }
                    XCTAssertEqual(ids, photos[start..<completed].map(\.id))
                    XCTAssertEqual(values, values.sorted())
                    XCTAssertEqual(values.filter { $0 == 1 }.count, count > 0 && stop == .finish ? 1 : 0,
                                   "count=\(count), start=\(start), stop=\(stop)")
                }
            }
        }
    }

    @MainActor
    func testRoundedCountsCannotReportCompletionBeforeTheCheckpoint() async {
        // Resume at the penultimate photo of a large library. This scans only
        // the suffix without allocating millions of assets for the fixture.
        let total = 16_777_232
        XCTAssertEqual(Float(total - 1), Float(total))
        let service = PhotoCategorizationService(photoService: PhotoLibraryService(), visionService: VisionAnalysisService())
        let (updates, sink) = AsyncStream<Float>.makeStream()
        _ = await Task {
            await service.scan(photoCount: total, startIndex: total - 2, progress: { sink.yield($0) }, checkpoint: { _, next in
                XCTAssertEqual(next, total - 1)
                withUnsafeCurrentTask { $0?.cancel() }
            }, classify: { @Sendable _ in nil })
        }.value
        sink.finish()
        var values: [Float] = []
        for await value in updates { values.append(value) }
        XCTAssertEqual(values, [Float(1).nextDown])
    }

    // MARK: - Blurry eligibility (D-04)

    func testQualityEligibilityAcrossPhotoSubtypes() {
        // 3601038 and 79686cc. Live Photos follow the same exclusion policy.
        for bits in 0..<8 {
            let screenshot = bits & 1 != 0, portrait = bits & 2 != 0, live = bits & 4 != 0
            let asset = makeAsset(isScreenshot: screenshot, isLivePhoto: live, isPortraitMode: portrait)
            XCTAssertEqual(BlurryPhotosViewModel.shouldAnalyze(asset), !(screenshot || portrait), "flags=\(bits)")
        }
    }

    // MARK: - Helpers

    private func makeAsset(
        id: String = UUID().uuidString,
        isScreenshot: Bool = false,
        isLivePhoto: Bool = false,
        isPortraitMode: Bool = false
    ) -> AssetSummary {
        var asset = AssetSummary(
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
            isLivePhoto: isLivePhoto,
            isScreenshot: isScreenshot,
            isLocallyAvailable: true
        )
        asset.isPortraitMode = isPortraitMode
        return asset
    }
}
