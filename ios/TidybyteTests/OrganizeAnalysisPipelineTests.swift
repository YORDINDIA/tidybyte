import CoreGraphics
import XCTest
@testable import Tidybyte

final class OrganizeAnalysisPipelineTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func photos(_ count: Int) -> [OrganizeListedPhoto] {
        (0..<count).map {
            OrganizeListedPhoto(id: "p\($0)", creationDate: Date(timeIntervalSince1970: Double($0)),
                                modificationDate: nil, isScreenshot: false, burstIdentifier: nil, location: nil)
        }
    }

    func testStoresRowsAndMarksMissingImagesUnavailable() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        let pipeline = OrganizeAnalysisPipeline(store: store, images: FakeImages(missing: ["p1"]),
                                                vision: FakeVision(), workers: 2)

        let report = try await pipeline.analyze(photos(2), pace: {}, progress: { _ in })

        XCTAssertEqual(report.analyzed, 1)
        XCTAssertEqual(report.unavailable, 1)
        let records = await store.records
        XCTAssertEqual(records["p1"]?.unavailable, true)
        XCTAssertEqual(records["p0"]?.unavailable, false)
        XCTAssertEqual(records["p0"]?.scores["meals"] ?? 0, 0.9, accuracy: 0.001)
    }

    func testEveryAnalyzedRowReachesTheFile() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        let pipeline = OrganizeAnalysisPipeline(store: store, images: FakeImages(missing: []),
                                                vision: FakeVision(), workers: 3)

        _ = try await pipeline.analyze(photos(450), pace: {}, progress: { _ in })

        let text = try String(contentsOf: directory.appending(path: "analysis.log"), encoding: .utf8)
        XCTAssertEqual(text.split(separator: "\n").count, 451, "header plus 450 rows")
    }

    func testRequestedStopKeepsTheRowsAlreadyFinished() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        let pipeline = OrganizeAnalysisPipeline(store: store, images: FakeImages(missing: []),
                                                vision: FakeVision(), workers: 2)
        let counter = Counter()
        let stop = StopFlag()

        let report = try await pipeline.analyze(photos(450), pace: {
            if await counter.next() == 250 { await stop.set() }
        }, shouldStop: { await stop.isSet }, progress: { _ in })

        XCTAssertTrue(report.wasStopped)
        let stored = await store.records.count
        XCTAssertGreaterThanOrEqual(stored, 200, "the first full batch is kept")
        XCTAssertLessThan(stored, 450, "photos after the stop are not analyzed")
    }

    func testVisionFailureWritesNoRowSoItIsNotMistakenForICloud() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        let pipeline = OrganizeAnalysisPipeline(store: store, images: FakeImages(missing: []),
                                                vision: FakeVision(succeeds: false), workers: 2)

        let report = try await pipeline.analyze(photos(3), pace: {}, progress: { _ in })

        XCTAssertEqual(report.failed, 3)
        XCTAssertEqual(report.unavailable, 0)
        let isEmpty = await store.records.isEmpty
        XCTAssertTrue(isEmpty)
    }

    func testMissingVisionResultsAreFailuresNotEmptyAnalyses() {
        let noLabels = OrganizeVisionResult.make(classifications: nil as [TestLabel]?, recognizedText: [], isScreenshot: false)
        XCTAssertFalse(noLabels.succeeded)
        let noText = OrganizeVisionResult.make(classifications: [] as [TestLabel], recognizedText: nil, isScreenshot: true)
        XCTAssertFalse(noText.succeeded)
        let noMatches = OrganizeVisionResult.make(classifications: [] as [TestLabel], recognizedText: [], isScreenshot: false)
        XCTAssertTrue(noMatches.succeeded, "a photo with no labels is still analyzed")
    }

    func testCancelledLoadsWriteNoUnavailableRows() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        let pipeline = OrganizeAnalysisPipeline(store: store, images: SlowImages(),
                                                vision: FakeVision(), workers: 2)

        let run = Task { try await pipeline.analyze(photos(4), pace: {}, progress: { _ in }) }
        try await Task.sleep(for: .milliseconds(20))
        run.cancel()
        _ = try? await run.value

        let isEmpty = await store.records.isEmpty
        XCTAssertTrue(isEmpty, "a load cut short by cancel is not a photo that is only in iCloud")
    }

    func testNeverExceedsTheWorkerCount() async throws {
        let vision = FakeVision()
        let pipeline = OrganizeAnalysisPipeline(store: LibraryAnalysisStore(directory: directory),
                                                images: FakeImages(missing: []), vision: vision, workers: 3)

        _ = try await pipeline.analyze(photos(60), pace: {}, progress: { _ in })

        XCTAssertGreaterThan(vision.peak, 0)
        XCTAssertLessThanOrEqual(vision.peak, 3)
    }
}

private struct FakeImages: OrganizeImageLoading {
    let missing: Set<String>

    func image(for assetId: String, isScreenshot: Bool) async -> CGImage? {
        guard !missing.contains(assetId) else { return nil }
        let context = CGContext(data: nil, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                space: CGColorSpaceCreateDeviceRGB(),
                                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        return context.makeImage()
    }
}

/// Takes a while, then returns nil even when the task was cancelled, as PhotoKit does.
private struct SlowImages: OrganizeImageLoading {
    func image(for assetId: String, isScreenshot: Bool) async -> CGImage? {
        try? await Task.sleep(for: .milliseconds(100))
        return nil
    }
}

/// Counts calls and the most that run at once.
private final class FakeVision: OrganizeVisionAnalyzing, @unchecked Sendable {
    private let lock = NSLock()
    private var inFlight = 0
    private(set) var peak = 0
    private let succeeds: Bool

    init(succeeds: Bool = true) {
        self.succeeds = succeeds
    }

    func analyze(_ image: CGImage, isScreenshot: Bool) -> OrganizeVisionResult {
        lock.lock()
        inFlight += 1
        peak = max(peak, inFlight)
        lock.unlock()
        Thread.sleep(forTimeInterval: 0.001)
        lock.lock()
        inFlight -= 1
        lock.unlock()
        return OrganizeVisionResult(succeeded: succeeds, categoryScores: ["meals": 0.9], topLabels: ["food": 0.8],
                                    recognizedText: [])
    }
}

private struct TestLabel: LabelObservation {
    let identifier: String
    let confidence: Float
    var hasPrecisionRecallCurve: Bool { false }

    func hasMinimumPrecision(_ precision: Float, forRecall recall: Float) -> Bool { false }
}

private actor StopFlag {
    private(set) var isSet = false

    func set() {
        isSet = true
    }
}

private actor Counter {
    private var value = 0

    func next() -> Int {
        value += 1
        return value
    }
}
