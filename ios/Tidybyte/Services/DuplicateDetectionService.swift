import CryptoKit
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

extension DuplicateGroup {
    /// The keeper of a group made of `assets`. The one place that decides it,
    /// for a group that shrank (`pruneGone`), one restored from a saved scan, and
    /// one restored from a checkpoint: the preferred photo while it is still in
    /// the group (it was the best of a larger group, so it is still the best of
    /// the rest, and it may be the user's own choice), otherwise the best of the
    /// photos by `BestAssetSelector`, the rule a fresh scan applies. It is
    /// deterministic: it ends on the photo id. Nil only for an empty `assets`.
    static func keeperId(preferring preferred: String?, in assets: [AssetSummary]) -> String? {
        if let preferred, assets.contains(where: { $0.id == preferred }) { return preferred }
        return BestAssetSelector.bestByMetadata(from: assets)?.id
    }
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
    /// Every hash the scan holds when it returns, for the caller to keep: a
    /// scan that is resumed, or followed by a visual pass that is, starts from
    /// all of them and not only from the photos that formed a group. Nil only
    /// where the caller built the result itself.
    var checkpoint: ExactDuplicateCheckpoint? = nil
}

/// State that can be committed while the exact scan is in flight. Asset
/// summaries are deliberately not persisted here. The next run resolves the
/// current summaries from PhotoKit and keeps only ids that still exist.
///
/// A hash is reused by a later run only for a photo that still has the
/// modification date it was hashed with (`reusableHashes`), so a library that
/// changed between the runs, by adding, removing, editing or reordering
/// photos, costs only the photos that changed. `cursor` is progress for the
/// screen: how many of the photos the pass hashes were settled.
struct ExactDuplicateCheckpoint: Codable, Sendable, Equatable {
    let cursor: Int
    /// Every photo the scan hashed, by hash. Photos alone in their hash stay:
    /// a photo added later can match one of them.
    let hashGroups: [String: [String]]
    let skippedCount: Int
    /// The modification date (`timeIntervalSinceReferenceDate`) each hashed
    /// photo had when it was hashed, by id. A photo without a date has no key.
    /// Nil in a checkpoint written before this field existed; such a checkpoint
    /// cannot say whether a photo was edited since, so none of it is reused.
    var modified: [String: Double]? = nil

    /// The hash of each photo in `assets` that this checkpoint hashed and that
    /// has not been modified since. Empty for a checkpoint without dates.
    func reusableHashes(for assets: [AssetSummary]) -> [String: String] {
        guard let modified else { return [:] }
        var hashById: [String: String] = [:]
        for (hash, ids) in hashGroups {
            for id in ids { hashById[id] = hash }
        }
        var reusable: [String: String] = [:]
        for asset in assets {
            guard let hash = hashById[asset.id] else { continue }
            let hashedAt = modified[asset.id].map { Date(timeIntervalSinceReferenceDate: $0) }
            if SavedScanStore.sameModification(hashedAt, asset.modificationDate) {
                reusable[asset.id] = hash
            }
        }
        return reusable
    }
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
    var candidateSignature: Data? = nil

    /// The anchor indexes successful thumbnail loads, which can differ between
    /// passes over the same library. Include order, edits, hashes and threshold.
    static func comparison(
        for candidates: [(asset: AssetSummary, hash: UInt64)], threshold: Float, resuming checkpoint: Self?
    ) -> (signature: Data, checkpoint: Self?, anchors: Range<Int>) {
        var digest = SHA256()
        func append(_ number: UInt64) {
            withUnsafeBytes(of: number.bigEndian) { digest.update(bufferPointer: $0) }
        }
        append(UInt64(threshold.bitPattern))
        for (asset, hash) in candidates {
            let id = Data(asset.id.utf8)
            append(UInt64(id.count))
            digest.update(data: id)
            append(hash)
            append(asset.modificationDate?.timeIntervalSinceReferenceDate.bitPattern ?? .max)
        }
        let signature = Data(digest.finalize())
        let compatible = checkpoint?.candidateSignature == signature ? checkpoint : nil
        let start = min(max(compatible?.anchorCursor ?? 0, 0), candidates.count)
        return (signature, compatible, start..<candidates.count)
    }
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
        private let buckets: [[Int]]
        private let sentinels: [Int]

