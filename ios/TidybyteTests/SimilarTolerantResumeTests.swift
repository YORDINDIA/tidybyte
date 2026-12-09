import XCTest
@testable import Tidybyte

/// A Similar scan resumes after the library changed. A time cluster the
/// checkpoint finished is skipped when it holds the same photos, with the same
/// dates; a cluster that gained, lost or edited a photo is analyzed again, and
/// nothing else is.
@MainActor
final class SimilarTolerantResumeTests: XCTestCase {
    private let threshold: Float = 0.7
    private let window = 60.0

    private func photo(
        _ id: String,
        at taken: TimeInterval,
        modified: TimeInterval = 100,
        favorite: Bool = false
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: taken),
            modificationDate: Date(timeIntervalSinceReferenceDate: modified),
            pixelWidth: 10,
            pixelHeight: 10,
            duration: 0,
            fileSize: 100,
            filename: nil,
            isFavorite: favorite,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    /// Three clusters of photos taken seconds apart, far from one another.
    private var library: [AssetSummary] {
        [
            photo("a", at: 0), photo("b", at: 10), photo("c", at: 20),
            photo("d", at: 1_000), photo("e", at: 1_010),
            photo("f", at: 5_000), photo("g", at: 5_030)
        ]
    }

    private func clusters(_ photos: [AssetSummary]) -> [[AssetSummary]] {
        let sorted = photos.sorted { ($0.creationDate ?? .distantPast) < ($1.creationDate ?? .distantPast) }
        return SimilarPhotosViewModel.timeClusters(of: sorted, window: window)
    }

    private func keys(_ photos: [AssetSummary]) -> [String] {
        clusters(photos).map { SimilarPhotosViewModel.clusterKey($0, threshold: threshold) }
    }

    private func ids(_ clusters: [[AssetSummary]]) -> [[String]] {
        clusters.map { $0.map(\.id) }
    }

    // MARK: - Cluster keys

    func testClustersSplitAtTheTimeWindowAndASinglePhotoIsNoCluster() {
        XCTAssertEqual(ids(clusters(library + [photo("lonely", at: 9_000)])), [["a", "b", "c"], ["d", "e"], ["f", "g"]])
    }

    func testAKeyIsStableForTheSamePhotos() {
        XCTAssertEqual(keys(library), keys(library))
        XCTAssertEqual(Set(keys(library)).count, 3)
    }

    func testAPhotoAddedToOneClusterChangesOnlyThatKey() {
        let before = keys(library)
        let after = keys(library + [photo("n", at: 1_005)])
        XCTAssertEqual(after.count, 3)
        XCTAssertEqual(after[0], before[0])
        XCTAssertNotEqual(after[1], before[1])
        XCTAssertEqual(after[2], before[2])
    }

    func testAPhotoRemovedFromOneClusterChangesOnlyThatKey() {
        let before = keys(library)
        let after = keys(library.filter { $0.id != "b" })
        XCTAssertNotEqual(after[0], before[0])
        XCTAssertEqual(Array(after.dropFirst()), Array(before.dropFirst()))
    }

    func testAnEditedPhotoChangesOnlyItsClusterKey() {
        let before = keys(library)
        let edited = library.map { $0.id == "f" ? photo("f", at: 5_000, modified: 999) : $0 }
        let after = keys(edited)
        XCTAssertEqual(Array(after.prefix(2)), Array(before.prefix(2)))
        XCTAssertNotEqual(after[2], before[2])
    }

    func testAPhotoWhoseDateWasChangedChangesTheClustersItLeavesAndJoins() {
        let before = keys(library)
        let moved = library.map { $0.id == "c" ? photo("c", at: 5_010) : $0 }
        let after = keys(moved)
        // c left the first cluster and joined the third; the second is untouched.
        XCTAssertEqual(after.count, 3)
        XCTAssertNotEqual(after[0], before[0])
        XCTAssertEqual(after[1], before[1])
        XCTAssertNotEqual(after[2], before[2])
    }

    func testTheThresholdIsPartOfTheKey() {
        let cluster = clusters(library)[0]
        XCTAssertNotEqual(
            SimilarPhotosViewModel.clusterKey(cluster, threshold: 0.7),
            SimilarPhotosViewModel.clusterKey(cluster, threshold: 0.6)
        )
    }

