import Photos
import UIKit
import Vision

struct DuplicateGroup: Identifiable, Sendable {
    let id: String
    let assets: [AssetSummary]
    let bestAssetId: String
    let type: DuplicateType
}

extension DuplicateGroup: Hashable {
    static func == (lhs: DuplicateGroup, rhs: DuplicateGroup) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

enum DuplicateType: String, Sendable {
    case exact
    case visual
}

/// Result of an exact duplicate scan: the groups plus how many assets were
/// skipped because they are not on this device (iCloud-only; DUP-03).
struct ExactDuplicateResult: Sendable {
    let groups: [DuplicateGroup]
    let skippedCount: Int
}

/// State that can be committed while the exact scan is in flight. Asset
/// summaries are deliberately not persisted here. The next run resolves the
/// current summaries from PhotoKit and keeps only ids that still exist.
struct ExactDuplicateCheckpoint: Codable, Sendable, Equatable {
    let cursor: Int
    let hashGroups: [String: [String]]
    let skippedCount: Int
}

/// State that can be committed while the visual scan is in flight. Vision
/// feature prints are process-local, so a resumed run rebuilds those prints
/// and starts the comparison phase at the saved anchor. Completed groups are
/// retained by id to avoid presenting duplicates after a cancellation.
struct VisualDuplicateCheckpoint: Codable, Sendable, Equatable {
    let generationCursor: Int
    let anchorCursor: Int
    let attemptedPairs: Int
    let groups: [DuplicateGroupCheckpoint]
}

struct DuplicateGroupCheckpoint: Codable, Sendable, Equatable {
    let id: String
    let assetIds: [String]
    let bestAssetId: String
}

/// Order-independent pair key used by the visual pre-filter's candidate set.
struct PairKey: Hashable, Sendable {
    let a: String
    let b: String

    init(_ x: String, _ y: String) {
        if x < y {
            a = x
            b = y
        } else {
            a = y
            b = x
        }
    }
}

/// DUP-01/DUP-12: cheap perceptual pre-filter for the visual duplicate scan.
/// Every asset is hashed to a 64-bit "average hash" (8x8 grayscale luminance
/// grid, one bit per cell against the grid mean). Pairs whose Hamming distance
/// exceeds `maxHammingDistance` are pruned before the expensive Vision distance
/// call. The bound is a recall/cost tradeoff, not an exact-equality gate: 12 of
/// 64 bits tolerates small crops, status-bar / UI drift, and brightness-contrast
/// edits, while only ~1 in 4 million random pairs pass at the 12-bit bound, so
/// the pairwise Vision work is still reduced by orders of magnitude. Assets
/// whose luminance grid failed (sentinel hash 0) carry NO information and are
/// never pruned. They pair with everything and the real Vision comparison
/// decides (see `candidatePairs`).
enum VisualPreFilter {
    static let maxHammingDistance = 12

    /// A compact index for querying later candidate assets without retaining
    /// every candidate pair or its adjacency list.
    struct CandidateIndex {
        private let hashes: [UInt64]
        private let buckets: [Int: [Int]]
        private let sentinelIndices: [Int]
        private let neighborhoods: [[Int]]

        init(hashes: [UInt64]) {
            self.hashes = hashes

            let chunkCount = 8
            let chunkWidth = 8
            var buckets: [Int: [Int]] = [:]
            var sentinelIndices: [Int] = []
            let neighborhoods = (0..<(1 << chunkWidth)).map {
                nearValues(to: $0, radius: 1, width: chunkWidth)
            }
            for (index, hash) in hashes.enumerated() {
                if hash == 0 {
                    sentinelIndices.append(index)
                }
                for chunk in 0..<chunkCount {
                    let value = Int((hash >> UInt64(chunkWidth * chunk)) & 0xFF)
                    let baseKey = chunk * (1 << chunkWidth)
                    buckets[baseKey + value, default: []].append(index)
                }
            }

            self.buckets = buckets
            self.sentinelIndices = sentinelIndices
            self.neighborhoods = neighborhoods
        }

