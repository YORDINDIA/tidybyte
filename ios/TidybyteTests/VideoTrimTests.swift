import AVFoundation
import SwiftData
import XCTest
@testable import Tidybyte

@MainActor
final class VideoTrimTests: XCTestCase {
    private var container: ModelContainer!
    private var tempFiles: [URL] = []

    override func tearDown() async throws {
        container = nil
        for url in tempFiles { try? FileManager.default.removeItem(at: url) }
        tempFiles = []
        try await super.tearDown()
    }

    // MARK: - TrimSelection

    func testSelectionStartsAsTheWholeVideo() {
        let selection = TrimSelection(duration: 42)
        XCTAssertEqual(selection.start, 0)
        XCTAssertEqual(selection.end, 42)
        XCTAssertTrue(selection.isFullLength)
    }

    func testGripsClampToTheVideoAndKeepTheMinimumLength() {
        var selection = TrimSelection(duration: 10)
        selection.moveStart(to: -3)
        XCTAssertEqual(selection.start, 0)
        selection.moveEnd(to: 99)
        XCTAssertEqual(selection.end, 10)

        selection.moveEnd(to: 4)
        selection.moveStart(to: 9)
        XCTAssertEqual(selection.start, 3, "The start stops one second before the end")
        selection.moveEnd(to: 0)
        XCTAssertEqual(selection.end, 4, "The end stops one second after the start")
        XCTAssertEqual(selection.length, 1)
        XCTAssertFalse(selection.isFullLength)
    }

    func testVideoShorterThanTheMinimumKeepsItsWholeLength() {
        var selection = TrimSelection(duration: 0.6)
        selection.moveStart(to: 0.5)
        selection.moveEnd(to: 0.1)
        XCTAssertEqual(selection.start, 0)
        XCTAssertEqual(selection.end, 0.6, accuracy: 0.0001)
    }

    func testInvalidDurationIsZero() {
        XCTAssertEqual(TrimSelection(duration: .nan).duration, 0)
        XCTAssertEqual(TrimSelection(duration: -5).duration, 0)
    }

    func testTimelineGeometryRoundTrips() {
        let x = TrimSelection.x(at: 15, width: 300, duration: 60)
        XCTAssertEqual(x, 75, accuracy: 0.001)
        XCTAssertEqual(TrimSelection.time(atX: x, width: 300, duration: 60), 15, accuracy: 0.001)
        XCTAssertEqual(TrimSelection.time(atX: -20, width: 300, duration: 60), 0)
        XCTAssertEqual(TrimSelection.time(atX: 900, width: 300, duration: 60), 60)
        XCTAssertEqual(TrimSelection.time(atX: 10, width: 0, duration: 60), 0)
    }

    func testEstimatedSizeScalesWithTheSelection() {
        var selection = TrimSelection(duration: 40)
        selection.moveStart(to: 10)
        selection.moveEnd(to: 20)
        XCTAssertEqual(selection.estimatedBytes(originalSize: 400_000_000), 100_000_000)
        XCTAssertEqual(selection.estimatedBytes(originalSize: 0), 0)
    }

    func testClockFormat() {
        XCTAssertEqual(TrimSelection.clock(0), "0:00")
        XCTAssertEqual(TrimSelection.clock(65.9), "1:05")
        XCTAssertEqual(TrimSelection.clock(3_725), "1:02:05")
    }

    func testShownLengthMatchesShownRange() {
        var selection = TrimSelection(duration: 24)
        selection.moveStart(to: 9.6)
        selection.moveEnd(to: 17.2)
        XCTAssertEqual(TrimSelection.clock(selection.start), "0:09")
        XCTAssertEqual(TrimSelection.clock(selection.end), "0:17")
        XCTAssertEqual(TrimSelection.clock(selection.shownLength), "0:08")
    }

    func testFreedBytesIsNeverNegative() {
        XCTAssertEqual(TrimResult(clipId: "c", clipSize: 30, originalSize: 100, reencoded: false).freedBytes, 70)
        XCTAssertEqual(TrimResult(clipId: "c", clipSize: 30, originalSize: 0, reencoded: false).freedBytes, 0)
    }

    // MARK: - Export

