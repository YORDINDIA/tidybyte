import CoreGraphics
import Foundation
import UIKit

/// The photo library as the people scan sees it. Tests use a fake.
protocol PeopleLibrary: Sendable {
    /// The ids that are still in the library.
    func existingIds(_ ids: [String]) async -> Set<String>
    /// Photos, newest first. `ids` nil means the whole library. Reads properties only, never resources.
    func photos(ids: [String]?) async -> [PeoplePhoto]
    /// The photo at analysis size. nil when only iCloud has it or it cannot be read. Never uses the network.
    func analysisImage(assetId: String) async -> CGImage?
}

struct PeoplePhoto: Equatable, Sendable {
    let id: String
    let creationDate: Date?
    let modificationDate: Date?
}

extension PhotoLibraryService: PeopleLibrary {
    func photos(ids: [String]?) async -> [PeoplePhoto] {
        let filter: SwipeFilter = ids.map { .customAssetIds($0) } ?? .allMedia
        return await fetchDeckListing(filter: filter)
            .filter { $0.mediaType == .photo }
            .map { PeoplePhoto(id: $0.id, creationDate: $0.creationDate, modificationDate: $0.modificationDate) }
            .sorted { ($0.creationDate ?? .distantPast, $0.id) > ($1.creationDate ?? .distantPast, $1.id) }
    }

    func analysisImage(assetId: String) async -> CGImage? {
        await loadAnalysisImage(for: assetId, targetSize: CGSize(width: FaceEmbedder.analysisEdge, height: FaceEmbedder.analysisEdge))?.cgImage
    }
}

/// Analyzes photos for faces and stores one feature print per eligible face.
/// Photos already analyzed with this revision and modification date are skipped,
/// so an interrupted scan resumes where it stopped.
actor PeopleScanner {
    struct Summary: Equatable, Sendable {
        /// Photos analyzed in this run.
        var analyzed = 0
        /// Photos already analyzed with this revision and modification date.
        var skipped = 0
        /// Photos that only iCloud has. Not analyzed, so the next run tries them again.
        var unavailable = 0
        /// Eligible faces stored in this run.
        var faces = 0
        /// Photos deleted from the library since the last run. Their rows are removed.
        var removed = 0
        var wasCancelled = false
    }

    /// Photos per commit. A quit or a crash loses at most this many photos of work.
    static let commitInterval = 200

    private let library: PeopleLibrary
    private let store: FaceStore

    init(library: PeopleLibrary, store: FaceStore) {
        self.library = library
        self.store = store
    }

    /// Scans `ids`, or the whole library when nil. Reports progress as a fraction, at most once per percent.
    func scan(ids: [String]? = nil, progress: @Sendable (Double) -> Void) async throws -> Summary {
        var summary = Summary()
        let known = await store.assetIdsScanned
        let deleted = known.subtracting(await library.existingIds(Array(known)))
        if !deleted.isEmpty {
            try await store.remove(assetIds: deleted)
            summary.removed = deleted.count
        }

        let photos = await library.photos(ids: ids)
        var pending: [FaceStore.PhotoScan] = []
        var reportedPercent = -1
        for (position, photo) in photos.enumerated() {
            let percent = position * 100 / max(photos.count, 1)
            if percent != reportedPercent {
                reportedPercent = percent
                progress(Double(percent) / 100)
            }
            if Task.isCancelled {
                summary.wasCancelled = true
                break
            }
            if await store.isScanned(photo.id, modifiedAt: photo.modificationDate, revision: FaceEmbedder.revision) {
                summary.skipped += 1
                continue
            }
            await ScanGovernor.shared.throttle()
            guard !Task.isCancelled else {
                summary.wasCancelled = true
                break
            }
            guard let image = await library.analysisImage(assetId: photo.id) else {
                summary.unavailable += 1
                continue
            }
            let faces = FaceEmbedder.analyze(image)
            summary.analyzed += 1
            summary.faces += faces.count
            pending.append(FaceStore.PhotoScan(assetId: photo.id, modifiedAt: photo.modificationDate,
                                               creationDate: photo.creationDate, faces: faces))
            if pending.count >= Self.commitInterval {
                guard !Task.isCancelled else {
                    summary.wasCancelled = true
                    break
                }
                try await store.commit(pending)
                pending.removeAll()
            }
        }
        if !pending.isEmpty {
            // Checked here too: a cancel that arrives after the loop must not write the last batch.
            guard !Task.isCancelled else {
                summary.wasCancelled = true
                return summary
            }
            try await store.commit(pending)
        }
        try await store.compact()
        progress(1)
        return summary
    }
}