    func testAPhotoWithoutDatesStillHasAKey() {
        let undated = AssetSummary(
            id: "u", mediaType: .photo, creationDate: nil, modificationDate: nil, pixelWidth: 10, pixelHeight: 10,
            duration: 0, fileSize: 100, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
        let key = SimilarPhotosViewModel.clusterKey([undated, photo("a", at: 0)], threshold: threshold)
        XCTAssertEqual(key.count, 24)
    }

    // MARK: - Resume plan

    private func savedGroup(
        _ id: String, _ assetIds: [String], cluster: String?, best: String? = nil
    ) -> SimilarPhotosViewModel.CheckpointGroup {
        SimilarPhotosViewModel.CheckpointGroup(
            id: id,
            assetIds: assetIds,
            bestAssetId: best ?? assetIds[0],
            qualityScores: [:],
            bestReason: .sharpest,
            cluster: cluster
        )
    }

    /// A checkpoint that finished the first two clusters of `library`, with a
    /// group in each, and not the third.
    private func checkpoint(doneClusters: [String]?) -> SimilarPhotosViewModel.CheckpointPayload {
        let k = keys(library)
        return SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 2,
            groups: [
                savedGroup("g1", ["a", "b"], cluster: k[0]),
                savedGroup("g2", ["d", "e"], cluster: k[1])
            ],
            doneClusters: doneClusters
        )
    }

    private func plan(
        _ payload: SimilarPhotosViewModel.CheckpointPayload?,
        _ photos: [AssetSummary]
    ) -> (doneKeys: [String], groupIds: [String]) {
        let sorted = photos.sorted { ($0.creationDate ?? .distantPast) < ($1.creationDate ?? .distantPast) }
        let result = SimilarPhotosViewModel.resumePlan(from: payload, clusterKeys: keys(photos), photos: sorted)
        return (result.doneKeys, result.restored.map { $0.group.id })
    }

    func testAnUnchangedLibraryReusesEveryFinishedClusterAndItsGroups() {
        let k = keys(library)
        let result = plan(checkpoint(doneClusters: [k[0], k[1]]), library)
        XCTAssertEqual(result.doneKeys, [k[0], k[1]])
        XCTAssertEqual(result.groupIds, ["g1", "g2"])
    }

    func testAPhotoAddedToAFinishedClusterCostsOnlyThatCluster() {
        let k = keys(library)
        let changed = library + [photo("n", at: 1_005)]
        let result = plan(checkpoint(doneClusters: [k[0], k[1]]), changed)
        XCTAssertEqual(result.doneKeys, [k[0]])
        XCTAssertEqual(result.groupIds, ["g1"])
    }

    func testPhotosAddedAfterEverythingAndRemovedFromTheUnfinishedClusterCostNothing() {
        let k = keys(library)
        // A new photo at the end starts no cluster, and f is gone from the
        // cluster the checkpoint never finished.
        let changed = library.filter { $0.id != "f" } + [photo("new", at: 99_000)]
        let result = plan(checkpoint(doneClusters: [k[0], k[1]]), changed)
        XCTAssertEqual(result.doneKeys, [k[0], k[1]])
        XCTAssertEqual(result.groupIds, ["g1", "g2"])
    }

    func testAnEditedPhotoSendsItsClusterBackToBeAnalyzed() {
        let k = keys(library)
        let edited = library.map { $0.id == "a" ? photo("a", at: 0, modified: 777) : $0 }
        let result = plan(checkpoint(doneClusters: [k[0], k[1]]), edited)
        XCTAssertEqual(result.doneKeys, [k[1]])
        XCTAssertEqual(result.groupIds, ["g2"])
    }

    func testAnAddedPhotoInTheMiddleOfTheTimelineLeavesTheClustersAroundItReused() {
        let k = keys(library)
        let changed = library + [photo("x", at: 3_000), photo("y", at: 3_020)]
        // x and y form a new cluster between the second and third.
        let result = plan(checkpoint(doneClusters: [k[0], k[1]]), changed)
        XCTAssertEqual(result.doneKeys, [k[0], k[1]])
        XCTAssertEqual(result.groupIds, ["g1", "g2"])
    }

    func testACheckpointFromBeforeClustersWereRecordedReusesNothing() {
        XCTAssertEqual(plan(checkpoint(doneClusters: nil), library).doneKeys, [])
        XCTAssertEqual(plan(checkpoint(doneClusters: nil), library).groupIds, [])
        XCTAssertEqual(plan(nil, library).doneKeys, [])
    }