        // Use seven disjoint nine-bit chunks. A missed pair would differ in
        // at least two bits in each of the first six chunks and at least
        // one bit in the last, which exceeds the 12-bit bound.
        private static let chunkCount = 7
        private static let width = 9
        private static let values = 1 << width
        private static let nearby = [0] + (0..<width).map { 1 << $0 }

        private static func key(_ hash: UInt64, chunk: Int) -> Int {
            let value = Int((hash >> (width * chunk)) & UInt64(values - 1))
            return chunk * values + value
        }

        init(hashes: [UInt64]) {
            self.hashes = hashes
            var buckets = Array(repeating: [Int](), count: Self.chunkCount * Self.values)
            var sentinels: [Int] = []
            for (index, hash) in hashes.enumerated() {
                if hash == 0 {
                    sentinels.append(index)
                } else {
                    for chunk in 0..<Self.chunkCount {
                        buckets[Self.key(hash, chunk: chunk)].append(index)
                    }
                }
            }
            self.buckets = buckets
            self.sentinels = sentinels
        }

        /// Later matches in scan order, including photos whose hash is unavailable.
        func laterNeighbors(of index: Int) -> [Int] {
            guard hashes.indices.contains(index) else { return [] }
            let hash = hashes[index]
            let later = (index + 1)..<hashes.count
            if hash == 0 { return Array(later) }
            var neighbors = Set(sentinels.filter { $0 > index })
            for chunk in 0..<Self.chunkCount {
                let key = Self.key(hash, chunk: chunk)
                // Screenshots often have uniform regions. When a single bucket
                // is dense, checking the remaining hashes directly costs less
                // than collecting and sorting the same candidates repeatedly.
                if buckets[key].count > later.count / 8 {
                    return later.filter { shouldCompare(hash, hashes[$0]) }
                }
                let masks = chunk == Self.chunkCount - 1 ? [0] : Self.nearby
                for mask in masks {
                    for other in buckets[key ^ mask] where other > index && shouldCompare(hash, hashes[other]) {
                        neighbors.insert(other)
                    }
                }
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
        let cells = grid.prefix(64)
        guard !cells.isEmpty else { return 0 }
        let mean = cells.reduce(UInt64(0)) { $0 + UInt64($1) } / UInt64(cells.count)
        var hash: UInt64 = 0
        for (index, cell) in cells.enumerated() {
            if UInt64(cell) >= mean {
                hash |= 1 << UInt64(index)
            }
        }
        return hash
    }

    /// Streams each unordered id pair once, retaining at most one row of neighbors.
    static func candidatePairs(_ hashes: [String: UInt64]) -> some Sequence<PairKey> {
        let ids = hashes.keys.sorted()
        let index = CandidateIndex(hashes: ids.map { hashes[$0] ?? 0 })
        return ids.enumerated().lazy.flatMap { offset, id in
            index.laterNeighbors(of: offset).lazy.map { PairKey(id, ids[$0]) }
        }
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
    /// Where perceptual hashes are kept between scans. Nil keeps none.
    private let hashStoreURL: URL?
    /// Feature prints held while comparing: enough for the photos around the
    /// current anchor, bounded however large the library is.
    private static let featurePrintCacheCapacity = 192

    /// Called before each photo is read or analyzed, so the screen's Pause
    /// button and the device's heat and battery can hold the scan back.
    private var pace: @Sendable () async -> Void = {}

    func setPacing(_ pace: @escaping @Sendable () async -> Void) {
        self.pace = pace
    }

    init(photoService: PhotoLibraryService, visionService: VisionAnalysisService, hashStoreURL: URL? = nil) {
        self.photoService = photoService
        self.visionService = visionService
        self.hashStoreURL = hashStoreURL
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

    /// How many assets an exact scan of `assets` hashes: the length of the list
    /// its checkpoint cursor indexes (`scanExact`'s `flattened`). Counts the same
    /// candidates as `scanExact`, so a checkpoint's cursor and this total agree.
    static func exactScanCount(of assets: [AssetSummary]) -> Int {
        exactHashCandidates(splitByLocalAvailability(assets).candidates).reduce(0) { $0 + $1.count }
    }

    func findExactDuplicates(
        assets: [AssetSummary],
        progress: @Sendable (Float) -> Void
    ) async -> ExactDuplicateResult {
        await findExactDuplicates(assets: assets, resume: nil, progress: progress, checkpoint: { _, _ in })
    }

    /// Resumable exact scan. The callback receives a commit point after each
    /// hashed asset. A caller can persist the callback's state before a task is
    /// cancelled, then pass it back on the next run.
    ///
    /// `groupsFound` receives every group found so far, at most once a second
    /// (see `scanExact`). The groups are for display only.
    func findExactDuplicates(
        assets: [AssetSummary],
        resume: ExactDuplicateCheckpoint?,
        progress: @Sendable (Float) -> Void,
        checkpoint: @Sendable (ExactDuplicateCheckpoint, Float) -> Void,
        groupsFound: @Sendable ([DuplicateGroup]) -> Void = { _ in }
    ) async -> ExactDuplicateResult {
        await scanExact(assets: assets, resume: resume,
                        resolve: { [photoService] in photoService.phAssetsById($0) },
                        hash: { [photoService] in await photoService.sha256ForPrimaryResource(of: $0) },
                        isOnDevice: { [photoService] in await photoService.isOnDevice($0) },
                        progress: progress, checkpoint: checkpoint, groupsFound: groupsFound)
    }

    func scanExact<Resolved: Sendable>(
        assets: [AssetSummary], resume: ExactDuplicateCheckpoint?,
        resolve: @Sendable ([String]) -> [String: Resolved],
        hash: @Sendable (Resolved) async -> String?,
        isOnDevice: @Sendable (Resolved) async -> Bool,
        progress: @Sendable (Float) -> Void,
        checkpoint: @Sendable (ExactDuplicateCheckpoint, Float) -> Void,
        groupsFound: @Sendable ([DuplicateGroup]) -> Void = { _ in }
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
        let totalAssets = potentialGroups.reduce(0) { $0 + $1.count }
        AppLog.photo.info("Exact duplicate scan hashes \(totalAssets, privacy: .public) of \(localAssets.count, privacy: .public) local assets")
        let flattened = potentialGroups.flatMap { $0 }
        // What an earlier run hashed for photos that have not changed since is
        // not hashed again, whatever the library did meanwhile. Only the rest
        // is hashed. A checkpoint without modification dates reuses nothing.
        let reused = resume?.reusableHashes(for: flattened) ?? [:]
        let pending = reused.isEmpty ? flattened : flattened.filter { reused[$0.id] == nil }
        let reusedCount = flattened.count - pending.count
        // One batched PhotoKit resolve, for the assets that are hashed now. The
        // hash loop below would otherwise do one identifier lookup per asset.
        let resolvedById = resolve(pending.map(\.id))
        // Photos settled so far, reused or finished by this run. Progress and
        // the checkpoint's cursor; every hash is kept whatever the order.
        var settled = reusedCount
        var step = ProgressStep()
        var checkpointThrottle = CheckpointThrottle(minInterval: .seconds(5))
        // The groups found so far go to the caller for display at most once a
        // second, and only when one changed. Building them sorts every group.
        var groupsThrottle = CheckpointThrottle(minInterval: .seconds(1))
        var groupsChanged = false
        // A group lists its photos in scan order, however the hashes were found.
        let order = Dictionary(flattened.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { first, _ in first })

        var hashGroups: [String: [AssetSummary]] = [:]
        var hashedModified: [String: Double] = [:]
        if !reused.isEmpty {
            for asset in flattened {
                guard let hash = reused[asset.id] else { continue }
                hashGroups[hash, default: []].append(asset)
                if let modified = asset.modificationDate {
                    hashedModified[asset.id] = modified.timeIntervalSinceReferenceDate
                }
            }
            // Groups the earlier run found are shown at once.
            if hashGroups.values.contains(where: { $0.count > 1 }), groupsThrottle.shouldWrite() {
                groupsFound(Self.exactResult(from: hashGroups, skippedCount: skipped, order: order).groups)
            }
        }

        if settled > 0 {
            let value = 0.1 + Float(settled) / Float(max(totalAssets, 1)) * 0.9
            progress(value)
        }

        for index in 0..<pending.count {
            let asset = pending[index]
            if settled % 20 == 0 {
                await Task.yield()
            }
            guard !Task.isCancelled else { break }
            if let resolved = resolvedById[asset.id] {
                await pace()
                guard !Task.isCancelled else { break }
                let digest = await hash(resolved)
                guard !Task.isCancelled else { break }
                if let digest {
                    hashGroups[digest, default: []].append(asset)
                    if let modified = asset.modificationDate {
                        hashedModified[asset.id] = modified.timeIntervalSinceReferenceDate
                    }
                    if (hashGroups[digest]?.count ?? 0) > 1 { groupsChanged = true }
                } else {
                    // An offline hash can also fail for a local or missing resource.
                    let local = await isOnDevice(resolved)
                    guard !Task.isCancelled else { break }
                    if !local { skipped += 1 }
                }
            }
            settled = reusedCount + index + 1
            let value = 0.1 + Float(settled) / Float(max(totalAssets, 1)) * 0.9
            // Building and saving a checkpoint costs time in proportion to every
            // hash found so far, so a periodic one is due at most every 5 s.
            // The last one is always written.
            if settled == flattened.count || (settled % 10 == 0 && checkpointThrottle.shouldWrite()) {
                let state = Self.exactCheckpoint(
                    cursor: settled, hashGroups: hashGroups, skippedCount: skipped, modified: hashedModified
                )
                checkpoint(state, value)
            }
            if step.advances(to: value) { progress(value) }
            if groupsChanged, groupsThrottle.shouldWrite() {
                groupsChanged = false
                groupsFound(Self.exactResult(from: hashGroups, skippedCount: skipped, order: order).groups)
            }
        }

        let finalState = Self.exactCheckpoint(
            cursor: settled, hashGroups: hashGroups, skippedCount: skipped, modified: hashedModified
        )
        if settled < flattened.count {
            // A cancelled resource operation has no final outcome. Resume at that asset.
            checkpoint(finalState, 0.1 + Float(settled) / Float(max(totalAssets, 1)) * 0.9)
        }
        return Self.exactResult(from: hashGroups, skippedCount: skipped, order: order, checkpoint: finalState)
    }

    private static func exactCheckpoint(
        cursor: Int,
        hashGroups: [String: [AssetSummary]],
        skippedCount: Int,
        modified: [String: Double]
    ) -> ExactDuplicateCheckpoint {
        ExactDuplicateCheckpoint(
            cursor: cursor,
            hashGroups: hashGroups.mapValues { $0.map(\.id) },
            skippedCount: skippedCount,
            modified: modified
        )
    }

    /// The groups of two or more photos. A photo listed twice under one hash
    /// counts once, so a group never inflates the duplicate count or the bytes
    /// a delete frees. Members follow `order` (scan order); groups run largest
    /// first, then by hash, so two reports of the same groups list them alike.
    private static func exactResult(
        from hashGroups: [String: [AssetSummary]],
        skippedCount: Int,
        order: [String: Int],
        checkpoint: ExactDuplicateCheckpoint? = nil
    ) -> ExactDuplicateResult {
        let groups = hashGroups
            .filter { $0.value.count > 1 }
            .compactMap { (hash, assets) -> DuplicateGroup? in
                var seen = Set<String>()
                let members = assets
                    .sorted { (order[$0.id] ?? .max, $0.id) < (order[$1.id] ?? .max, $1.id) }
                    .filter { seen.insert($0.id).inserted }
                guard members.count > 1 else { return nil }
                let best = BestAssetSelector.bestByMetadata(from: members) ?? members[0]
                return DuplicateGroup(id: hash, assets: members, bestAssetId: best.id, type: .exact)
            }
            .sorted { $0.assets.count != $1.assets.count ? $0.assets.count > $1.assets.count : $0.id < $1.id }
        return ExactDuplicateResult(groups: groups, skippedCount: skippedCount, checkpoint: checkpoint)
    }

    // MARK: - Visual Duplicate Detection

    func findVisualDuplicates(
        assets: [AssetSummary],
        threshold: Float = 0.5,
        progress: @Sendable (Float) -> Void
    ) async -> [DuplicateGroup] {
        let result = await findVisualDuplicates(
            assets: assets, threshold: threshold, resume: nil, progress: progress, checkpoint: { _, _ in }
        )
        return result.groups
    }

    /// Resumable visual scan. Feature prints are process-local, so a resumed
    /// run rebuilds them, then continues the comparison phase at the saved
    /// anchor with the groups already committed by the previous run.
    ///
    /// `groupsFound` receives every group found so far, unsorted, at most once
    /// a second and only when a group was added. Groups are final once found.
    /// They are for display only: the caller still gets the full result.
    func findVisualDuplicates(
        assets: [AssetSummary],
        threshold: Float = 0.5,
        resume: VisualDuplicateCheckpoint?,
        progress: @Sendable (Float) -> Void,
        checkpoint: @Sendable (VisualDuplicateCheckpoint, Float) -> Void,
        groupsFound: @Sendable ([DuplicateGroup]) -> Void = { _ in }
    ) async -> (groups: [DuplicateGroup], checkpoint: VisualDuplicateCheckpoint?) {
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
        // Hashes from earlier scans: a photo that has not changed is not
        // decoded again. Saved at most every 10 s, and when the phase ends.
        var hashStore = hashStoreURL.map { PerceptualHashStore.load(from: $0) } ?? PerceptualHashStore()
        var hashSaveThrottle = CheckpointThrottle(minInterval: .seconds(10))
        let livePhotoIds = Set(photoAssets.map(\.id))
        func saveHashes(force: Bool) {
            guard let url = hashStoreURL, force || hashSaveThrottle.shouldWrite() else { return }
            hashStore = hashStore.keeping(livePhotoIds)
            hashStore.save(to: url)
        }
        // Keep a completed comparison prefix until the regenerated sequence
        // confirms whether its anchors are reusable.
        let previousComparison = resume?.candidateSignature == nil ? nil : resume
        for (index, asset) in photoAssets.enumerated() {
            if Task.isCancelled {
                saveHashes(force: true)
                checkpoint(
                    previousComparison ?? VisualDuplicateCheckpoint(
                        generationCursor: index,
                        anchorCursor: 0,
                        attemptedPairs: 0,
                        groups: []
                    ),
                    generationWeight * Float(index) / Float(max(total, 1))
                )
                return ([], nil)
            }
            if index % 20 == 0 {
                await Task.yield()
            }
            var hash: UInt64 = 0
            if let stored = hashStore.hash(for: asset.id, modified: asset.modificationDate) {
                candidates.append((asset, stored))
            } else if let phAsset = phById[asset.id] {
                await pace()
                if let image = await loadCGImage(for: phAsset) {
                    if let grid = VisualPreFilter.luminanceGrid(from: image) {
                        hash = VisualPreFilter.hash64(from: grid)
                    }
                    hashStore.record(hash, for: asset.id, modified: asset.modificationDate)
                    candidates.append((asset, hash))
                }
            }
            let value = generationWeight * Float(index + 1) / Float(max(total, 1))
            if (index + 1) % checkpointInterval == 0 || index + 1 == total {
                saveHashes(force: index + 1 == total)
                checkpoint(
                    previousComparison ?? VisualDuplicateCheckpoint(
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

        let comparison = VisualDuplicateCheckpoint.comparison(for: candidates, threshold: threshold, resuming: resume)
        var visited = Set<String>()
        var groups: [DuplicateGroup] = []
        var attemptedPairs = comparison.checkpoint?.attemptedPairs ?? 0

        // A checkpoint without a matching candidate sequence starts a fresh comparison.
        if let compatible = comparison.checkpoint {
            let assetsById = Dictionary(candidates.map { ($0.asset.id, $0.asset) }, uniquingKeysWith: { first, _ in first })
            for saved in compatible.groups {
                let restoredAssets = saved.assetIds.compactMap { assetsById[$0] }
                guard restoredAssets.count > 1,
                      let keeper = DuplicateGroup.keeperId(preferring: saved.bestAssetId, in: restoredAssets) else { continue }
                groups.append(DuplicateGroup(id: saved.id, assets: restoredAssets, bestAssetId: keeper, type: .visual))
                visited.formUnion(restoredAssets.map(\.id))
            }
        }
        // The display throttle: groups the earlier run found are shown at once.
        var groupsThrottle = CheckpointThrottle(minInterval: .seconds(1))
        var groupsChanged = false
        if !groups.isEmpty, groupsThrottle.shouldWrite() {
            groupsFound(groups)
        }

        // Feature prints for the photos being compared. Each print was made
        // once per comparison; now it is made once while it stays in the cache.
        var printCache = BoundedCache<String, FeaturePrint>(capacity: Self.featurePrintCacheCapacity)
        var failedPrints = Set<String>()
        func featurePrint(for asset: AssetSummary) async -> FeaturePrint? {
            if let cached = printCache.value(for: asset.id) { return cached }
            if failedPrints.contains(asset.id) { return nil }
            await pace()
            guard let made = await loadFeaturePrint(for: asset, phById: phById) else {
                failedPrints.insert(asset.id)
                return nil
            }
            printCache.insert(made, for: asset.id)
            return made
        }

        func snapshot(at anchor: Int) -> VisualDuplicateCheckpoint {
            VisualDuplicateCheckpoint(
                generationCursor: 0, anchorCursor: anchor, attemptedPairs: attemptedPairs,
                groups: groups.map {
                    DuplicateGroupCheckpoint(id: $0.id, assetIds: $0.assets.map(\.id), bestAssetId: $0.bestAssetId)
                },
                candidateSignature: comparison.signature
            )
        }
        for i in comparison.anchors {
            // Preserve groups already found rather than discarding completed work on cancel.
            if Task.isCancelled {
                checkpoint(snapshot(at: i),
                           generationWeight + comparisonWeight * Float(i) / Float(max(candidates.count, 1)))
                return (groups.sorted { $0.assets.count > $1.assets.count }, nil)
            }

            if !visited.contains(candidates[i].asset.id) {
                // Photos already in a group are never compared again, so they must
                // not use up the per-anchor limit.
                let anchorHash = candidates[i].hash
                let neighbors = NeighborLimit.prioritized(
                    candidateIndex.laterNeighbors(of: i).filter { !visited.contains(candidates[$0].asset.id) },
                    limit: NeighborLimit.maxComparisonsPerAnchor
                ) { j in
                    // Closest perceptual hash first. A missing hash tells nothing.
                    anchorHash == 0 || candidates[j].hash == 0
                        ? 64 : VisualPreFilter.hammingDistance(anchorHash, candidates[j].hash)
                }
                var group: [AssetSummary] = [candidates[i].asset]
                visited.insert(candidates[i].asset.id)

                if !neighbors.isEmpty,
                   let anchorPrint = await featurePrint(for: candidates[i].asset) {
                    for j in neighbors {
                        if Task.isCancelled {
                            checkpoint(snapshot(at: i),
                                       generationWeight + comparisonWeight * Float(i) / Float(max(candidates.count, 1)))
                            return (groups.sorted { $0.assets.count > $1.assets.count }, nil)
                        }
                        guard !visited.contains(candidates[j].asset.id) else { continue }

                        attemptedPairs += 1
                        guard let candidatePrint = await featurePrint(for: candidates[j].asset) else {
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
                    groupsChanged = true
                }
            }

            let value = generationWeight + comparisonWeight * Float(i + 1) / Float(max(candidates.count, 1))
            if (i + 1) % checkpointInterval == 0 || i + 1 == candidates.count {
                checkpoint(snapshot(at: i + 1), value)
            }
            if step.advances(to: value) { progress(value) }
            if groupsChanged, groupsThrottle.shouldWrite() {
                groupsChanged = false
                groupsFound(groups)
            }
        }

        let completed = snapshot(at: candidates.count)
        checkpoint(completed, 1)
        progress(1)
        return (groups.sorted { $0.assets.count > $1.assets.count }, completed)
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
