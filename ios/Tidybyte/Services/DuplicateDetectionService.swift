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
/// grid, one bit per cell against the grid mean) alongside its feature print.
/// Pairs whose Hamming distance exceeds `maxHammingDistance` are pruned before
/// the expensive Vision distance call. The bound is a recall/cost tradeoff,
/// not an exact-equality gate: 12 of 64 bits tolerates small crops, status-bar
/// / UI drift, and brightness-contrast edits, while only ~1 in 4 million
/// random pairs pass (at the 12-bit bound), so the pairwise Vision work is
/// still reduced by orders of magnitude. Assets whose luminance grid failed
/// (sentinel hash 0) carry NO information and are never pruned — they pair
/// with everything and the real Vision comparison decides (see
/// `candidatePairs`).
enum VisualPreFilter {
    static let maxHammingDistance = 12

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
        // Eight 8-bit chunks with a 1-bit radius are complete for the 12-bit
        // bound (a pair within the bound has some chunk differing in <= 1 bit)
        // at a fraction of the cost of wider chunks: 72 bucket lookups per
        // asset instead of ~2,800.
        let chunkCount = 8
        let chunkWidth = 8
        let chunkRadius = 1
        var buckets: [Int: [String]] = [:]
        var pairs = Set<PairKey>()
        // The radius-1 neighborhood is 9 values per 8-bit chunk value (at most
        // 256 distinct per chunk), so the memoization stays tiny and the
        // enumeration runs once per distinct value, not once per asset.
        var nearCache: [Int: [Int]] = [:]

        for (id, hash) in hashes {
            for chunk in 0..<chunkCount {
                let value = Int((hash >> UInt64(chunkWidth * chunk)) & 0xFF)
                let baseKey = chunk * (1 << chunkWidth)
                let near = nearCache[value] ?? {
                    let values = nearValues(to: value, radius: chunkRadius, width: chunkWidth)
                    nearCache[value] = values
                    return values
                }()
                for candidate in near {
                    let key = baseKey + candidate
                    if let earlier = buckets[key] {
                        for other in earlier where other != id {
                            guard let otherHash = hashes[other] else { continue }
                            // The shared rule, not a second copy of it: the
                            // sentinel branch inside `shouldCompare` cannot
                            // widen the result here, because `PairKey` is a set
                            // and the sentinel pass below already pairs every
                            // hash-0 asset with everything.
                            if shouldCompare(hash, otherHash) {
                                pairs.insert(PairKey(id, other))
                            }
                        }
                    }
                }
                buckets[baseKey + value, default: []].append(id)
            }
        }