    /// Passthrough with a time range keeps the codec (no re-encode) and keeps
    /// the selected length. Cuts land on samples, so the length can be off by
    /// up to one keyframe interval (1 s in this fixture).
    func testPassthroughTrimKeepsCodecAndSelectedLength() async throws {
        let source = try await makeVideo(seconds: 6)
        let asset = AVURLAsset(url: source)
        let found = await VideoCompressionService.trimExport(for: UncheckedSendableBox(asset))
        let export = try XCTUnwrap(found)
        XCTAssertEqual(export.preset, AVAssetExportPresetPassthrough)

        let output = temporaryURL(extension: export.fileType == .mov ? "mov" : "mp4")
        let session = try XCTUnwrap(AVAssetExportSession(asset: asset, presetName: export.preset))
        session.outputURL = output
        session.outputFileType = export.fileType
        session.timeRange = CMTimeRange(
            start: CMTime(seconds: 1.5, preferredTimescale: 600),
            end: CMTime(seconds: 4.0, preferredTimescale: 600)
        )
        await session.export()
        XCTAssertEqual(session.status, .completed, String(describing: session.error))

        let clip = AVURLAsset(url: output)
        let duration = try await clip.load(.duration).seconds
        XCTAssertEqual(duration, 2.5, accuracy: 1.0)
        XCTAssertLessThan(duration, 6)
        let sourceCodec = try await codec(of: asset)
        let clipCodec = try await codec(of: clip)
        XCTAssertEqual(clipCodec, sourceCodec)
        XCTAssertEqual(clipCodec, kCMVideoCodecType_H264)
    }

    /// The App Store crash in 1.4.1 to 1.5.1: Stop during an iCloud load
    /// cancelled the session before it started, and starting it then raised an
    /// Objective-C exception.
    func testExportOfAnAlreadyCancelledTaskThrowsCancelledAndNeverStarts() async throws {
        let (session, output) = try makeExport(of: try await makeVideo(seconds: 1))
        let task = Task {
            // Runs on only once the cancel below has landed.
            while !Task.isCancelled { await Task.yield() }
            try await VideoCompressionService.run(session) { _ in }
        }
        task.cancel()
        await assertCancelled(task)
        XCTAssertEqual(session.value.status, .unknown, "The export must not start")
        XCTAssertFalse(FileManager.default.fileExists(atPath: output.path))
    }

    /// Cancels at many moments around the start. Each run must end, either
    /// cancelled or completed, and never raise.
    func testCancelRacingTheExportStartAlwaysEnds() async throws {
        let source = try await makeVideo(seconds: 1)
        for step in 0..<40 {
            let (session, _) = try makeExport(of: source)
            let task = Task.detached { try await VideoCompressionService.run(session) { _ in } }
            try await Task.sleep(for: .microseconds(step * 50))
            task.cancel()
            switch await task.result {
            case .success: XCTAssertEqual(session.value.status, .completed)
            case .failure: await assertCancelled(task)
            }
        }
    }

    func testExportCompletesWithoutACancel() async throws {
        let (session, output) = try makeExport(of: try await makeVideo(seconds: 1))
        try await VideoCompressionService.run(session) { _ in }
        XCTAssertEqual(session.value.status, .completed)
        XCTAssertTrue(FileManager.default.fileExists(atPath: output.path))
    }

    // MARK: - Swipe session

    func testReplaceRemovesTheOriginalAndUndoReturnsToTheCardBefore() async throws {
        let session = try makeSession(ids: ["a", "b", "c", "d"])
        session.deleteTrimmedOriginal = { [$0] }
        session.swipeRight() // a kept; "b" is on top
        XCTAssertEqual(session.currentAsset?.id, "b")

        let replaced = await session.replaceCurrentWithTrimmedClip(trim(), originalId: "b")
        XCTAssertTrue(replaced)
        XCTAssertEqual(session.assets.map(\.id), ["a", "c", "d"])
        XCTAssertEqual(session.currentAsset?.id, "c")
        XCTAssertEqual(session.sessionStats.deletedCount, 1)
        XCTAssertEqual(session.sessionStats.deletedBytes, 70)
        XCTAssertFalse(session.isPerformingMutation)

        await session.undo(onSuccess: {})
        XCTAssertEqual(session.currentAsset?.id, "a", "Undo must not land on the deleted original")
    }

    func testDeclinedDeleteKeepsTheCard() async throws {
        let session = try makeSession(ids: ["a", "b"])
        session.deleteTrimmedOriginal = { _ in throw PhotoServiceError.userDeclined() }

        let replaced = await session.replaceCurrentWithTrimmedClip(trim(), originalId: "a")
        XCTAssertFalse(replaced)
        XCTAssertEqual(session.assets.map(\.id), ["a", "b"])
        XCTAssertEqual(session.currentAsset?.id, "a")
        XCTAssertNil(session.errorMessage, "Don't Allow is a choice, not an error")
        XCTAssertEqual(session.sessionStats.deletedCount, 0)
    }

