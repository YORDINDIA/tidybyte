import os
import XCTest
@testable import Tidybyte

// MARK: - Fixtures

private func makeAsset(
    id: String,
    fileSize: Int64 = 8_000_000,
    pixelWidth: Int = 4032,
    pixelHeight: Int = 3024,
    locallyAvailable: Bool = true,
    isFavorite: Bool = false,
    creationDate: Date? = .now
) -> AssetSummary {
    AssetSummary(
        id: id,
        mediaType: .photo,
        creationDate: creationDate,
        modificationDate: creationDate,
        pixelWidth: pixelWidth,
        pixelHeight: pixelHeight,
        duration: 0,
        fileSize: fileSize,
        filename: "\(id).jpg",
        isFavorite: isFavorite,
        isBurst: false,
        burstIdentifier: nil,
        isLivePhoto: false,
        isScreenshot: false,
        isLocallyAvailable: locallyAvailable
    )
}

// MARK: - DUP-01 / DUP-12: visual scan pre-filter

@MainActor
final class DuplicatesRegressionTests: XCTestCase {

    // MARK: Hash

    func testHash64IsStableForIdenticalGrids() {
        let grid: [UInt8] = (0..<64).map { UInt8(($0 * 4) % 256) }
        XCTAssertEqual(VisualPreFilter.hash64(from: grid), VisualPreFilter.hash64(from: grid))
    }

    func testHash64DistinguishesVeryDifferentGrids() {
        let flat: [UInt8] = Array(repeating: 0, count: 64)
        let checkerboard: [UInt8] = (0..<64).map { $0 % 2 == 0 ? 0 : 255 }
        let distance = VisualPreFilter.hammingDistance(
            VisualPreFilter.hash64(from: flat),
            VisualPreFilter.hash64(from: checkerboard)
        )
        XCTAssertGreaterThan(distance, VisualPreFilter.maxHammingDistance)
    }

