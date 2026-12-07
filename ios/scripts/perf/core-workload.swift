// CPU workloads for benchmark-core.py. The driver compiles this file against
// the same production methods at each revision.
import Foundation

struct Asset { let id: String; let fileSize: Int64 }
enum Decision { case deleted, kept }
enum StoredDecision { case marked }
struct Undo { let asset: Asset; let decision: Decision }
struct Stats { var deletedCount: Int; var deletedBytes: Int64 }

final class Review {
    var pendingDeletionIds: [String]
    var pendingDeletionSizeById: [String: Int64]
    var pendingDeletionAssetById: [String: Asset]
    var undoStack: [Undo]
    var sessionStats: Stats

    init(_ items: [Asset]) {
        pendingDeletionIds = items.map(\.id)
        pendingDeletionSizeById = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0.fileSize) })
        pendingDeletionAssetById = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0) })
        undoStack = items.map { Undo(asset: $0, decision: .deleted) }
        sessionStats = Stats(deletedCount: items.count, deletedBytes: items.reduce(0) { $0 + $1.fileSize })
    }

    // The production method returns immediately here on an in-memory deck.
    func forget(_ ids: Set<String>, matching decision: StoredDecision? = nil) {}
}

func benchmarkReview(count: Int) {
    let items = (0..<count).map { Asset(id: "local-photo-\($0)/L0/001", fileSize: Int64($0 + 1)) }
    let kept = Set(items.enumerated().compactMap { $0.offset.isMultiple(of: 2) ? $0.element.id : nil })
    let model = Review(items)

    let start = DispatchTime.now().uptimeNanoseconds
    model.applyDeletionReview(keeping: kept)
    let elapsed = DispatchTime.now().uptimeNanoseconds - start

    let remaining = items.filter { !kept.contains($0.id) }
    let ids = remaining.map(\.id)
    precondition(model.pendingDeletionIds == ids && model.undoStack.map(\.asset.id) == ids)
    precondition(model.sessionStats.deletedCount == ids.count)
    precondition(model.sessionStats.deletedBytes == remaining.reduce(0) { $0 + $1.fileSize })
    precondition(model.pendingDeletionSizeById == Dictionary(uniqueKeysWithValues: remaining.map { ($0.id, $0.fileSize) }))
    precondition(Set(model.pendingDeletionAssetById.keys) == Set(ids))
    print(Double(elapsed) / 1e6, ids.count)
}

func benchmarkHashes(count: Int, clustered: Bool) {
    var seed: UInt64 = 3
    let hashes: [UInt64] = (0..<count).map { _ in
        seed = seed &* 6364136223846793005 &+ 1442695040888963407
        return clustered ? seed | 0x0000_FFFF_0000_FFFF : seed
    }
    let start = DispatchTime.now().uptimeNanoseconds
    let index = VisualPreFilter.CandidateIndex(hashes: hashes)
    var pairs = 0
    for i in hashes.indices { pairs += index.laterNeighbors(of: i).count }
    let elapsed = DispatchTime.now().uptimeNanoseconds - start

    // Sample complete rows against a direct comparison, including their order.
    for i in stride(from: 0, to: count, by: max(count / 64, 1)) {
        let expected = ((i + 1)..<count).filter { j in
            hashes[i] == 0 || hashes[j] == 0 || (hashes[i] ^ hashes[j]).nonzeroBitCount <= 12
        }
        precondition(index.laterNeighbors(of: i) == expected)
    }
    print(Double(elapsed) / 1e6, pairs)
}

struct BurstGroup {
    let id: String
    let assets: [Asset]
    let bestAssetId: String
}

func benchmarkBursts(count: Int, manualPercent: Int) {
    let old = (0..<count).map { index in
        let id = "burst-\(index)"
        let frames = (0..<3).map { Asset(id: id + "-\($0)", fileSize: 1_000_000) }
        return BurstGroup(id: id, assets: frames, bestAssetId: frames[0].id)
    }
    let fresh = old.reversed().map { BurstGroup(id: $0.id, assets: $0.assets, bestAssetId: $0.assets[1].id) }
    let manual = Set(old.enumerated().filter { $0.offset % 100 < manualPercent }.map { $0.element.id })
    let start = DispatchTime.now().uptimeNanoseconds
    let result = BurstGroup.preservingManualBests(in: fresh, oldGroups: old, manuallySetBest: manual)
    let elapsed = DispatchTime.now().uptimeNanoseconds - start
    precondition(result.count == count)
    for (actual, expected) in zip(result, fresh) {
        precondition(actual.id == expected.id)
        precondition(actual.bestAssetId == (manual.contains(expected.id) ? expected.assets[0].id : expected.bestAssetId))
    }
    print(Double(elapsed) / 1e6, manual.count)
}

let count = Int(CommandLine.arguments[2])!
if CommandLine.arguments[1] == "review" {
    benchmarkReview(count: count)
} else if CommandLine.arguments[1] == "bursts" {
    benchmarkBursts(count: count, manualPercent: Int(CommandLine.arguments[3])!)
} else {
    benchmarkHashes(count: count, clustered: CommandLine.arguments[1] == "clustered")
}