        // Sentinel: an asset with hash 0 has NO hash — it must never be pruned,
        // so pair it with every other asset and let the Vision comparison
        // decide. (Grid failures are rare; the cost is a handful of extra
        // pairwise comparisons, and the alternative — silently dropping
        // potentially-duplicate assets — is worse.)
        let sentinelIds = hashes.compactMap { $0.value == 0 ? $0.key : nil }
        for sentinel in sentinelIds {
            for (id, _) in hashes where id != sentinel {
                pairs.insert(PairKey(sentinel, id))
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

        // Phase 1 (0 → generationWeight): feature prints plus the cheap
        // perceptual pre-filter hash, both from the same 300px CGImage.
        // One batched PhotoKit resolve for the whole scan — no per-asset fetch.
        // (Missing = deleted externally mid-scan; skip like a nil image.)
        let phById = photoService.phAssetsById(photoAssets.map(\.id))
        var featurePrints: [(asset: AssetSummary, print: FeaturePrint, hash: UInt64)] = []
        var step = ProgressStep()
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
                if let fp = await visionService.generateFeaturePrint(image: image) {
                    featurePrints.append((asset, fp, hash))
                }
            }
            let value = generationWeight * Float(index + 1) / Float(max(total, 1))
            if (index + 1) % 10 == 0 || index + 1 == total {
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

        // DUP-01: pre-filter the comparison set — only pairs whose perceptual
        // hash is within the loose Hamming bound can be duplicates, so the
        // expensive Vision distance call is skipped for every other pair.
        // The map is built defensively: PhotoKit identifiers are unique, but a
        // trap on a duplicate key would kill the whole scan — keep the FIRST
        // hash for a repeated id instead of crashing.
        let hashesByAsset = featurePrints.reduce(into: [String: UInt64]()) { result, entry in
            if result[entry.asset.id] == nil {
                result[entry.asset.id] = entry.hash
            }
        }
        let candidateSet = VisualPreFilter.candidatePairs(hashesByAsset)
        // Progress denominator for phase 2: the actual candidate pairs, not
        // the raw pair count (C3).
        let comparisonTotal = max(candidateSet.count, 1)

        // Phase 2 (generationWeight → 1): greedy grouping, unchanged semantics
        // (same anchor order, same threshold, same visited handling) — but the
        // inner loop walks the candidate adjacency list instead of the full i/j
        // triangle. The old loop ran O(n²) `candidateSet` membership probes
        // (one PairKey hash per pair) even when the pre-filter had pruned
        // nearly everything; now an anchor with no candidates costs nothing.
        //
        // Equivalence notes: the old inner loop only compared j > i, and every
        // pair (k, i) with k < i was already decided when k was the anchor —
        // so only later-neighbors are compared here. Neighbor indices are
        // sorted to preserve the old comparison order (group member order is
        // user-visible); `candidateSet` iteration order is deliberately not
        // used. The index map keeps the FIRST index per id, mirroring the
        // defensive `hashesByAsset` build above.
        let indexById = featurePrints.enumerated().reduce(into: [String: Int]()) { result, entry in
            if result[entry.element.asset.id] == nil {
                result[entry.element.asset.id] = entry.offset
            }
        }
        var laterNeighbors = Array(repeating: [Int](), count: featurePrints.count)
        for (pairIndex, pair) in candidateSet.enumerated() {
            if Task.isCancelled {
                checkpoint(
                    VisualDuplicateCheckpoint(generationCursor: photoAssets.count, anchorCursor: 0, attemptedPairs: 0, groups: []),
                    generationWeight
                )
                return []
            }
            if pairIndex % 20 == 0 { await Task.yield() }
            guard let a = indexById[pair.a], let b = indexById[pair.b], a != b else { continue }
            laterNeighbors[min(a, b)].append(max(a, b))
        }
        for i in laterNeighbors.indices {
            if Task.isCancelled {
                checkpoint(
                    VisualDuplicateCheckpoint(generationCursor: photoAssets.count, anchorCursor: 0, attemptedPairs: 0, groups: []),
                    generationWeight
                )
                return []
            }
            if i % 20 == 0 { await Task.yield() }
            laterNeighbors[i].sort()
        }

        var visited = Set<String>()
        var groups: [DuplicateGroup] = []
        var attemptedPairs = resume?.attemptedPairs ?? 0

        // Restore completed groups by id. A deleted or changed photo simply
        // drops out of the checkpoint and will be reconsidered by the next
        // anchor, which keeps the resumed scan safe after library changes.
        if let resume {
            let assetsById = Dictionary(featurePrints.map { ($0.asset.id, $0.asset) }, uniquingKeysWith: { first, _ in first })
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

        let startAnchor = min(max(resume?.anchorCursor ?? 0, 0), featurePrints.count)

        for i in startAnchor..<featurePrints.count {
            // Preserve groups already found rather than discarding completed work on cancel.
            if Task.isCancelled {
                checkpoint(Self.visualCheckpoint(anchorCursor: i, attemptedPairs: attemptedPairs, groups: groups),
                           min(generationWeight + comparisonWeight * Float(attemptedPairs) / Float(comparisonTotal), 1.0))
                return groups.sorted { $0.assets.count > $1.assets.count }
            }
            guard !visited.contains(featurePrints[i].asset.id) else { continue }

            var group: [AssetSummary] = [featurePrints[i].asset]
            visited.insert(featurePrints[i].asset.id)

            for j in laterNeighbors[i] {
                if Task.isCancelled {
                    checkpoint(Self.visualCheckpoint(anchorCursor: i, attemptedPairs: attemptedPairs, groups: groups),
                               min(generationWeight + comparisonWeight * Float(attemptedPairs) / Float(comparisonTotal), 1.0))
                    return groups.sorted { $0.assets.count > $1.assets.count }
                }
                guard !visited.contains(featurePrints[j].asset.id) else { continue }

                // Count only real Vision comparisons: `comparisonTotal` is the
                // post-prune candidate count, so counting pre-filter pairs made
                // progress overshoot 1.0 by a wide factor.
                attemptedPairs += 1

                let distance = await visionService.computeDistance(
                    between: featurePrints[i].print,
                    and: featurePrints[j].print
                )

                if distance < threshold {
                    group.append(featurePrints[j].asset)
                    visited.insert(featurePrints[j].asset.id)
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

            let value = min(generationWeight + comparisonWeight * Float(attemptedPairs) / Float(comparisonTotal), 1.0)
            if (i + 1) % 10 == 0 || i + 1 == featurePrints.count {
                checkpoint(Self.visualCheckpoint(anchorCursor: i + 1, attemptedPairs: attemptedPairs, groups: groups), value)
            }
            if step.advances(to: value) { progress(value) }
        }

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
}