    func testReplacingTheLastCardFinishesTheSession() async throws {
        let session = try makeSession(ids: ["a"])
        session.deleteTrimmedOriginal = { [$0] }

        let replaced = await session.replaceCurrentWithTrimmedClip(trim(), originalId: "a")
        XCTAssertTrue(replaced)
        XCTAssertTrue(session.assets.isEmpty)
        XCTAssertTrue(session.showCompletion)
    }

    func testReplaceIgnoresACardThatIsNoLongerOnTop() async throws {
        let session = try makeSession(ids: ["a", "b"])
        var deleted: [String] = []
        session.deleteTrimmedOriginal = { id in deleted.append(id); return [id] }

        let replaced = await session.replaceCurrentWithTrimmedClip(trim(), originalId: "b")
        XCTAssertFalse(replaced)
        XCTAssertTrue(deleted.isEmpty)
    }

    // MARK: - Helpers

    private func makeExport(of source: URL) throws -> (UncheckedSendableBox<AVAssetExportSession>, URL) {
        let session = try XCTUnwrap(AVAssetExportSession(
            asset: AVURLAsset(url: source), presetName: AVAssetExportPresetPassthrough
        ))
        let output = temporaryURL(extension: "mov")
        session.outputURL = output
        session.outputFileType = .mov
        return (UncheckedSendableBox(session), output)
    }

    private func assertCancelled(_ task: Task<Void, Error>, file: StaticString = #filePath, line: UInt = #line) async {
        do {
            try await task.value
            XCTFail("Expected a cancelled export", file: file, line: line)
        } catch CompressionError.cancelled {
        } catch {
            XCTFail("Expected .cancelled, got \(error)", file: file, line: line)
        }
    }

    private func trim() -> TrimResult {
        TrimResult(clipId: "clip", clipSize: 30, originalSize: 100, reencoded: false)
    }

    private func makeSession(ids: [String]) throws -> SwipeSessionViewModel {
        let schema = Schema([SwipeRecord.self, CompressionRecord.self, StorageSnapshot.self])
        container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let session = SwipeSessionViewModel(filter: .allMedia, photoService: PhotoLibraryService(), modelContext: container.mainContext)
        session.loadDetails = { _ in [:] }
        session.assets = ids.map { id in
            AssetSummary(
                id: id, mediaType: .video, creationDate: .now, modificationDate: .now,
                pixelWidth: 1920, pixelHeight: 1080, duration: 30, fileSize: 100, filename: "\(id).mov",
                isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                isScreenshot: false, isLocallyAvailable: true
            )
        }
        return session
    }

    private func temporaryURL(extension ext: String) -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("trim-test-\(UUID().uuidString)")
            .appendingPathExtension(ext)
        tempFiles.append(url)
        return url
    }

    private func codec(of asset: AVAsset) async throws -> FourCharCode? {
        let track = try await asset.loadTracks(withMediaType: .video).first
        let formats = try await track?.load(.formatDescriptions) ?? []
        return formats.first.map(CMFormatDescriptionGetMediaSubType)
    }

    /// A small H.264 movie, 30 fps, one keyframe a second.
    private func makeVideo(seconds: Int) async throws -> URL {
        let url = temporaryURL(extension: "mov")
        let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
        let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: 320,
            AVVideoHeightKey: 240,
            AVVideoCompressionPropertiesKey: [AVVideoMaxKeyFrameIntervalKey: 30]
        ])
        input.expectsMediaDataInRealTime = false
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: 320,
            kCVPixelBufferHeightKey as String: 240
        ])
        writer.add(input)
        XCTAssertTrue(writer.startWriting())
        writer.startSession(atSourceTime: .zero)
        for frame in 0..<(seconds * 30) {
            while !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(5)) }
            let pool = try XCTUnwrap(adaptor.pixelBufferPool)
            var buffer: CVPixelBuffer?
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer)
            let pixels = try XCTUnwrap(buffer)
            CVPixelBufferLockBaseAddress(pixels, [])
            memset(CVPixelBufferGetBaseAddress(pixels), Int32(frame % 255), CVPixelBufferGetDataSize(pixels))
            CVPixelBufferUnlockBaseAddress(pixels, [])
            XCTAssertTrue(adaptor.append(pixels, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: 30)))
        }
        input.markAsFinished()
        await writer.finishWriting()
        XCTAssertEqual(writer.status, .completed, String(describing: writer.error))
        return url
    }
}