        /// Returns later asset indexes that survive the perceptual pre-filter.
        /// The result is sorted to preserve the visual group's existing order.
        func laterNeighbors(of index: Int) -> [Int] {
            guard hashes.indices.contains(index) else { return [] }

            let hash = hashes[index]
            if hash == 0 {
                return index + 1 < hashes.count ? Array((index + 1)..<hashes.count) : []
            }
            var neighbors = Set<Int>()
            let chunkCount = 8
            let chunkWidth = 8

            for chunk in 0..<chunkCount {
                let value = Int((hash >> UInt64(chunkWidth * chunk)) & 0xFF)
                let baseKey = chunk * (1 << chunkWidth)
                let near = neighborhoods[value]
                for candidate in near {
                    for other in buckets[baseKey + candidate] ?? [] where other > index {
                        if shouldCompare(hash, hashes[other]) {
                            neighbors.insert(other)
                        }
                    }
                }
            }

            // A sentinel hash carries no information, so it pairs with every
            // later asset regardless of the other asset's hash.
            for sentinel in sentinelIndices where sentinel > index {
                neighbors.insert(sentinel)
            }

            return neighbors.sorted()
        }
    }

    /// Pairs within the Hamming bound still go through the real Vision
    /// comparison; only pairs beyond the bound are pruned. The sentinel (0)
    /// carries no hash information, so it is never pruned — matching
    /// `candidatePairs`'s rule (see the enum doc).
    static func shouldCompare(_ lhs: UInt64, _ rhs: UInt64) -> Bool {
        if lhs == 0 || rhs == 0 { return true }
        return hammingDistance(lhs, rhs) <= maxHammingDistance
    }

    static func hammingDistance(_ lhs: UInt64, _ rhs: UInt64) -> Int {
        (lhs ^ rhs).nonzeroBitCount
    }

    /// Downsample to an 8x8 device-gray grid; the returned 64 values are the
    /// per-cell mean luminance (0...255).
    static func luminanceGrid(from image: CGImage) -> [UInt8]? {
        let width = 8
        let height = 8
        guard let context = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width,
            space: CGColorSpaceCreateDeviceGray(),
            bitmapInfo: CGImageAlphaInfo.none.rawValue
        ) else { return nil }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let data = context.data else { return nil }
        let bytes = data.bindMemory(to: UInt8.self, capacity: width * height)
        return Array(UnsafeBufferPointer(start: bytes, count: width * height))
    }

    /// One bit per cell: 1 when the cell luminance is at/above the grid mean.
    /// A uniform grid hashes to all-ones, so 0 is never produced naturally and
    /// serves as the "no hash available" sentinel in the scan.
    static func hash64(from grid: [UInt8]) -> UInt64 {
        guard !grid.isEmpty else { return 0 }
        let mean = UInt64(grid.reduce(0) { $0 + UInt64($1) }) / UInt64(grid.count)
        var hash: UInt64 = 0
        for (index, cell) in grid.prefix(64).enumerated() {
            if UInt64(cell) >= mean {
                hash |= 1 << UInt64(index)
            }
        }
        return hash
    }

    /// All candidate pairs whose Hamming distance is within the bound, without
    /// comparing every pair: each hash is split into eight 8-bit chunks. If two
    /// hashes differ in at most `maxHammingDistance` (12) bits total, at least
    /// one chunk differs in at most 1 bit, so bucketing each chunk's 1-bit
    /// neighborhood surfaces every in-bound pair; the Hamming re-check below
    /// keeps the returned set exact. Assets with the 0 sentinel hash
    /// (luminance grid failed) are paired with every other asset: no
    /// information means no pruning.
    static func candidatePairs(_ hashes: [String: UInt64]) -> Set<PairKey> {
        guard hashes.count > 1 else { return [] }
        let ids = hashes.keys.sorted()
        let index = CandidateIndex(hashes: ids.map { hashes[$0] ?? 0 })
        var pairs = Set<PairKey>()
        for (offset, id) in ids.enumerated() {
            for neighbor in index.laterNeighbors(of: offset) {
                pairs.insert(PairKey(id, ids[neighbor]))
            }
        }
        return pairs
    }