    func testAGroupWithoutAClusterOrOfAClusterNotFinishedIsDropped() {
        let k = keys(library)
        let payload = SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 1,
            groups: [
                savedGroup("untagged", ["a", "b"], cluster: nil),
                savedGroup("unfinished", ["f", "g"], cluster: k[2]),
                savedGroup("kept", ["a", "c"], cluster: k[0])
            ],
            doneClusters: [k[0]]
        )
        XCTAssertEqual(plan(payload, library).groupIds, ["kept"])
    }

    func testARestoredGroupKeepsItsKeeperAndScoresAndUsesTheCurrentPhotos() {
        let k = keys(library)
        let quality = AssetQuality(
            assetId: "b", sharpness: 0.9, luminance: 0.5, isTooDark: false, isOverexposed: false,
            isBlurry: false, usedFallback: false
        )
        let saved = SimilarPhotosViewModel.CheckpointGroup(
            id: "g", assetIds: ["a", "b", "c"], bestAssetId: "b", qualityScores: ["b": quality],
            bestReason: .sharpest, cluster: k[0]
        )
        let payload = SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 1, groups: [saved], doneClusters: [k[0]]
        )
        let current = library.map { $0.id == "c" ? photo("c", at: 20, favorite: true) : $0 }
        let sorted = current.sorted { ($0.creationDate ?? .distantPast) < ($1.creationDate ?? .distantPast) }
        let result = SimilarPhotosViewModel.resumePlan(from: payload, clusterKeys: keys(current), photos: sorted)
        // Marking c a favorite does not change its modification date in this
        // test, so the cluster is still the one the checkpoint finished.
        let group = result.restored.first?.group
        XCTAssertEqual(group?.assets.map(\.id), ["a", "b", "c"])
        XCTAssertEqual(group?.bestAssetId, "b")
        XCTAssertEqual(group?.bestReason, .sharpest)
        XCTAssertEqual(group?.qualityScores["b"]?.sharpness, 0.9)
        XCTAssertEqual(group?.assets.last?.isFavorite, true)
        XCTAssertEqual(result.restored.first?.saved.cluster, k[0])
    }

    func testAGroupIsRestoredOnceWhateverTheCheckpointListsTwice() {
        let k = keys(library)
        let payload = SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 1,
            groups: [savedGroup("g", ["a", "b"], cluster: k[0]), savedGroup("g", ["a", "b"], cluster: k[0])],
            doneClusters: [k[0]]
        )
        XCTAssertEqual(plan(payload, library).groupIds, ["g"])
    }

    // MARK: - Keeper

    private func quality(_ id: String, sharpness: Float) -> AssetQuality {
        AssetQuality(
            assetId: id, sharpness: sharpness, luminance: 0.5, isTooDark: false, isOverexposed: false,
            isBlurry: false, usedFallback: false
        )
    }

    func testASavedKeeperThatIsStillThereStaysWithItsReasonAndScores() {
        let assets = [photo("a", at: 0), photo("b", at: 10), photo("c", at: 20)]
        let group = SimilarPhotosViewModel.rebuiltGroup(
            id: "g", assets: assets, bestAssetId: "a", bestReason: .favorite,
            qualityScores: ["a": quality("a", sharpness: 0.1), "b": quality("b", sharpness: 0.9), "gone": quality("gone", sharpness: 1)]
        )
        XCTAssertEqual(group.assets, assets)
        XCTAssertEqual(group.bestAssetId, "a")
        XCTAssertEqual(group.bestReason, .favorite)
        XCTAssertEqual(Set(group.qualityScores.keys), ["a", "b"])
    }

    func testAKeeperThatLeftIsReplacedByTheBestPhotoLeftNotTheFirst() {
        let assets = [photo("a", at: 0), photo("b", at: 10), photo("c", at: 20)]
        let group = SimilarPhotosViewModel.rebuiltGroup(
            id: "g", assets: assets, bestAssetId: "gone", bestReason: .favorite,
            qualityScores: ["a": quality("a", sharpness: 0.1), "b": quality("b", sharpness: 0.2), "c": quality("c", sharpness: 0.9)]
        )
        XCTAssertEqual(group.bestAssetId, "c")
        XCTAssertEqual(group.bestReason, .sharpest)
    }

    func testAResumedGroupWhoseKeeperIsMissingGetsTheSameReplacementAsAReconciledOne() {
        let k = keys(library)
        let saved = SimilarPhotosViewModel.CheckpointGroup(
            id: "g", assetIds: ["a", "b", "c"], bestAssetId: "gone",
            qualityScores: ["a": quality("a", sharpness: 0.1), "b": quality("b", sharpness: 0.2), "c": quality("c", sharpness: 0.9)],
            bestReason: .favorite, cluster: k[0]
        )
        let payload = SimilarPhotosViewModel.CheckpointPayload(clusterCursor: 1, groups: [saved], doneClusters: [k[0]])
        let sorted = library.sorted { ($0.creationDate ?? .distantPast) < ($1.creationDate ?? .distantPast) }

        let result = SimilarPhotosViewModel.resumePlan(from: payload, clusterKeys: keys(library), photos: sorted)

        let group = result.restored.first?.group
        XCTAssertEqual(group?.bestAssetId, "c")
        XCTAssertEqual(group?.bestReason, .sharpest)
        // What the checkpoint keeps is what it was saved with.
        XCTAssertEqual(result.restored.first?.saved.bestAssetId, "gone")
    }

    // MARK: - Old files

    func testACheckpointFromBeforeClustersWereRecordedStillDecodes() throws {
        let json = """
        {"assetIds":["a","b"],"clusterCursor":2,"groups":[{"id":"g","assetIds":["a","b"],\
        "bestAssetId":"a","qualityScores":{},"bestReason":"Sharpest"}]}
        """
        let payload = try JSONDecoder().decode(SimilarPhotosViewModel.CheckpointPayload.self, from: Data(json.utf8))
        XCTAssertNil(payload.doneClusters)
        XCTAssertNil(payload.groups.first?.cluster)
        XCTAssertEqual(payload.selectedForDeletion, [])
        XCTAssertEqual(payload.groups.first?.assetIds, ["a", "b"])
    }

    func testTheFinishedClustersRoundTrip() throws {
        let payload = SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 1,
            groups: [savedGroup("g", ["a", "b"], cluster: "k1")],
            selectedForDeletion: ["b"],
            doneClusters: ["k1", "k2"]
        )
        let restored = try JSONDecoder().decode(
            SimilarPhotosViewModel.CheckpointPayload.self, from: JSONEncoder().encode(payload)
        )
        XCTAssertEqual(restored.doneClusters, ["k1", "k2"])
        XCTAssertEqual(restored.groups.first?.cluster, "k1")
        XCTAssertEqual(restored.selectedForDeletion, ["b"])
        // A scan that found no cluster to finish still says it was recorded.
        let empty = try JSONDecoder().decode(
            SimilarPhotosViewModel.CheckpointPayload.self,
            from: JSONEncoder().encode(SimilarPhotosViewModel.CheckpointPayload(
                clusterCursor: 0, groups: [], doneClusters: []
            ))
        )
        XCTAssertEqual(empty.doneClusters, [])
    }

    func testAPayloadIsWrittenWithoutThePhotoIdListButStillReadsOneFromAnOldFile() throws {
        let payload = SimilarPhotosViewModel.CheckpointPayload(
            clusterCursor: 1, groups: [savedGroup("g", ["a", "b"], cluster: "k1")],
            selectedForDeletion: ["b"], doneClusters: ["k1"]
        )
        let written = try XCTUnwrap(
            JSONSerialization.jsonObject(with: JSONEncoder().encode(payload)) as? [String: Any]
        )
        XCTAssertNil(written["assetIds"])
        XCTAssertEqual(Set(written.keys), ["clusterCursor", "groups", "selectedForDeletion", "doneClusters"])

        // An old file lists every photo of the library; it still decodes, and the list is dropped.
        let old = """
        {"assetIds":["a","b","c","d"],"clusterCursor":1,"groups":[],"selectedForDeletion":["b"],\
        "doneClusters":["k1"]}
        """
        let decoded = try JSONDecoder().decode(SimilarPhotosViewModel.CheckpointPayload.self, from: Data(old.utf8))
        XCTAssertEqual(decoded.doneClusters, ["k1"])
        XCTAssertEqual(decoded.selectedForDeletion, ["b"])
        let rewritten = try XCTUnwrap(
            JSONSerialization.jsonObject(with: JSONEncoder().encode(decoded)) as? [String: Any]
        )
        XCTAssertNil(rewritten["assetIds"])
    }
}
