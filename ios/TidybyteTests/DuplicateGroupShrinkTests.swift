import XCTest
@testable import Tidybyte

/// An exact group that loses a copy (3 identical photos become 2) keeps true
/// numbers: the duplicate count, the bytes selected, the keeper and the picks.
@MainActor
final class DuplicateGroupShrinkTests: XCTestCase {
    override func setUp() async throws {
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        ScanResults.resetForTesting()
    }

    private func photo(_ id: String, size: Int64 = 1_000, favorite: Bool = false) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 500),
            modificationDate: Date(timeIntervalSinceReferenceDate: 1_000),
            pixelWidth: 100,
            pixelHeight: 100,
            duration: 0,
            fileSize: size,
            filename: "\(id).jpg",
            isFavorite: favorite,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    private func makeModel(with assets: [AssetSummary], best: String = "a") -> DuplicateFinderViewModel {
        let model = DuplicateFinderViewModel()
        model.exactGroups = [DuplicateGroup(id: "g", assets: assets, bestAssetId: best, type: .exact)]
        model.scanType = .exact
        return model
    }

    func testDeletingOneOfThreeCopiesLeavesTwoWithTrueNumbers() async {
        let model = makeModel(with: [photo("a", size: 3_000), photo("b", size: 2_000), photo("c", size: 1_000)])
        model.selectedForDeletion = ["b", "c"]
        XCTAssertEqual(model.totalDuplicateCount, 2)
        XCTAssertEqual(model.selectedSavingsBytes, 3_000)

        // The user keeps c after all and deletes b only.
        model.toggleSelection("c")
        XCTAssertEqual(model.selectedSavingsBytes, 2_000)
        model.performDelete = { ids in
            XCTAssertEqual(Set(ids), ["b"])
            return PhotoDeletionOutcome(deletedIds: ["b"], alreadyAbsentIds: [])
        }
        await model.deleteSelected()

        XCTAssertEqual(model.deletedCount, 1)
        XCTAssertEqual(model.exactGroups.map { $0.assets.map(\.id) }, [["a", "c"]])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "a")
        XCTAssertEqual(model.totalDuplicateCount, 1)
        XCTAssertTrue(model.selectedForDeletion.isEmpty)
        XCTAssertEqual(model.selectedSavingsBytes, 0)
        XCTAssertEqual(ScanResults.counts[.duplicates], 1)

        // The last copy goes: the group is complete and leaves the list.
        model.selectedForDeletion = ["c"]
        XCTAssertEqual(model.selectedSavingsBytes, 1_000)
        model.performDelete = { _ in PhotoDeletionOutcome(deletedIds: ["c"], alreadyAbsentIds: []) }
        await model.deleteSelected()
        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertEqual(model.totalDuplicateCount, 0)
        XCTAssertEqual(model.selectedSavingsBytes, 0)
    }

    func testAGroupDeleteOfOneCopyKeepsTheOtherGroupsPicks() async {
        let model = DuplicateFinderViewModel()
        model.exactGroups = [
            DuplicateGroup(id: "g1", assets: [photo("a"), photo("b"), photo("c")], bestAssetId: "a", type: .exact),
            DuplicateGroup(id: "g2", assets: [photo("d"), photo("e")], bestAssetId: "d", type: .exact)
        ]
        model.scanType = .exact
        model.selectedForDeletion = ["b", "e"]
        model.performDelete = { ids in
            XCTAssertEqual(ids, ["b"])
            return PhotoDeletionOutcome(deletedIds: ["b"], alreadyAbsentIds: [])
        }
        await model.delete(group: model.exactGroups[0])

        XCTAssertEqual(model.deletedCount, 1)
        XCTAssertEqual(model.exactGroups.map { $0.assets.map(\.id) }, [["a", "c"], ["d", "e"]])
        XCTAssertEqual(model.selectedForDeletion, ["e"])
        XCTAssertEqual(model.totalDuplicateCount, 2)
        XCTAssertEqual(model.selectedSavingsBytes, 1_000)
    }

    func testAKeeperThatLeavesIsReplacedAndTheNewKeeperIsNeverMarked() {
        let model = makeModel(with: [photo("a"), photo("b"), photo("c")])
        model.selectedForDeletion = ["b", "c"]
        model.pruneGone(["a"])

        // Equal metadata: the smallest id keeps, as a fresh scan decides it.
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "b")
        XCTAssertEqual(model.exactGroups.first?.assets.map(\.id), ["b", "c"])
        XCTAssertEqual(model.selectedForDeletion, ["c"])
        XCTAssertEqual(model.totalDuplicateCount, 1)
        XCTAssertEqual(model.selectedSavingsBytes, 1_000)
    }

    func testAFavoriteCopyBecomesTheKeeperWhenTheKeeperLeaves() {
        let model = makeModel(with: [photo("a"), photo("b"), photo("c", favorite: true)])
        model.selectedForDeletion = ["b"]
        model.pruneGone(["a"])
        XCTAssertEqual(model.exactGroups.first?.bestAssetId, "c")
        XCTAssertEqual(model.selectedForDeletion, ["b"])
    }

    func testAPhotoListedTwiceInAGroupCountsOnceAfterTheGroupShrinks() {
        // A saved scan or checkpoint from an earlier version could list a photo
        // twice. It must not count twice, in the duplicate count or in bytes.
        let model = makeModel(with: [photo("a"), photo("b"), photo("b"), photo("c")])
        model.pruneGone(["c"])
        XCTAssertEqual(model.exactGroups.first?.assets.map(\.id), ["a", "b"])
        XCTAssertEqual(model.totalDuplicateCount, 1)
        model.selectedForDeletion = ["b"]
        XCTAssertEqual(model.selectedSavingsBytes, 1_000)
    }

    func testAGroupThatOnlyListsOnePhotoTwiceIsNotAGroup() {
        let model = makeModel(with: [photo("a"), photo("b"), photo("b")])
        model.pruneGone(["a"])
        XCTAssertTrue(model.exactGroups.isEmpty)
        XCTAssertEqual(model.totalDuplicateCount, 0)
    }
}