    /// Every `width`-bit value within Hamming distance `radius` (inclusive).
    static func nearValues(to value: Int, radius: Int, width: Int = 16) -> [Int] {
        var result: [Int] = [value]
        if radius >= 1 {
            for bit in 0..<width {
                result.append(value ^ (1 << bit))
            }
        }
        if radius >= 2 {
            for first in 0..<width {
                for second in (first + 1)..<width {
                    result.append(value ^ (1 << first) ^ (1 << second))
                }
            }
        }
        if radius >= 3 {
            for first in 0..<width {
                for second in (first + 1)..<width {
                    for third in (second + 1)..<width {
                        result.append(value ^ (1 << first) ^ (1 << second) ^ (1 << third))
                    }
                }
            }
        }
        return result
    }
}

/// Lets a scan report progress only when it moves by a whole percent. The view
/// model starts one main-actor task per report, so a per-asset report on a
/// large library queued tens of thousands of them.
struct ProgressStep {
    private var last = -1

    /// True when `value` is in a new whole percent.
    mutating func advances(to value: Float) -> Bool {
        let step = Int(value * 100)
        guard step != last else { return false }
        last = step
        return true
    }
}

actor DuplicateDetectionService {
    private let photoService: PhotoLibraryService
    private let visionService: VisionAnalysisService

    init(photoService: PhotoLibraryService, visionService: VisionAnalysisService) {
        self.photoService = photoService
        self.visionService = visionService
    }

    // MARK: - Exact Duplicate Detection

    /// DUP-03: splits assets into locally-available candidates for exact
    /// hashing and iCloud-only assets that would have to be downloaded. Pure so
    /// the counting logic is unit-testable without PhotoKit.
    static func splitByLocalAvailability(
        _ assets: [AssetSummary]
    ) -> (candidates: [AssetSummary], skipped: Int) {
        var candidates: [AssetSummary] = []
        var skipped = 0
        for asset in assets {
            if asset.isLocallyAvailable {
                candidates.append(asset)
            } else {
                skipped += 1
            }
        }
        return (candidates, skipped)
    }

    /// The assets that could be byte-identical to another asset, in groups;
    /// only these are hashed. Identical bytes mean the same pixel size, media
    /// type and primary resource size. Most photos on a large library share a
    /// pixel size, so without the size key the scan read almost every original.
    /// A dimension bucket that holds any asset of unknown size (0) stays whole,
    /// as before: that asset could match any other in it.
    static func exactHashCandidates(_ assets: [AssetSummary]) -> [[AssetSummary]] {
        let byDimension = Dictionary(grouping: assets) { "\($0.pixelWidth)x\($0.pixelHeight)_\($0.mediaType)" }
        var groups: [[AssetSummary]] = []
        for bucket in byDimension.values where bucket.count > 1 {
            if bucket.contains(where: { $0.primaryResourceSize <= 0 }) {
                groups.append(bucket)
            } else {
                groups += Dictionary(grouping: bucket, by: \.primaryResourceSize).values.filter { $0.count > 1 }
            }
        }
        return groups
    }

    func findExactDuplicates(
        assets: [AssetSummary],
        progress: @Sendable (Float) -> Void
    ) async -> ExactDuplicateResult {
        await findExactDuplicates(assets: assets, resume: nil, progress: progress) { _, _ in }
    }

    /// Resumable exact scan. The callback receives a commit point after each
    /// hashed asset. A caller can persist the callback's state before a task is
    /// cancelled, then pass it back on the next run.
    func findExactDuplicates(
        assets: [AssetSummary],
        resume: ExactDuplicateCheckpoint?,
        progress: @Sendable (Float) -> Void,
        checkpoint: @Sendable (ExactDuplicateCheckpoint, Float) -> Void
    ) async -> ExactDuplicateResult {
        // Assets that aren't on this device are skipped — hashing them would
        // download the full resource from iCloud (DUP-03) — and counted so the
        // UI can surface "N iCloud-only photos skipped".
        let (localAssets, skippedCount) = Self.splitByLocalAvailability(assets)
        var skipped = skippedCount
        // Dictionary-backed candidate buckets have no stable order. Sort the
        // buckets and their members so a cursor always means the same work
        // after a relaunch.
        let potentialGroups = Self.exactHashCandidates(localAssets)
            .map { $0.sorted { $0.id < $1.id } }
            .sorted { ($0.first?.id ?? "") < ($1.first?.id ?? "") }
        progress(0.1)
        // One batched PhotoKit resolve, for the assets that are hashed only.
        // The hash loop below would otherwise do one identifier lookup per asset.
        let phById = photoService.phAssetsById(potentialGroups.flatMap { $0.map(\.id) })
        let totalAssets = potentialGroups.reduce(0) { $0 + $1.count }
        AppLog.photo.info("Exact duplicate scan hashes \(totalAssets, privacy: .public) of \(localAssets.count, privacy: .public) local assets")
        let flattened = potentialGroups.flatMap { $0 }
        let assetById = Dictionary(flattened.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var processed = min(max(resume?.cursor ?? 0, 0), flattened.count)
        var step = ProgressStep()

        var hashGroups: [String: [AssetSummary]] = [:]
        if let resume {
            for (hash, ids) in resume.hashGroups {
                let restored = ids.compactMap { assetById[$0] }
                if !restored.isEmpty { hashGroups[hash] = restored }
            }
            skipped = resume.skippedCount
        }

        if processed > 0 {
            let value = 0.1 + Float(processed) / Float(max(totalAssets, 1)) * 0.9
            progress(value)
        }

        for index in processed..<flattened.count {
            let asset = flattened[index]
            if Task.isCancelled {
                let state = Self.exactCheckpoint(cursor: processed, hashGroups: hashGroups, skippedCount: skipped)
                checkpoint(state, 0.1 + Float(processed) / Float(max(totalAssets, 1)) * 0.9)
                return Self.exactResult(from: hashGroups, skippedCount: skipped)
            }
            if processed % 20 == 0 {
                await Task.yield()
            }
            // Stream the hash so large videos aren't loaded fully into memory.
            // `phById` was resolved once up front — no per-asset fetch.
            // (Missing = deleted externally mid-scan; skip like a nil hash.)
            if let phAsset = phById[asset.id] {
                if let hashString = await photoService.sha256ForPrimaryResource(of: phAsset) {
                    hashGroups[hashString, default: []].append(asset)
                } else if !Task.isCancelled, await !photoService.isOnDevice(phAsset) {
                    // The hash runs with the network off. When the original
                    // left the device after the cached "on device" read,
                    // count it with the other iCloud-only assets instead of
                    // dropping it silently. Other failures are not counted.
                    skipped += 1
                }
            }
            processed = index + 1
            let value = 0.1 + Float(processed) / Float(max(totalAssets, 1)) * 0.9
            if processed % 10 == 0 || processed == flattened.count {
                let state = Self.exactCheckpoint(cursor: processed, hashGroups: hashGroups, skippedCount: skipped)
                checkpoint(state, value)
            }
            if step.advances(to: value) { progress(value) }
        }

        return Self.exactResult(from: hashGroups, skippedCount: skipped)
    }

    private static func exactCheckpoint(
        cursor: Int,
        hashGroups: [String: [AssetSummary]],
        skippedCount: Int
    ) -> ExactDuplicateCheckpoint {
        ExactDuplicateCheckpoint(
            cursor: cursor,
            hashGroups: hashGroups.mapValues { $0.map(\.id) },
            skippedCount: skippedCount
        )
    }

    private static func exactResult(
        from hashGroups: [String: [AssetSummary]],
        skippedCount: Int
    ) -> ExactDuplicateResult {
        let groups = hashGroups
            .filter { $0.value.count > 1 }
            .map { (hash, assets) in
                let best = BestAssetSelector.bestByMetadata(from: assets) ?? assets[0]
                return DuplicateGroup(id: hash, assets: assets, bestAssetId: best.id, type: .exact)
            }
            .sorted { $0.assets.count > $1.assets.count }
        return ExactDuplicateResult(groups: groups, skippedCount: skippedCount)
    }

    // MARK: - Visual Duplicate Detection

    func findVisualDuplicates(
        assets: [AssetSummary],
        threshold: Float = 0.5,
        progress: @Sendable (Float) -> Void
    ) async -> [DuplicateGroup] {
        await findVisualDuplicates(assets: assets, threshold: threshold, resume: nil, progress: progress) { _, _ in }
    }

    /// Resumable visual scan. Feature prints are process-local, so a resumed
    /// run rebuilds them, then continues the comparison phase at the saved
    /// anchor with the groups already committed by the previous run.
    func findVisualDuplicates(
        assets: [AssetSummary],
        threshold: Float = 0.5,
        resume: VisualDuplicateCheckpoint?,
        progress: @Sendable (Float) -> Void,
        checkpoint: @Sendable (VisualDuplicateCheckpoint, Float) -> Void
    ) async -> [DuplicateGroup] {
        let photoAssets = assets.filter { $0.mediaType == .photo }
        let total = photoAssets.count
        // C3: with the perceptual pre-filter in place the comparison phase is
        // nearly free, so the old `total/(total+pairs)` weighting (which
        // assumed raw O(n²) comparison dominated) pinned the bar near 0% for
        // the whole expensive feature-print decode and then snapped to 100%.
        // Feature-print generation IS the work now — it gets 90% of the bar.
        let generationWeight: Float = 0.9
        let comparisonWeight = 1 - generationWeight

        // Phase 1 (0 → generationWeight): the cheap perceptual pre-filter hash
        // from a 300px CGImage. Feature prints are generated on demand in phase
        // 2 so a large library does not retain one Vision object per photo.
        // One batched PhotoKit resolve for the whole scan — no per-asset fetch.
        // (Missing = deleted externally mid-scan; skip like a nil image.)
        let phById = photoService.phAssetsById(photoAssets.map(\.id))
        var candidates: [(asset: AssetSummary, hash: UInt64)] = []
        var step = ProgressStep()
        let checkpointInterval = max(total / 100, 100)
        for (index, asset) in photoAssets.enumerated() {
            if Task.isCancelled {
                checkpoint(
                    VisualDuplicateCheckpoint(
                        generationCursor: index,
                        anchorCursor: 0,
                        attemptedPairs: 0,
                        groups: []
                    ),
                    generationWeight * Float(index) / Float(max(total, 1))
                )
                return []
            }
            if index % 20 == 0 {
                await Task.yield()
            }
            var hash: UInt64 = 0
            if let phAsset = phById[asset.id], let image = await loadCGImage(for: phAsset) {
                if let grid = VisualPreFilter.luminanceGrid(from: image) {
                    hash = VisualPreFilter.hash64(from: grid)
                }
                candidates.append((asset, hash))
            }
            let value = generationWeight * Float(index + 1) / Float(max(total, 1))
            if (index + 1) % checkpointInterval == 0 || index + 1 == total {
                checkpoint(
                    VisualDuplicateCheckpoint(
                        generationCursor: index + 1,
                        anchorCursor: 0,
                        attemptedPairs: 0,
                        groups: []
                    ),
                    value
                )
            }
            if step.advances(to: value) { progress(value) }
        }

        // DUP-01: the index stores buckets, not every candidate pair. This
        // keeps the pre-filter memory proportional to the number of photos.
        let candidateIndex = VisualPreFilter.CandidateIndex(hashes: candidates.map(\.hash))

        var visited = Set<String>()
        var groups: [DuplicateGroup] = []
        var attemptedPairs = resume?.attemptedPairs ?? 0

        // Restore completed groups by id. A deleted or changed photo simply
        // drops out of the checkpoint and will be reconsidered by the next
        // anchor, which keeps the resumed scan safe after library changes.
        if let resume {
            let assetsById = Dictionary(candidates.map { ($0.asset.id, $0.asset) }, uniquingKeysWith: { first, _ in first })
            for saved in resume.groups {
                let restoredAssets = saved.assetIds.compactMap { assetsById[$0] }
                guard restoredAssets.count > 1 else { continue }
                let keeper = restoredAssets.contains { $0.id == saved.bestAssetId }
                    ? saved.bestAssetId
                    : (BestAssetSelector.bestByMetadata(from: restoredAssets) ?? restoredAssets[0]).id
                groups.append(DuplicateGroup(id: saved.id, assets: restoredAssets, bestAssetId: keeper, type: .visual))
                visited.formUnion(restoredAssets.map(\.id))
            }
        }

        let startAnchor = min(max(resume?.anchorCursor ?? 0, 0), candidates.count)

        for i in startAnchor..<candidates.count {
            // Preserve groups already found rather than discarding completed work on cancel.
            if Task.isCancelled {
                checkpoint(Self.visualCheckpoint(anchorCursor: i, attemptedPairs: attemptedPairs, groups: groups),
                           generationWeight + comparisonWeight * Float(i) / Float(max(candidates.count, 1)))
                return groups.sorted { $0.assets.count > $1.assets.count }
            }

            if !visited.contains(candidates[i].asset.id) {
                let neighbors = candidateIndex.laterNeighbors(of: i)
                var group: [AssetSummary] = [candidates[i].asset]
                visited.insert(candidates[i].asset.id)

                if !neighbors.isEmpty,
                   let anchorPrint = await loadFeaturePrint(for: candidates[i].asset, phById: phById) {
                    for j in neighbors {
                        if Task.isCancelled {
                            checkpoint(Self.visualCheckpoint(anchorCursor: i, attemptedPairs: attemptedPairs, groups: groups),
                                       generationWeight + comparisonWeight * Float(i) / Float(max(candidates.count, 1)))
                            return groups.sorted { $0.assets.count > $1.assets.count }
                        }
                        guard !visited.contains(candidates[j].asset.id) else { continue }

                        attemptedPairs += 1
                        guard let candidatePrint = await loadFeaturePrint(for: candidates[j].asset, phById: phById) else {
                            continue
                        }

                        let distance = await visionService.computeDistance(
                            between: anchorPrint,
                            and: candidatePrint
                        )

                        if distance < threshold {
                            group.append(candidates[j].asset)
                            visited.insert(candidates[j].asset.id)
                        }
                    }
                }

                if group.count > 1 {
                    let best = selectBestAsset(from: group)
                    groups.append(DuplicateGroup(
                        id: UUID().uuidString,
                        assets: group,
                        bestAssetId: best.id,
                        type: .visual
                    ))
                }
            }

            let value = generationWeight + comparisonWeight * Float(i + 1) / Float(max(candidates.count, 1))
            if (i + 1) % checkpointInterval == 0 || i + 1 == candidates.count {
                checkpoint(Self.visualCheckpoint(anchorCursor: i + 1, attemptedPairs: attemptedPairs, groups: groups), value)
            }
            if step.advances(to: value) { progress(value) }
        }

        checkpoint(Self.visualCheckpoint(anchorCursor: candidates.count, attemptedPairs: attemptedPairs, groups: groups), 1)
        progress(1)
        return groups.sorted { $0.assets.count > $1.assets.count }
    }

    private static func visualCheckpoint(
        anchorCursor: Int,
        attemptedPairs: Int,
        groups: [DuplicateGroup]
    ) -> VisualDuplicateCheckpoint {
        VisualDuplicateCheckpoint(
            generationCursor: 0,
            anchorCursor: anchorCursor,
            attemptedPairs: attemptedPairs,
            groups: groups.map {
                DuplicateGroupCheckpoint(id: $0.id, assetIds: $0.assets.map(\.id), bestAssetId: $0.bestAssetId)
            }
        )
    }

    // MARK: - Helpers

    private func selectBestAsset(from assets: [AssetSummary]) -> AssetSummary {
        // Highest resolution, then favorited, then most recent, then stable id.
        BestAssetSelector.bestByMetadata(from: assets) ?? assets[0]
    }

    private func loadCGImage(for asset: PHAsset) async -> CGImage? {
        guard let uiImage = await photoService.loadThumbnail(for: asset, size: CGSize(width: 300, height: 300)) else {
            return nil
        }
        return uiImage.cgImage
    }

    private func loadFeaturePrint(
        for asset: AssetSummary,
        phById: [String: PHAsset]
    ) async -> FeaturePrint? {
        guard let phAsset = phById[asset.id], let image = await loadCGImage(for: phAsset) else {
            return nil
        }
        return await visionService.generateFeaturePrint(image: image)
    }
}
