import CoreGraphics
import Darwin
import Foundation
import ImageIO
@preconcurrency import Vision

/// This setting is confined to the read-only preview. It is not part of CleanupSettings
/// or the matcher used to prepare removal groups.
public enum VisualPreviewSensitivity: String, CaseIterable, Sendable {
    case conservative, balanced, broad

    var distanceLimit: Float {
        switch self {
        case .conservative: 0.40
        case .balanced: VisualPreFilter.distanceThreshold
        case .broad: 0.56
        }
    }

    func accepts(distance: Float) -> Bool {
        distance.isFinite && distance >= 0 && distance <= distanceLimit
    }
}

/// Deliberately not an AnalysisGroup: previews have no tool, keeper or removal semantics.
public struct VisualPreviewPair: Identifiable, Sendable {
    public let leftID: String
    public let rightID: String
    public var id: [String] { [leftID, rightID] }
    // These are rendered during the original read; the UI never reopens the source.
    // CGImage is immutable; the box also supports SDKs without Sendable annotations.
    private let leftImage: UncheckedBox<CGImage?>
    private let rightImage: UncheckedBox<CGImage?>
    public var leftThumbnail: CGImage? { leftImage.value }
    public var rightThumbnail: CGImage? { rightImage.value }

    init(leftID: String, rightID: String, leftThumbnail: CGImage? = nil, rightThumbnail: CGImage? = nil) {
        self.leftID = leftID
        self.rightID = rightID
        self.leftImage = UncheckedBox(value: leftThumbnail)
        self.rightImage = UncheckedBox(value: rightThumbnail)
    }
}

public enum VisualPreviewResult: Sendable {
    /// A comparison requires at least two successful local feature prints.
    case insufficientPhotos
    case compared([VisualPreviewPair])
}

public actor VisualSimilarityPreview {
    static let photoLimit = 250
    static let resultLimit = 40

    private struct Fingerprint {
        let id: String
        let observation: VNFeaturePrintObservation
        let hash: UInt64
        let thumbnail: CGImage?
    }

    private struct Match {
        let pair: VisualPreviewPair
        let distance: Float
    }

    public init() {}

    /// Operates on a bounded sample of the supplied scan, not the library. Folder access
    /// is held by the caller. Photos previews are explicitly local via PhotoLibraryService.
    public func analyze(
        items: [ReviewItem], approvedRoots: [URL], photos: PhotoLibraryService,
        sensitivity: VisualPreviewSensitivity
    ) async throws -> VisualPreviewResult {
        var entries: [Fingerprint] = []
        var seen = Set<String>()
        let candidates = items.lazy.filter { $0.kind == .image && $0.canAnalyze }
        for item in candidates.prefix(Self.photoLimit) {
            try Task.checkCancellation()
            guard seen.insert(item.id).inserted else { continue }
            do {
                let measurement = try await fingerprint(item, roots: approvedRoots, photos: photos)
                if let measurement {
                    entries.append(Fingerprint(
                        id: item.id, observation: measurement.observation, hash: measurement.hash,
                        thumbnail: measurement.thumbnail))
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // A cloud-only, changed or unreadable photo is not a visual candidate.
                continue
            }
        }
        try Task.checkCancellation()
        guard entries.count >= 2 else { return .insufficientPhotos }
        return .compared(try Self.closestPairs(entries, sensitivity: sensitivity))
    }

    private func fingerprint(
        _ item: ReviewItem, roots: [URL], photos: PhotoLibraryService
    ) async throws -> VisualFingerprintMeasurement? {
        if let file = item.url {
            let resolved = file.resolvingSymlinksInPath()
            guard ReviewSafety.isAllowed(resolved),
                roots.contains(where: { ReviewSafety.contains(resolved, in: $0.resolvingSymlinksInPath()) }),
                let identity = item.identity, try ReviewSafety.identity(at: file) == identity
            else { return nil }
            // Do not trust the snapshot's isDownloaded bit or Foundation's cached resource values.
            let fresh = URL(fileURLWithPath: resolved.path)
            let values = try fresh.resourceValues(forKeys: [.isUbiquitousItemKey, .ubiquitousItemDownloadingStatusKey])
            var info = stat()
            guard lstat(fresh.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG,
                (info.st_flags & UInt32(SF_DATALESS)) == 0,
                values.isUbiquitousItem != true || values.ubiquitousItemDownloadingStatus == .current
            else { return nil }
            return try ImageQualityAnalysis.visualFingerprint(fresh)
        }
        guard item.photoID != nil else { return nil }
        let file = try await photos.analysisPreview(item)
        do {
            try Task.checkCancellation()
            let measurement = try ImageQualityAnalysis.visualFingerprint(file)
            await photos.releaseAnalysisPreview(file)
            return measurement
        } catch {
            await photos.releaseAnalysisPreview(file)
            throw error
        }
    }

    private static func closestPairs(
        _ entries: [Fingerprint], sensitivity: VisualPreviewSensitivity
    ) throws -> [VisualPreviewPair] {
        let hashes = Dictionary(uniqueKeysWithValues: entries.map { ($0.id, $0.hash) })
        let neighbors = VisualPreFilter.buildNeighborAdjacency(
            ids: entries.map(\.id), pairs: VisualPreFilter.candidatePairs(hashes))
        var matches: [Match] = []
        for index in entries.indices {
            try Task.checkCancellation()
            let left = entries[index]
            for otherIndex in neighbors[index] {
                let right = entries[otherIndex]
                var distance: Float = 0
                guard (try? left.observation.computeDistance(&distance, to: right.observation)) != nil,
                    sensitivity.accepts(distance: distance)
                else { continue }
                matches.append(Match(
                    pair: VisualPreviewPair(
                        leftID: left.id, rightID: right.id,
                        leftThumbnail: left.thumbnail, rightThumbnail: right.thumbnail), distance: distance))
            }
        }
        return matches.sorted {
            if $0.distance != $1.distance { return $0.distance < $1.distance }
            if $0.pair.leftID != $1.pair.leftID { return $0.pair.leftID < $1.pair.leftID }
            return $0.pair.rightID < $1.pair.rightID
        }.prefix(Self.resultLimit).map(\.pair)
    }
}

struct VisualFingerprintMeasurement {
    let observation: VNFeaturePrintObservation
    let hash: UInt64
    let thumbnail: CGImage?
}

extension ImageQualityAnalysis {
    /// The manual preview needs only a local thumbnail and a feature print, not OCR,
    /// classification, quality scoring or existing cleanup recommendations.
    static func visualFingerprint(_ url: URL) throws -> VisualFingerprintMeasurement? {
        try autoreleasepool {
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: 512,
                kCGImageSourceCreateThumbnailWithTransform: true
            ]
            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
                let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
            else { return nil }
            let feature = VNGenerateImageFeaturePrintRequest()
            feature.revision = VNGenerateImageFeaturePrintRequestRevision2
            try VNImageRequestHandler(cgImage: image, options: [:]).perform([feature])
            guard let observation = feature.results?.first else { return nil }
            let scale = min(1, 144 / Double(max(image.width, image.height)))
            let width = max(1, Int(Double(image.width) * scale))
            let height = max(1, Int(Double(image.height) * scale))
            let context = CGContext(
                data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            context?.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return VisualFingerprintMeasurement(
                observation: observation, hash: perceptualHash64(of: image), thumbnail: context?.makeImage())
        }
    }
}
