import CoreGraphics
import Foundation

/// Reads one photo's image for analysis. The production loader runs with network
/// access off, so an iCloud-only photo is not downloaded.
protocol OrganizeImageLoading: Sendable {
    func image(for assetId: String, isScreenshot: Bool) async -> CGImage?
}

/// Loads analysis images from the shared photo library. Screenshots decode at
/// 2048 px for OCR. Other photos decode at 512 px, as Smart Categories does.
struct PhotoLibraryImageLoader: OrganizeImageLoading {
    let photoService: PhotoLibraryService

    func image(for assetId: String, isScreenshot: Bool) async -> CGImage? {
        let edge: CGFloat = isScreenshot ? 2048 : 512
        return await photoService.loadAnalysisImage(for: assetId, targetSize: CGSize(width: edge, height: edge))?.cgImage
    }
}

/// Rules shared by the pipeline, the screen and the tests.
enum OrganizeAnalysis {
    /// Bump when the classifier, the gate, the table or a stored field changes.
    /// Rows written by an older version are analyzed again.
    static let pipelineVersion = 2

    /// Half the cores, at least 2, at most 4.
    static func workerCount(activeProcessors: Int) -> Int {
        min(max(activeProcessors / 2, 2), 4)
    }

    static var defaultWorkerCount: Int {
        workerCount(activeProcessors: ProcessInfo.processInfo.activeProcessorCount)
    }

    /// Splits photos (newest first) into windows of `ScanWindow.budget`. A window
    /// is the unit of progress and of the proposal refresh.
    static func windows(of photos: [OrganizeListedPhoto]) -> [[OrganizeListedPhoto]] {
        var windows: [[OrganizeListedPhoto]] = []
        var rest = photos[...]
        while !rest.isEmpty {
            let count = ScanWindow.budget(remaining: rest.count) ?? rest.count
            windows.append(Array(rest.prefix(count)))
            rest = rest.dropFirst(count)
        }
        return windows
    }

    /// The row for an analyzed photo. Scores and labels are rounded to keep rows short.
    static func record(_ photo: OrganizeListedPhoto, _ result: OrganizeVisionResult) -> LibraryAnalysisRecord {
        var record = LibraryAnalysisRecord(id: photo.id, modified: photo.modificationDate, pipeline: pipelineVersion)
        record.scores = result.categoryScores.mapValues { ($0 * 1000).rounded() / 1000 }
        record.labels = result.topLabels.mapValues { ($0 * 100).rounded() / 100 }
        if photo.isScreenshot {
            record.topic = ScreenshotTopic.classify(result.recognizedText)?.rawValue
        }
        return record
    }

    /// The row for a photo that had no readable image.
    static func unavailable(_ photo: OrganizeListedPhoto) -> LibraryAnalysisRecord {
        var record = LibraryAnalysisRecord(id: photo.id, modified: photo.modificationDate, pipeline: pipelineVersion)
        record.unavailable = true
        return record
    }
}

struct OrganizeAnalysisProgress: Sendable, Equatable {
    /// Photos handled in this call so far, readable or not.
    let processed: Int
    let total: Int
}

struct OrganizeAnalysisReport: Sendable, Equatable {
    var analyzed = 0
    var unavailable = 0
    /// Vision could not analyze the photo. No row is written, so the next run tries it again.
    var failed = 0
    /// The call ended before its last photo: stopped, or cancelled.
    var wasStopped = false
}

/// What one photo's analysis produced.
enum OrganizePhotoOutcome: Sendable {
    case stored(LibraryAnalysisRecord)
    case noImage(LibraryAnalysisRecord)
    case visionFailed
    case cancelled
}

/// Analyzes photos with a few workers and stores the rows. The view model stops
/// it when the app enters the background, through `shouldStop`.
actor OrganizeAnalysisPipeline {
    private let store: LibraryAnalysisStore
    private let images: any OrganizeImageLoading
    private let vision: any OrganizeVisionAnalyzing
    private let workers: Int

    init(store: LibraryAnalysisStore, images: any OrganizeImageLoading, vision: any OrganizeVisionAnalyzing,
         workers: Int = OrganizeAnalysis.defaultWorkerCount) {
        self.store = store
        self.images = images
        self.vision = vision
        self.workers = max(1, workers)
    }

    /// Analyzes `photos` in order, with at most `workers` in flight. Rows are
    /// committed every `LibraryAnalysisStore.batchSize` photos and at the end, so a
    /// stopped or cancelled call keeps what it finished. `shouldStop` is read after
    /// each photo finishes. Once it returns true, no new photo starts, and photos
    /// already in flight finish.
    func analyze(_ photos: [OrganizeListedPhoto],
                 pace: @escaping @Sendable () async -> Void,
                 shouldStop: @escaping @Sendable () async -> Bool = { false },
                 progress: @escaping @Sendable (OrganizeAnalysisProgress) -> Void) async throws -> OrganizeAnalysisReport {
        var report = OrganizeAnalysisReport()
        var buffer: [LibraryAnalysisRecord] = []
        var step = ProgressStep()
        var processed = 0
        var stopped = false
        try await withThrowingTaskGroup(of: OrganizePhotoOutcome.self) { group in
            var iterator = photos.makeIterator()
            for _ in 0..<workers {
                guard let photo = iterator.next() else { break }
                group.addTask { await self.measure(photo, pace: pace) }
            }
            while let finished = try await group.next() {
                processed += 1
                switch finished {
                case .stored(let row):
                    buffer.append(row)
                    report.analyzed += 1
                case .noImage(let row):
                    buffer.append(row)
                    report.unavailable += 1
                case .visionFailed:
                    report.failed += 1
                case .cancelled:
                    break
                }
                if buffer.count >= LibraryAnalysisStore.batchSize {
                    try await store.append(buffer)
                    buffer.removeAll(keepingCapacity: true)
                }
                let fraction = Float(processed) / Float(photos.count)
                if step.advances(to: fraction) {
                    progress(OrganizeAnalysisProgress(processed: processed, total: photos.count))
                }
                if await shouldStop() { stopped = true }
                if !stopped, !Task.isCancelled, let photo = iterator.next() {
                    group.addTask { await self.measure(photo, pace: pace) }
                }
            }
        }
        if !buffer.isEmpty {
            try await store.append(buffer)
        }
        report.wasStopped = stopped || processed < photos.count
        return report
    }

    /// One photo: pacing, then the image, then Vision. Nonisolated, so the workers
    /// run in parallel instead of queueing on this actor.
    nonisolated private func measure(_ photo: OrganizeListedPhoto,
                                     pace: @Sendable () async -> Void) async -> OrganizePhotoOutcome {
        await pace()
        guard !Task.isCancelled else { return .cancelled }
        let image = await images.image(for: photo.id, isScreenshot: photo.isScreenshot)
        // PhotoKit returns nil for a request it cancelled. That is not an iCloud-only photo.
        guard !Task.isCancelled else { return .cancelled }
        guard let image else {
            return .noImage(OrganizeAnalysis.unavailable(photo))
        }
        let result = vision.analyze(image, isScreenshot: photo.isScreenshot)
        guard result.succeeded else { return .visionFailed }
        return .stored(OrganizeAnalysis.record(photo, result))
    }
}