    func testLuminanceGridFromCGImage() throws {
        let width = 16
        let height = 16
        let context = try XCTUnwrap(CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        ))
        context.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let image = try XCTUnwrap(context.makeImage())
        let grid = try XCTUnwrap(VisualPreFilter.luminanceGrid(from: image))
        XCTAssertEqual(grid.count, 64)
        XCTAssertTrue(grid.allSatisfy { $0 > 200 })
        // Same image, same grid — the pre-filter hash is deterministic.
        XCTAssertEqual(grid, VisualPreFilter.luminanceGrid(from: image))
    }

    // MARK: Hamming bound

    func testShouldCompareAdmitsWithinBoundPairs() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        let identical = a
        let nearThreshold = a ^ 0b11111 // 5 bits differ
        let atBound = a ^ 0xFFF // 12 bits differ — exactly at the bound
        XCTAssertTrue(VisualPreFilter.shouldCompare(a, identical))
        XCTAssertTrue(VisualPreFilter.shouldCompare(a, nearThreshold))
        XCTAssertTrue(VisualPreFilter.shouldCompare(a, atBound))
    }

    func testShouldCompareRejectsFarPairs() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        XCTAssertFalse(VisualPreFilter.shouldCompare(a, ~a))
        let pastBound = a ^ 0x1FFF // 13 bits differ — one past the bound
        XCTAssertFalse(VisualPreFilter.shouldCompare(a, pastBound))
    }

    func testShouldCompareNeverPrunesSentinel() {
        // The 0 sentinel carries no hash information — it must never be pruned
        // by the cheap gate, matching `candidatePairs`'s sentinel pairing.
        XCTAssertTrue(VisualPreFilter.shouldCompare(0, 0xAAAAAAAAAAAAAAAA))
        XCTAssertTrue(VisualPreFilter.shouldCompare(0xAAAAAAAAAAAAAAAA, 0))
        XCTAssertTrue(VisualPreFilter.shouldCompare(0, ~UInt64(0)))
        XCTAssertTrue(VisualPreFilter.shouldCompare(0, 0))
    }

    func testPairKeyIsOrderIndependent() {
        XCTAssertEqual(PairKey("b", "a"), PairKey("a", "b"))
        XCTAssertEqual(PairKey("b", "a").hashValue, PairKey("a", "b").hashValue)
    }

    // MARK: Candidate-pair bucketing

    func testGeneratedCandidateRowsMatchBruteForceInScanOrder() {
        var hashes: [UInt64] = []
        var seed: UInt64 = 0x9E3779B97F4A7C15
        for i in 0..<128 {
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            var mask: UInt64 = 0
            for bit in 0..<(i % 18) { mask |= 1 << ((i + bit * 17) % 64) }
            hashes.append(contentsOf: [seed, seed ^ mask])
            if i.isMultiple(of: 11) { hashes.append(0) }
        }
        // At distance 12, the first six chunks can each differ twice.
        // The seventh chunk alone admits this pair.
        let boundary = (0..<6).reduce(UInt64(0)) { $0 | (3 << ($1 * 9)) }
        hashes.insert(contentsOf: [UInt64.max, UInt64.max ^ boundary], at: 0)
        let index = VisualPreFilter.CandidateIndex(hashes: hashes)
        var expectedPairs = Set<PairKey>()
        for i in hashes.indices {
            let expected = ((i + 1)..<hashes.count).filter { j in
                hashes[i] == 0 || hashes[j] == 0 || (hashes[i] ^ hashes[j]).nonzeroBitCount <= 12
            }
            XCTAssertEqual(index.laterNeighbors(of: i), expected, "anchor " + String(i))
            expectedPairs.formUnion(expected.map { PairKey(String(i), String($0)) })
        }
        let byID = Dictionary(uniqueKeysWithValues: hashes.indices.map { (String($0), hashes[$0]) })
        let streamed = Array(VisualPreFilter.candidatePairs(byID))
        XCTAssertEqual(Set(streamed), expectedPairs)
        XCTAssertEqual(streamed.count, expectedPairs.count)
        XCTAssertEqual(index.laterNeighbors(of: -1), [])
        XCTAssertEqual(index.laterNeighbors(of: hashes.count), [])
    }

    func testCandidatePairsRejectsFarPair() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        // Sixteen changed bits exceed the 12-bit bound.
        let mask: UInt64 = 0xC0C0C0C0C0C0C0C0
        let far = a ^ mask
        XCTAssertEqual(VisualPreFilter.hammingDistance(a, far), 16)
        let hashes = ["a": a, "far": far]
        XCTAssertFalse(VisualPreFilter.candidatePairs(hashes).contains(PairKey("a", "far")))
    }

    func testCandidatePairsAdmitsPairAtBound() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        // Exactly 12 differing bits — the boundary of the bound. The pair must
        // survive the bucketing (some 8-bit chunk differs by <= 1 bit) AND the
        // Hamming re-check (<= 12).
        let atBound = a ^ 0x0FFF
        XCTAssertEqual(VisualPreFilter.hammingDistance(a, atBound), 12)
        let hashes = ["a": a, "b": atBound]
        XCTAssertTrue(VisualPreFilter.candidatePairs(hashes).contains(PairKey("a", "b")))
    }

    func testCandidatePairsRejectsPairJustPastBound() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        let pastBound = a ^ 0x1FFF // 13 bits — one past the bound
        XCTAssertEqual(VisualPreFilter.hammingDistance(a, pastBound), 13)
        let hashes = ["a": a, "b": pastBound]
        XCTAssertFalse(VisualPreFilter.candidatePairs(hashes).contains(PairKey("a", "b")))
    }

    // MARK: Sentinel (no-hash) handling

    func testCandidatePairsWithSentinelHashPairsWithEverything() {
        let a: UInt64 = 0xAAAAAAAAAAAAAAAA
        let far = ~a
        let hashes = ["normal": a, "no-hash": 0, "far": far]
        let candidates = VisualPreFilter.candidatePairs(hashes)

        // An asset whose luminance grid failed (hash 0) carries no information
        // and must never be pruned — not even against a hash that is maximally
        // far from everything else.
        XCTAssertTrue(candidates.contains(PairKey("no-hash", "normal")))
        XCTAssertTrue(candidates.contains(PairKey("no-hash", "far")), "a no-hash asset must never be pruned")
        // Two hashed assets far apart stay pruned as before.
        XCTAssertFalse(candidates.contains(PairKey("normal", "far")))
    }

    func testHash64IsNeverZeroForNonEmptyGrid() {
        // The 0 sentinel must never be produced naturally: uniform grids hash
        // to all-ones (every cell >= the grid mean), and a varied grid has a
        // mix of bits.
        XCTAssertEqual(VisualPreFilter.hash64(from: Array(repeating: 0, count: 64)), UInt64.max)
        XCTAssertEqual(VisualPreFilter.hash64(from: Array(repeating: 255, count: 64)), UInt64.max)
        // A cell beyond the 64-bit grid cannot raise the mean of the hashed cells.
        let oversized = Array(repeating: UInt8(0), count: 64) + [255]
        XCTAssertEqual(VisualPreFilter.hash64(from: oversized), UInt64.max)
        let varied: [UInt8] = (0..<64).map { UInt8(($0 * 4) % 256) }
        let variedHash = VisualPreFilter.hash64(from: varied)
        XCTAssertNotEqual(variedHash, 0)
        XCTAssertNotEqual(variedHash, UInt64.max)
    }

    // MARK: DUP-03: iCloud-only skipping

    func testSplitByLocalAvailabilityCountsSkipped() {
        let assets = [
            makeAsset(id: "local"),
            makeAsset(id: "icloud-1", locallyAvailable: false),
            makeAsset(id: "icloud-2", locallyAvailable: false)
        ]
        let (candidates, skipped) = DuplicateDetectionService.splitByLocalAvailability(assets)
        XCTAssertEqual(skipped, 2)
        XCTAssertEqual(Set(candidates.map(\.id)), ["local"])
    }

    func testSplitByLocalAvailabilityAllLocal() {
        let assets = [makeAsset(id: "a"), makeAsset(id: "b")]
        let (candidates, skipped) = DuplicateDetectionService.splitByLocalAvailability(assets)
        XCTAssertEqual(skipped, 0)
        XCTAssertEqual(Set(candidates.map(\.id)), ["a", "b"])
    }

    /// The modification dates a checkpoint records for the given hashed photos.
    private func hashedDates(_ ids: [String], in assets: [AssetSummary]) -> [String: Double] {
        Dictionary(uniqueKeysWithValues: assets.filter { ids.contains($0.id) }.compactMap { asset in
            asset.modificationDate.map { (asset.id, $0.timeIntervalSinceReferenceDate) }
        })
    }

    private struct HashCalls: Sendable {
        var batches: [[String]] = []
        var hashed: [String] = []
        var checked: [String] = []
        var checkpoint: ExactDuplicateCheckpoint?
    }

    func testExactScanCountsOnlyConfirmedOffDeviceHashFailures() async {
        enum Original: CaseIterable, Sendable {
            case vanished, missingPrimary, localReadError, offloaded, digestA, digestB
        }
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let ids = ["a", "b", "c"]
        let assets = ids.map { makeAsset(id: $0) } + [makeAsset(id: "known-offline", locallyAvailable: false)]
        for a in Original.allCases {
            for b in Original.allCases {
                for c in Original.allCases {
                    let originals = Dictionary(uniqueKeysWithValues: zip(ids, [a, b, c]))
                    let calls = OSAllocatedUnfairLock(initialState: HashCalls())
                    let result = await service.scanExact(assets: assets, resume: nil, resolve: { requested in
                        calls.withLock { $0.batches.append(requested) }
                        let present = requested.filter { originals[$0] != .vanished }
                        return Dictionary(uniqueKeysWithValues: present.map { ($0, $0) })
                    }, hash: { id in
                        calls.withLock { $0.hashed.append(id) }
                        switch originals[id] {
                        case .digestA: return "A"
                        case .digestB: return "B"
                        default: return nil
                        }
                    }, isOnDevice: { id in
                        calls.withLock { $0.checked.append(id) }
                        // readResources treats no resources as locally available.
                        return originals[id] != .offloaded
                    }, progress: { _ in }, checkpoint: { state, _ in calls.withLock { $0.checkpoint = state } })

                    let observed = calls.withLock { $0 }
                    XCTAssertEqual(observed.batches, [ids])
                    XCTAssertEqual(observed.hashed, ids.filter { originals[$0] != .vanished })
                    XCTAssertEqual(observed.checked, ids.filter { [.missingPrimary, .localReadError, .offloaded].contains(originals[$0]) })
                    let skipped = 1 + originals.values.filter { $0 == .offloaded }.count
                    XCTAssertEqual(result.skippedCount, skipped)
                    var hashes: [String: [String]] = [:]
                    for id in ids where originals[id] == .digestA { hashes["A", default: []].append(id) }
                    for id in ids where originals[id] == .digestB { hashes["B", default: []].append(id) }
                    XCTAssertEqual(observed.checkpoint, .init(
                        cursor: ids.count, hashGroups: hashes, skippedCount: skipped,
                        modified: hashedDates(hashes.values.flatMap { $0 }, in: assets)
                    ))
                    let groups = Dictionary(uniqueKeysWithValues: result.groups.map { ($0.id, $0.assets.map(\.id)) })
                    XCTAssertEqual(groups, hashes.filter { $0.value.count >= 2 })
                }
            }
        }
    }

    func testCancelledExactHashOrAvailabilityCheckResumesAtTheUnsettledAsset() async throws {
        let ids = ["a", "b", "c"]
        let assets = ids.map { makeAsset(id: $0) }
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let resolve: @Sendable ([String]) -> [String: String] = { Dictionary(uniqueKeysWithValues: $0.map { ($0, $0) }) }
        for (index, interrupted) in ids.enumerated() {
            for cancelDuringHash in [false, true] {
                let calls = OSAllocatedUnfairLock(initialState: HashCalls())
                let partial = await Task {
                    await service.scanExact(assets: assets, resume: nil, resolve: resolve, hash: { id in
                        calls.withLock { $0.hashed.append(id) }
                        guard id == interrupted else { return "same" }
                        if cancelDuringHash { withUnsafeCurrentTask { $0?.cancel() } }
                        return nil
                    }, isOnDevice: { id in
                        calls.withLock { $0.checked.append(id) }
                        withUnsafeCurrentTask { $0?.cancel() }
                        return false
                    }, progress: { _ in }, checkpoint: { state, _ in calls.withLock { $0.checkpoint = state } })
                }.value
                let first = calls.withLock { $0 }
                XCTAssertEqual(first.hashed, Array(ids.prefix(index + 1)))
                XCTAssertEqual(first.checked, cancelDuringHash ? [] : [interrupted])
                XCTAssertEqual(partial.skippedCount, 0)
                let saved = try XCTUnwrap(first.checkpoint)
                XCTAssertEqual(saved, .init(
                    cursor: index, hashGroups: index == 0 ? [:] : ["same": Array(ids.prefix(index))], skippedCount: 0,
                    modified: hashedDates(Array(ids.prefix(index)), in: assets)
                ))
                let resumed = await service.scanExact(assets: assets, resume: saved, resolve: resolve, hash: { id in
                    calls.withLock { $0.hashed.append(id) }
                    return "same"
                }, isOnDevice: { _ in XCTFail("a completed digest needs no availability check"); return true },
                   progress: { _ in }, checkpoint: { _, _ in })
                XCTAssertEqual(calls.withLock { Array($0.hashed.dropFirst(index + 1)) }, Array(ids.dropFirst(index)))
                XCTAssertEqual(resumed.groups.map { $0.assets.map(\.id) }, [ids])
                XCTAssertEqual(resumed.skippedCount, 0)
            }
        }
    }

    // MARK: Resumable scanner state

    func testExactCheckpointRoundTripsCursorAndHashGroups() throws {
        let checkpoint = ExactDuplicateCheckpoint(
            cursor: 4,
            hashGroups: ["hash": ["a", "b"]],
            skippedCount: 2
        )
        let data = try JSONEncoder().encode(checkpoint)
        let restored = try JSONDecoder().decode(ExactDuplicateCheckpoint.self, from: data)
        XCTAssertEqual(restored, checkpoint)
    }

    func testVisualCheckpointRoundTripsAnchorAndPartialGroups() throws {
        let checkpoint = VisualDuplicateCheckpoint(
            generationCursor: 8,
            anchorCursor: 3,
            attemptedPairs: 5,
            groups: [DuplicateGroupCheckpoint(id: "g", assetIds: ["a", "b"], bestAssetId: "a")]
        )
        let data = try JSONEncoder().encode(checkpoint)
        let restored = try JSONDecoder().decode(VisualDuplicateCheckpoint.self, from: data)
        XCTAssertEqual(restored, checkpoint)
    }

    func testVisualResumeRechecksPairsWhenTheCandidateSequenceChanges() throws {
        typealias Candidate = (asset: AssetSummary, hash: UInt64)
        let original: [Candidate] = [
            (makeAsset(id: "unrelated"), 0xAAAAAAAAAAAAAAAA),
            (makeAsset(id: "a"), .max), (makeAsset(id: "b"), .max)
        ]
        func plan(_ candidates: [Candidate], _ checkpoint: VisualDuplicateCheckpoint?, threshold: Float = 0.5)
            -> (signature: Data, checkpoint: VisualDuplicateCheckpoint?, anchors: Range<Int>) {
            VisualDuplicateCheckpoint.comparison(for: candidates, threshold: threshold, resuming: checkpoint)
        }
        var saved = VisualDuplicateCheckpoint(generationCursor: 0, anchorCursor: 1, attemptedPairs: 0, groups: [])
        // An older checkpoint that predates the signature can still decode.
        let legacy = try JSONDecoder().decode(VisualDuplicateCheckpoint.self, from: JSONEncoder().encode(saved))
        XCTAssertEqual(plan(original, legacy).anchors, 0..<3)
        saved.candidateSignature = plan(original, nil).signature
        XCTAssertEqual(plan(original, saved).anchors, 1..<3)

        // The library still lists all three photos, but the first thumbnail
        // failed to load this time. Starting at the previous anchor misses a/b.
        let rebuilt = Array(original.dropFirst())
        let index = VisualPreFilter.CandidateIndex(hashes: rebuilt.map(\.hash))
        let pairs = plan(rebuilt, saved).anchors.flatMap { i in
            index.laterNeighbors(of: i).map { j in PairKey(rebuilt[i].asset.id, rebuilt[j].asset.id) }
        }
        XCTAssertEqual(pairs, [PairKey("a", "b")])
        for offset in original.indices {
            var reordered = original
            reordered.swapAt(offset, (offset + 1) % original.count)
            XCTAssertNil(plan(reordered, saved).checkpoint)
            var rehashed = original
            rehashed[offset].hash ^= 1
            XCTAssertNil(plan(rehashed, saved).checkpoint)
        }
        XCTAssertNil(plan(original, saved, threshold: 0.6).checkpoint)
    }

    // MARK: Exact scan hashes only assets that share a size

    private func sized(_ id: String, _ primarySize: Int64, width: Int = 4032) -> AssetSummary {
        var asset = makeAsset(id: id, pixelWidth: width)
        asset.primaryResourceSize = primarySize
        return asset
    }

    private func idSets(_ groups: [[AssetSummary]]) -> Set<Set<String>> {
        Set(groups.map { Set($0.map(\.id)) })
    }

    /// Same pixel size is the norm on a large library. Only assets whose
    /// hashed resource has the same byte count can be identical.
    func testExactCandidatesSplitDimensionBucketBySize() {
        let groups = DuplicateDetectionService.exactHashCandidates([
            sized("a", 100), sized("b", 100), sized("c", 200), sized("d", 300), sized("e", 300)
        ])
        XCTAssertEqual(idSets(groups), [["a", "b"], ["d", "e"]])
    }

    /// An asset of unknown size could match any other asset of its pixel
    /// size, so its whole dimension bucket is still hashed.
    func testExactCandidatesKeepBucketWithUnknownSize() {
        let groups = DuplicateDetectionService.exactHashCandidates([
            sized("a", 100), sized("b", 200), sized("unknown", 0), sized("other", 100, width: 1000)
        ])
        XCTAssertEqual(idSets(groups), [["a", "b", "unknown"]])
    }

    func testExactCandidatesNeedSamePixelSize() {
        let groups = DuplicateDetectionService.exactHashCandidates([
            sized("a", 100), sized("b", 100, width: 1000)
        ])
        XCTAssertTrue(groups.isEmpty)
    }

    func testProgressStepReportsEachPercentOnce() {
        var step = ProgressStep()
        let reported = (0...1000).map { Float($0) / 1000 }.filter { step.advances(to: $0) }
        XCTAssertEqual(reported.count, 101)
        XCTAssertEqual(reported.first, 0)
        XCTAssertEqual(reported.last, 1)
    }

    // MARK: DUP-04: group-scoped delete and select-all

    func testNonBestAssetIdsTargetsGroupSelection() {
        let group = DuplicateGroup(
            id: "group",
            assets: [makeAsset(id: "best"), makeAsset(id: "second"), makeAsset(id: "third")],
            bestAssetId: "best",
            type: .exact
        )
        XCTAssertEqual(DuplicateFinderViewModel.nonBestAssetIds(in: group), ["second", "third"])
    }

    func testSelectAllAndDeselectAllAcrossGroups() {
        let viewModel = DuplicateFinderViewModel()
        viewModel.exactGroups = [
            DuplicateGroup(id: "g1", assets: [makeAsset(id: "a"), makeAsset(id: "b")], bestAssetId: "a", type: .exact),
            DuplicateGroup(id: "g2", assets: [makeAsset(id: "c"), makeAsset(id: "d")], bestAssetId: "c", type: .exact)
        ]
        viewModel.scanType = .exact

        XCTAssertFalse(viewModel.allSelectedForDeletion)
        // C7: Select All targets only the NON-BEST assets — keepers are never
        // armed, so a single confirmation can't delete every copy of a photo.
        viewModel.selectAllForDeletion()
        XCTAssertEqual(viewModel.selectedForDeletion, ["b", "d"])
        XCTAssertTrue(viewModel.allSelectedForDeletion)

        viewModel.deselectAllForDeletion()
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
        XCTAssertFalse(viewModel.allSelectedForDeletion)
    }

    /// A group's Select marks only that group's copies, never its keeper, and a
    /// second tap clears them. Other groups keep their marks.
    func testGroupSelectTogglesOneGroupButNotItsKeeper() {
        let viewModel = DuplicateFinderViewModel()
        let g1 = DuplicateGroup(id: "g1", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")], bestAssetId: "a", type: .visual)
        let g2 = DuplicateGroup(id: "g2", assets: [makeAsset(id: "d"), makeAsset(id: "e")], bestAssetId: "d", type: .visual)
        viewModel.visualGroups = [g1, g2]
        viewModel.scanType = .visual
        viewModel.toggleSelection("e")

        // Partly marked: Select completes the group.
        viewModel.toggleSelection("b")
        XCTAssertFalse(viewModel.isGroupSelected(g1))
        viewModel.toggleGroupSelection(g1)
        XCTAssertEqual(viewModel.selectedForDeletion, ["b", "c", "e"])
        XCTAssertTrue(viewModel.isGroupSelected(g1))

        viewModel.toggleGroupSelection(g1)
        XCTAssertEqual(viewModel.selectedForDeletion, ["e"])
        XCTAssertFalse(viewModel.isGroupSelected(g1))
    }

    /// After Keep as Best moves the keeper, Select works on the current group,
    /// even when the caller still holds the old copy, and never marks the new keeper.
    func testGroupSelectAfterKeeperChangeNeverMarksNewKeeper() {
        let viewModel = DuplicateFinderViewModel()
        let stale = DuplicateGroup(id: "g1", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")], bestAssetId: "a", type: .visual)
        viewModel.visualGroups = [stale]
        viewModel.scanType = .visual

        viewModel.setBest(assetId: "b", in: "g1")
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
        viewModel.toggleGroupSelection(stale)
        XCTAssertEqual(viewModel.selectedForDeletion, ["a", "c"])
        XCTAssertTrue(viewModel.isGroupSelected(viewModel.visualGroups[0]))

        viewModel.toggleGroupSelection(stale)
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
    }

    /// C7 invariant: keepers are never part of the select-all set.
    func testAllSelectedExcludesKeepers() {
        let viewModel = DuplicateFinderViewModel()
        viewModel.exactGroups = [
            DuplicateGroup(id: "g1", assets: [makeAsset(id: "a"), makeAsset(id: "b")], bestAssetId: "a", type: .exact)
        ]
        viewModel.scanType = .exact

        viewModel.selectAllForDeletion()
        XCTAssertEqual(viewModel.selectedForDeletion, ["b"])
        // All *deletable* (non-best) assets are selected.
        XCTAssertTrue(viewModel.allSelectedForDeletion)
        XCTAssertFalse(viewModel.selectedForDeletion.contains("a"), "the keeper is never armed by select-all")
    }

    func testDeletedCountStartsAtZero() {
        let viewModel = DuplicateFinderViewModel()
        XCTAssertEqual(viewModel.deletedCount, 0)
    }

    // MARK: DUP-07: .all de-duplication

    func testAllScanDropsExactClaimedAssetsFromVisualGroups() {
        let exact = DuplicateGroup(
            id: "exact",
            assets: [makeAsset(id: "a"), makeAsset(id: "b")],
            bestAssetId: "a",
            type: .exact
        )
        let visual = DuplicateGroup(
            id: "visual",
            assets: [makeAsset(id: "b"), makeAsset(id: "c"), makeAsset(id: "d")],
            bestAssetId: "d",
            type: .visual
        )
        let result = DuplicateFinderViewModel.deduplicateVisualGroups(
            exactGroups: [exact],
            visualGroups: [visual]
        )
        XCTAssertEqual(result.count, 1)
        XCTAssertEqual(Set(result[0].assets.map(\.id)), ["c", "d"])
        XCTAssertEqual(result[0].bestAssetId, "d") // keeper survived the claim
    }

    func testAllScanDropsVisualGroupThatCollapsesBelowTwo() {
        let exact = DuplicateGroup(
            id: "exact",
            assets: [makeAsset(id: "a"), makeAsset(id: "b")],
            bestAssetId: "a",
            type: .exact
        )
        let visual = DuplicateGroup(
            id: "visual",
            assets: [makeAsset(id: "b"), makeAsset(id: "c")],
            bestAssetId: "c",
            type: .visual
        )
        let result = DuplicateFinderViewModel.deduplicateVisualGroups(
            exactGroups: [exact],
            visualGroups: [visual]
        )
        XCTAssertTrue(result.isEmpty)
    }

    func testAllScanRepicksVisualBestWhenClaimedByExactGroup() {
        let exact = DuplicateGroup(
            id: "exact",
            assets: [makeAsset(id: "a"), makeAsset(id: "b")],
            bestAssetId: "a",
            type: .exact
        )
        // Three members so two survive the exact-claim; the visual best ("b")
        // is claimed by the exact group and must be re-picked from survivors.
        let visual = DuplicateGroup(
            id: "visual",
            assets: [
                makeAsset(id: "b", pixelWidth: 100, pixelHeight: 100),
                makeAsset(id: "c", pixelWidth: 200, pixelHeight: 200),
                makeAsset(id: "d", pixelWidth: 300, pixelHeight: 300)
            ],
            bestAssetId: "b", // claimed by the exact group
            type: .visual
        )
        let result = DuplicateFinderViewModel.deduplicateVisualGroups(
            exactGroups: [exact],
            visualGroups: [visual]
        )
        XCTAssertEqual(result.count, 1)
        XCTAssertEqual(result[0].assets.map(\.id), ["c", "d"], "claimed asset must be dropped")
        XCTAssertEqual(result[0].bestAssetId, "d", "BestAssetSelector re-pick from survivors")
    }

    // MARK: DUP-10 / de-slop: shared selection semantics

    func testSelectionStateSetBestSwap() {
        var state = SelectionState(ids: ["new-best"])
        state.setBest(newBest: "new-best", oldBest: "old-best")
        XCTAssertTrue(state.ids.isEmpty)

        // No-op when the best doesn't change.
        state.setBest(newBest: "old-best", oldBest: "old-best")
        XCTAssertTrue(state.ids.isEmpty)
    }

    func testSetBestPreservesEveryExistingKeepChoice() {
        // Nothing selected: changing the keeper marks nothing.
        var empty = SelectionState()
        empty.setBest(newBest: "other", oldBest: "plain")
        XCTAssertTrue(empty.ids.isEmpty)

        // The new best leaves deletion, another deletion choice stays armed,
        // and the old keeper stays kept.
        let third = makeAsset(id: "third")
        var selecting = SelectionState(ids: ["other", "third"])
        selecting.setBest(newBest: "other", oldBest: "plain")
        XCTAssertEqual(selecting.ids, ["third"])
    }

    func testSelectionStateSelectNonBestSkipsFavorites() {
        let favorite = AssetSummary(
            id: "fav", mediaType: .photo, creationDate: nil, modificationDate: nil,
            pixelWidth: 100, pixelHeight: 100, duration: 0, fileSize: 1_000,
            filename: nil, isFavorite: true, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
        var state = SelectionState()
        state.selectNonBest(assets: [makeAsset(id: "best"), favorite, makeAsset(id: "x")], bestAssetId: "best")
        XCTAssertEqual(state.ids, ["x"])
    }

    func testSelectionStateSelectNonBest() {
        var state = SelectionState()
        state.selectNonBest(
            assets: [makeAsset(id: "best"), makeAsset(id: "x"), makeAsset(id: "y")],
            bestAssetId: "best"
        )
        XCTAssertEqual(state.ids, ["x", "y"])
    }
}
