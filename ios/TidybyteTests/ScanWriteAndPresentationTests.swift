import Observation
import SwiftData
import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class ScanWriteAndPresentationTests: XCTestCase {
    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: .distantPast, modificationDate: nil,
                     pixelWidth: 120, pixelHeight: 120, duration: 0, fileSize: 100, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                     isScreenshot: false, isLocallyAvailable: true)
    }

    func testOpenPreviewObservesEveryOriginalsKeptTransitionWithoutReconstruction() throws {
        let schema = Schema([CompressionRecord.self])
        let store = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let swap = try CompressionSwap(mediaType: .photo, assetId: "item", originalSize: 100,
                                       exportPreset: "test", modelContext: store.mainContext)
        let pending = PendingOriginal(assetId: "item", originalSize: 100, compressedSize: 50, swap: swap)
        for usesAssetProvider in [false, true] {
            for mask in 0..<8 {
                let source = PhotoCompressionViewModel()
                let present = { !source.keptOriginals.isEmpty }
                let items = [asset("item")]
                let preview = usesAssetProvider
                    ? MediaPreviewView(assetsProvider: { items }, startIndex: 0, photoService: .shared, showOriginalsKept: present)
                    : MediaPreviewView(assets: items, startIndex: 0, photoService: .shared, showOriginalsKept: present)
                var prior = false
                for step in 0..<3 {
                    let visible = mask & (1 << step) != 0
                    let change = XCTestExpectation(description: "the open cover observes its source")
                    let before = withObservationTracking {
                        preview.originalsKeptPresentation.wrappedValue
                    } onChange: { change.fulfill() }
                    XCTAssertEqual(before, prior)
                    source.keptOriginals = visible ? [pending] : []
                    if visible != prior {
                        XCTAssertEqual(XCTWaiter.wait(for: [change], timeout: 0), .completed)
                    }
                    XCTAssertEqual(preview.originalsKeptPresentation.wrappedValue, visible)
                    prior = visible
                }
            }
        }
        let ordinary = MediaPreviewView(assets: [asset("item")], startIndex: 0, photoService: .shared)
        XCTAssertFalse(ordinary.originalsKeptPresentation.wrappedValue)
    }

    func testSimilarGroupSelectionIsFrozenDuringDeletionAndTargetsOnlySurvivingGroups() async {
        for marked in 0..<8 {
            for removed in 0..<4 {
                let model = SimilarPhotosViewModel()
                let first = SimilarGroup(id: "first", assets: ["a", "b", "c"].map(asset), bestAssetId: "a")
                let second = SimilarGroup(id: "second", assets: ["d", "e", "f"].map(asset), bestAssetId: "d")
                model.groups = [first, second]
                let optional = ["c", "e", "f"].enumerated().compactMap { marked & (1 << $0.offset) == 0 ? nil : $0.element }
                let initial = Set(["b"] + optional)
                let requested = initial.intersection(["b", "c"])
                let gone = Set(["b", "c"].enumerated().compactMap { removed & (1 << $0.offset) == 0 ? nil : $0.element }).intersection(requested)
                model.selectedForDeletion = initial
                var calls = 0
                model.performDelete = { ids in
                    calls += 1
                    XCTAssertTrue(model.isDeleting)
                    XCTAssertEqual(Set(ids), requested)
                    model.toggleGroupSelection(first)
                    XCTAssertEqual(model.selectedForDeletion, initial)
                    model.toggleGroupSelection(second)
                    XCTAssertEqual(model.selectedForDeletion, initial)
                    return PhotoDeletionOutcome(deletedIds: [], alreadyAbsentIds: gone)
                }
                await model.delete(group: first)
                XCTAssertEqual(calls, 1)
                XCTAssertFalse(model.isDeleting)
                let remaining = initial.subtracting(gone)
                XCTAssertEqual(model.selectedForDeletion, remaining)
                // A stale group handle may still deliver an action after its
                // row collapses. The other group's normal Select still works.
                if gone == ["b", "c"] {
                    model.toggleGroupSelection(first)
                    XCTAssertEqual(model.selectedForDeletion, remaining)
                }
                model.toggleGroupSelection(second)
                let extras: Set<String> = ["e", "f"]
                XCTAssertEqual(model.selectedForDeletion, remaining.isSuperset(of: extras)
                               ? remaining.subtracting(extras) : remaining.union(extras))
                model.performDelete = { _ in PhotoDeletionOutcome(deletedIds: [], alreadyAbsentIds: []) }
            }
        }
    }

    func testTextScanProgressCheckpointCadenceAndEveryInterruptedPrefix() throws {
        for shift in 0..<4 {
            var model = TextPhotosViewModel()
            let candidates = (1...207).map { asset(String($0)) }
            let ids = candidates.map(\.id)
            let summaries = Dictionary(uniqueKeysWithValues: candidates.map { ($0.id, $0) })
            model.beginScan()
            model.beginCheckpoint(candidateIds: ids, cursor: 0)
            var matches = Set<String>(), visible = Set<String>()
            var progressTicks: [Int] = [], checkpointTicks: [Int] = []
            var skips = 0, failures = 0
            let total = candidates.count
            for (index, photo) in candidates.enumerated() {
                let cursor = index + 1
                let amount: TextAmount?
                switch (cursor + shift) % 4 {
                case 0: amount = nil; skips += 1
                case 1: amount = TextAmount(characterCount: 0, lineCount: 0, succeeded: false); failures += 1
                case 2: amount = TextAmount(characterCount: 2, lineCount: 1)
                default:
                    amount = TextAmount(characterCount: 200, lineCount: 10)
                    matches.insert(photo.id)
                }
                model.finishCandidate(amount, for: photo, cursor: cursor, total: total) { progress in
                    progressTicks.append(cursor)
                    XCTAssertEqual(progress, Float(cursor) / Float(total))
                    visible = matches
                } checkpoint: { progress in
                    checkpointTicks.append(cursor)
                    XCTAssertEqual(progress, Float(cursor) / Float(total))
                    XCTAssertEqual(Set(model.checkpointPayload().photos.keys), matches)
                }
                XCTAssertEqual(Set(model.photos.map(\.id)), visible)
                // Persist the exact Codable payload used when leaving the scan,
                // including prefixes between display ticks. A resumed loop
                // begins at the cursor and cannot rediscover earlier matches.
                let data = try JSONEncoder().encode(model.checkpointPayload())
                let checkpoint = try JSONDecoder().decode(TextPhotosViewModel.CheckpointPayload.self, from: data)
                XCTAssertEqual(checkpoint.candidateIds, ids)
                XCTAssertEqual(checkpoint.cursor, cursor)
                XCTAssertEqual(checkpoint.skippedAnalysisCount, skips)
                XCTAssertEqual(checkpoint.failedAnalysisCount, failures)
                XCTAssertEqual(Set(checkpoint.photos.keys), matches)
                if [9, 11, 99, 101, 205].contains(cursor) {
                    let resumed = TextPhotosViewModel()
                    resumed.beginScan()
                    resumed.restoreCheckpoint(checkpoint, summaries: summaries)
                    resumed.beginCheckpoint(candidateIds: ids, cursor: checkpoint.cursor)
                    XCTAssertEqual(Set(resumed.photos.map(\.id)), matches)
                    model = resumed
                    visible = matches
                }
            }
            XCTAssertEqual(progressTicks, Array(stride(from: 10, through: total, by: 10)))
            XCTAssertEqual(checkpointTicks, [100, 200])
        }
    }
}
